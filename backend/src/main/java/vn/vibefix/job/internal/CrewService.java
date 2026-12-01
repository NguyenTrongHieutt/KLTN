package vn.vibefix.job.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.audit.AuditActor;
import vn.vibefix.audit.AuditEntry;
import vn.vibefix.audit.AuditLog;
import vn.vibefix.audit.AuditObject;
import vn.vibefix.identity.Capabilities;
import vn.vibefix.identity.PersonDirectory;
import vn.vibefix.identity.PersonDirectory.PersonCard;
import vn.vibefix.job.Crews;
import vn.vibefix.job.internal.Jobs.Job;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.IdGenerator;

/**
 * The Crew rows (FR-75, AD-30, AD-41, Story 21.5): a pick inserts an {@code ASSIGNED} row naming its Crew Application
 * ({@link JobCrewPicks}), the person's signature makes it {@code ACTIVE}, and a row ends {@code RELEASED} as
 * {@code DECLINED}, {@code WITHDRAWN}, {@code LEFT} or {@code JOB_ENDED}. Every write runs under the Job row lock its
 * caller holds and increments {@code crew_version}; a write that changes the usernames the Customer sees, an
 * activation or the release of an active row, also increments {@code version}. A release splits by the Milestone's own
 * split (Story 22.1). Nobody removes a member who signed: they leave ({@link #leave}, Story 21.6), or a lock counts as
 * leaving.
 */
@Component
class CrewService implements Crews {

	/** FR-75, AD-30: with {@code features.largeCrews} on, a Crew holds up to this many rows that are not released. */
	static final int LARGE_CREW_LIMIT = 5;

	/** Where a member may leave (FR-82, AD-41): in Closing, J8 already ended their access. */
	static final Set<JobState> LEAVES = EnumSet.of(JobState.AGREEMENT, JobState.STARTING, JobState.ACTIVE);

	/**
	 * A Crew row {@code r} whose active window (from {@code activated_at} to {@code window_end}, or still open) overlaps
	 * the work of at least one Accepted Milestone of its Job (from its funding to its acceptance or, without one, its
	 * settlement), bounds included: whom a Portfolio Entry and the history as Crew member credit (FR-50, AD-41).
	 */
	static final String ACTIVE_DURING_ACCEPTED_WORK = """
			r.activated_at IS NOT NULL AND EXISTS (SELECT 1 FROM job.milestone m WHERE m.job_id = r.job_id
			    AND m.removed_at IS NULL AND m.state IN ('ACCEPTED', 'SETTLED') AND m.funded_at IS NOT NULL
			    AND r.activated_at <= coalesce(m.accepted_at, m.settled_at)
			    AND (r.window_end IS NULL OR r.window_end >= m.funded_at))""";

	/**
	 * One row as {@code job} keeps it.
	 * @param leftNote the reason the member gave when leaving, for JOB-9's Mentor alone; {@code null} on a lock
	 */
	record Row(UUID id, UUID jobId, UUID studentId, String status, @Nullable Instant signedAt,
			@Nullable Instant activatedAt, @Nullable Instant windowEnd, Instant createdAt,
			@Nullable String releasedReason, @Nullable UUID applicationId, @Nullable String leftNote) {

		boolean released() {
			return "RELEASED".equals(this.status);
		}

		boolean active() {
			return "ACTIVE".equals(this.status);
		}

		boolean assigned() {
			return "ASSIGNED".equals(this.status);
		}

	}

	private static final String ROW_COLUMNS = """
			id, job_id, member_account_id, status, signed_at, activated_at, window_end, created_at, released_reason,
			crew_application_id, left_note
			""";

	private final JdbcClient jdbc;

	private final PersonDirectory people;

	private final Capabilities capabilities;

	private final AuditLog auditLog;

	private final IdGenerator ids;

	private final Clock clock;

	CrewService(JdbcClient jdbc, PersonDirectory people, Capabilities capabilities, AuditLog auditLog, IdGenerator ids,
			Clock clock) {
		this.auditLog = auditLog;
		this.jdbc = jdbc;
		this.people = people;
		this.capabilities = capabilities;
		this.ids = ids;
		this.clock = clock;
	}

	// ---- Writes, under the Job row lock the caller holds ------------------------------------------

	/** A pick's {@code ASSIGNED} row for the account, naming its Crew Application (AD-41). */
	Row insertPick(UUID jobId, UUID accountId, UUID applicationId) {
		UUID rowId = this.ids.newId();
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, crew_application_id, created_at)
				VALUES (:id, :job, :member, 'ASSIGNED', :application, :now)
				""")
			.param("id", rowId)
			.param("job", jobId)
			.param("member", accountId)
			.param("application", applicationId)
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
		return row(rowId).orElseThrow();
	}

	/** The signature makes the row {@code ACTIVE} (AD-41): signed when the person signed, active from now. */
	void activate(Row row, Instant signedAt) {
		this.jdbc.sql("""
				UPDATE job.crew_row SET status = 'ACTIVE', signed_at = :signed, activated_at = :now
				WHERE id = :id AND status = 'ASSIGNED'
				""")
			.param("id", row.id())
			.param("signed", Timestamp.from(signedAt))
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
	}

	/**
	 * A lock counts as leaving (FR-59, FR-82, AD-19, AD-41): each unreleased row of the account on the Job is
	 * released, an {@code ACTIVE} one as {@code LEFT} and an {@code ASSIGNED} one, a pick not yet signed, as
	 * {@code DECLINED}; a window it had ends at {@code lockedAt}, the lock's own time, never the listener's. The caller
	 * holds the Job lock. Safe to replay: a released row changes nothing.
	 * @return the rows released, as they were before
	 */
	List<Row> releaseLocked(Job job, UUID accountId, Instant lockedAt) {
		List<Row> rows = this.jdbc.sql("SELECT " + ROW_COLUMNS
				+ " FROM job.crew_row WHERE job_id = :job AND member_account_id = :id AND status <> 'RELEASED' ORDER BY id")
			.param("job", job.id())
			.param("id", accountId)
			.query(CrewService::mapRow)
			.list();
		if (rows.isEmpty()) {
			return rows;
		}
		boolean left = false;
		for (Row row : rows) {
			release(row, row.active() ? "LEFT" : "DECLINED", lockedAt);
			left |= row.active();
		}
		bump(job.id(), left);
		return rows;
	}

	/**
	 * The member leaves (FR-82, AD-41, UX-DR104): their {@code ACTIVE} row is released as {@code LEFT}, its window ending
	 * now, with the reason they gave, and it cannot be undone. A freeze blocks nothing; what holds a leave back in a
	 * Self-mentored Job is the caller's check ({@link CrewDepartures#leave}). The caller holds the Job lock.
	 * @param note the reason, for JOB-9's Mentor alone; {@code null} for none
	 * @return the row as it was before
	 * @throws ApiException {@code NOT_FOUND} for an account with no {@code ACTIVE} row; {@code GUARD_FAILED LEAVE_CLOSED}
	 * in Closing, where J8 already ended their access
	 */
	Row leave(Job job, UUID accountId, @Nullable String note) {
		Row row = rows(job.id()).stream()
			.filter(found -> found.studentId().equals(accountId) && found.active())
			.findFirst()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		if (!LEAVES.contains(job.state())) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.LEAVE_CLOSED);
		}
		release(row, "LEFT");
		if (note != null) {
			this.jdbc.sql("UPDATE job.crew_row SET left_note = :note WHERE id = :id")
				.param("note", note)
				.param("id", row.id())
				.update();
		}
		bump(job.id(), true);
		this.auditLog.record(AuditEntry.of(AuditActor.user(accountId), "job.crew_member_left", AuditObject.of("job.crew_row", row.id()))
			.forJob(job.id()));
		return row;
	}

	/**
	 * J9 and J10 (FR-75, AD-41): every Crew row of the Job not yet released is released as {@code JOB_ENDED}, its window
	 * closed.
	 */
	void releaseForJobEnd(UUID jobId) {
		unreleased(jobId).forEach(row -> {
			release(row, "JOB_ENDED");
			if (row.assigned()) {
				auditPickReleased(row);
			}
		});
	}

	/**
	 * J8 (AD-41, A-04): every pick not yet signed is released as {@code JOB_ENDED}, so nobody signs into a Closing Job;
	 * an {@code ACTIVE} row stays until J9 or J10.
	 * @return the picks released, as they were before
	 */
	List<Row> releasePicksForJobEnd(UUID jobId) {
		List<Row> picks = unreleased(jobId).stream().filter(Row::assigned).toList();
		picks.forEach(row -> {
			release(row, "JOB_ENDED");
			auditPickReleased(row);
		});
		if (!picks.isEmpty()) {
			bump(jobId, false);
		}
		return picks;
	}

	private void auditPickReleased(Row row) {
		this.auditLog.record(AuditEntry.of(AuditActor.system(), "job.crew_pick_released", AuditObject.of("job.crew_row", row.id()))
			.forJob(row.jobId()));
	}

	/** Releases the row now; a window it had ends now. */
	void release(Row row, String reason) {
		release(row, reason, this.clock.instant());
	}

	/**
	 * Releases the row (AD-41) with {@code reason}: {@code DECLINED}, {@code WITHDRAWN}, {@code JOB_ENDED}, or
	 * {@code LEFT}; it is released now, and a window it had ends at {@code windowEnd}, which a lock sets to its own
	 * time (Story 20.4), never before the row was activated (a row activated after the lock but before its listener
	 * ran ends where it began).
	 */
	void release(Row row, String reason, Instant windowEnd) {
		this.jdbc.sql("""
				UPDATE job.crew_row SET status = 'RELEASED', released_at = :now, released_reason = :reason,
				    window_end = CASE WHEN activated_at IS NOT NULL AND window_end IS NULL
				        THEN greatest(CAST(:end AS TIMESTAMPTZ), activated_at) ELSE window_end END
				WHERE id = :id AND status <> 'RELEASED'
				""")
			.param("id", row.id())
			.param("reason", reason)
			.param("now", Timestamp.from(this.clock.instant()))
			.param("end", Timestamp.from(windowEnd))
			.update();
	}

	/** Every Crew write increments {@code crew_version}; one the Customer sees increments {@code version} too. */
	void bump(UUID jobId, boolean usernamesChanged) {
		this.jdbc.sql("UPDATE job.job SET crew_version = crew_version + 1, version = version + :bump, updated_at = :now WHERE id = :id")
			.param("id", jobId)
			.param("bump", usernamesChanged ? 1 : 0)
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
	}

	// ---- Reads ------------------------------------------------------------------------------

	/**
	 * The counted {@code ACTIVE} rows (AD-41, Story 20.4): an {@code ACTIVE} row counts only while its account is
	 * unlocked, read through {@code identity.lockedAmong}, because a lock commits before its listener releases the
	 * row. J6's guard, the recruitment's "a member has signed" and the empty-Crew check read it under the Job lock
	 * their caller holds.
	 */
	List<Row> countedActive(UUID jobId) {
		List<Row> active = rows(jobId).stream().filter(Row::active).toList();
		if (active.isEmpty()) {
			return active;
		}
		Map<UUID, Instant> locked = this.capabilities.lockedAmong(active.stream().map(Row::studentId).toList());
		return active.stream().filter(row -> !locked.containsKey(row.studentId())).toList();
	}

	/**
	 * A Crew row's active time inside a Milestone's span, as a release fixes a split party.
	 * @param from when the row became active
	 * @param to when that ended, at the span's end at the latest
	 * @param whole active from the span's start to its end
	 * @param activeAtEnd still {@code ACTIVE} and unlocked at the span's end
	 */
	record ActiveSpan(Row row, Instant from, Instant to, boolean whole, boolean activeAtEnd) {
	}

	/**
	 * The would-be split parties of a Milestone funded at {@code funded}, seen at {@code at} (AD-33, AD-41): each Crew row
	 * that was {@code ACTIVE} at some time between the two, bounds inclusive, in Crew row creation order. A row's window
	 * runs from {@code activated_at} to {@code window_end}; an unreleased row of a locked account ends at its lock time,
	 * also before the lock's listener released it, and never before it became active (A-07); any other row runs to
	 * {@code at}. The one definition of who was active on a Milestone, read under the Job lock the caller holds. With
	 * {@code joinedBy}, only the rows that became active no later than it ({@link #joinedBy}); with none, every row.
	 * Only {@link #partiesOfARelease} reads it.
	 */
	private List<ActiveSpan> wouldBeParties(UUID jobId, Instant funded, Instant at, @Nullable Instant joinedBy) {
		List<Row> ever = rows(jobId)
			.stream()
			.filter(row -> row.activatedAt() != null && (joinedBy == null || !row.activatedAt().isAfter(joinedBy)))
			.toList();
		if (ever.isEmpty()) {
			return List.of();
		}
		Map<UUID, Instant> locked = this.capabilities.lockedAmong(ever.stream().map(Row::studentId).toList());
		List<ActiveSpan> spans = new ArrayList<>();
		for (Row row : ever) {
			Instant activated = Objects.requireNonNull(row.activatedAt());
			Instant lockedAt = locked.get(row.studentId());
			Instant end = at;
			if (row.windowEnd() != null) {
				end = row.windowEnd();
			}
			else if (!row.released() && lockedAt != null) {
				end = lockedAt.isAfter(activated) ? lockedAt : activated;
			}
			if (activated.isAfter(at) || end.isBefore(funded)) {
				continue;
			}
			spans.add(new ActiveSpan(row, activated, end.isAfter(at) ? at : end, !activated.isAfter(funded) && !end.isBefore(at),
					row.active() && lockedAt == null));
		}
		return spans;
	}

	/**
	 * The split parties a release at {@code at} fixes, the one definition (AD-33): the release, its no-party guards
	 * (AD-29, AD-31) and {@code dispute}'s check before a decision read it.
	 *
	 * <p>
	 * A normal Job: every row that was active on the Milestone, so a member who left keeps the time they were active.
	 * A Self-mentored Job (decided by the author on 2026-12-01, R72): a member who leaves before the Milestone is
	 * accepted has no part of it, and a member whose account was locked is counted as one who left. So an acceptance
	 * fixes only the rows that are active and unlocked at {@code at}. A Dispute's settlement fixes the rows that still
	 * counted when the Dispute froze the Job ({@code fixedAt}): a member who leaves while the Job is frozen keeps their
	 * part, because a recorded decision is final and its release must still find the party it was decided for, and a
	 * member is of the whole Milestone there who was active from its funding to the freeze. In both, none who joined
	 * after {@code joinedBy} (M-09). A Code Job's acceptance merges its Handover Commit before M5 applies; no member
	 * leaves while that merge runs or, after it failed, is not yet resolved ({@link CrewDepartures#leave}), so the
	 * members the Customer accepted for are those at M5, unless an account is locked meanwhile.
	 *
	 * <p>
	 * {@code dispute}'s check before a decision reads it unlocked, which is safe while the Job is frozen: neither limit
	 * can move, a row that was active at the freeze stays one, and M8's own guard reads it again under the lock.
	 * @param fixedAt when a Dispute froze the Job, if one holds it now: the time that fixed its settlement's parties
	 */
	List<ActiveSpan> partiesOfARelease(boolean selfMentored, UUID jobId, Instant funded, Instant at,
			@Nullable Instant joinedBy, @Nullable Instant fixedAt) {
		List<ActiveSpan> spans = wouldBeParties(jobId, funded, at, joinedBy);
		if (!selfMentored) {
			return spans;
		}
		if (fixedAt == null) {
			return spans.stream().filter(ActiveSpan::activeAtEnd).toList();
		}
		return spans.stream()
			.filter(span -> !span.to().isBefore(fixedAt))
			.map(span -> new ActiveSpan(span.row(), span.from(), span.to(), !span.from().isAfter(funded),
					span.activeAtEnd()))
			.toList();
	}

	/**
	 * The latest time a Crew row may have become active to be a split party of a release on the Milestone, as SQL over
	 * {@code job.milestone m} and {@code job.job j} (AD-29, the money check's M-09, decided by the author on
	 * 2026-12-01): none in a normal Job. In a Self-mentored Job the Customer picks the Crew, picks when to accept and
	 * drafts the split, so a member picked after the work was handed over is no party of it: the time is when the
	 * handover a Submitted Milestone waits on was sent, and for a Milestone that is not Submitted, when a Dispute froze
	 * the Job, if one did. {@code %s} is the Milestone's state, which a release has already left when it fixes the
	 * parties.
	 *
	 * <p>
	 * The send is {@code handover_sent_at}, not {@code submitted_at}: a Code Job's M2 applies when the runner has
	 * copied the Handover Commit, minutes after the member sent it, and a member who signed in between is picked after
	 * the handover. Such a signature moves the Job's version, so that M2 is refused as stale today; the limit does not
	 * rest on that refusal. The earlier of the two times is read, so a Milestone that has only {@code submitted_at}
	 * keeps that limit.
	 */
	static final String JOINED_BY = """
			CASE WHEN j.self_mentored THEN CASE WHEN %s = 'SUBMITTED' THEN LEAST(m.handover_sent_at, m.submitted_at)
			    ELSE j.frozen_at END END""";

	/**
	 * {@link #JOINED_BY} for a release on the Milestone, which was in {@code state} before it; {@code null} for no
	 * limit. A release reads it under the Job lock; {@code dispute}'s check before a decision reads it unlocked, while
	 * the Job is frozen and neither time can change. The Administrator's page asks the same of a decided Dispute's
	 * Milestone, after the thaw, where the answer decides nothing.
	 */
	@Nullable Instant joinedBy(UUID milestoneId, String state) {
		return this.jdbc
			.sql("SELECT " + JOINED_BY.formatted(":state")
					+ " AS joined_by FROM job.milestone m JOIN job.job j ON j.id = m.job_id WHERE m.id = :id")
			.param("id", milestoneId)
			.param("state", state)
			.query((rs, n) -> Optional.ofNullable(rs.getTimestamp("joined_by")).map(Timestamp::toInstant))
			.single()
			.orElse(null);
	}

	@Override
	@Transactional(readOnly = true)
	public boolean hasCountedMember(UUID jobId) {
		return !countedActive(jobId).isEmpty();
	}

	@Override
	@Transactional(readOnly = true)
	public List<UUID> disputeCrewSideOf(UUID jobId) {
		List<Row> counted = countedActive(jobId);
		if (counted.isEmpty()) {
			// R72: a member who left has no part of the Held Milestone, so nobody is left to speak for the Crew.
			return List.of();
		}
		record Held(UUID id, String state) {
		}
		Held held = this.jdbc.sql("""
				SELECT id, state FROM job.milestone WHERE job_id = :job AND removed_at IS NULL AND state IN (:held)
				ORDER BY funded_at, id LIMIT 1
				""")
			.param("job", jobId)
			.param("held", MilestoneState.held().stream().map(Enum::name).toList())
			.query((rs, n) -> new Held(rs.getObject("id", UUID.class), rs.getString("state")))
			.optional()
			.orElse(null);
		Instant joinedBy = held == null ? null : joinedBy(held.id(), held.state());
		if (joinedBy != null) {
			// M-09: a member picked after the handover was sent has no part of that Milestone, and does not speak for
			// those who have. Where nobody has a part, the members who count are heard all the same.
			List<Row> parties = counted.stream()
				.filter(row -> row.activatedAt() != null && !row.activatedAt().isAfter(joinedBy))
				.toList();
			if (!parties.isEmpty()) {
				counted = parties;
			}
		}
		return counted.stream().map(Row::studentId).distinct().toList();
	}

	/**
	 * Whether the account's row on the Job was released as {@code LEFT} after it was active, a lock's included (AD-41):
	 * what "· đã rời" reads, also after the Job ends, and never the Job's state.
	 */
	boolean left(UUID jobId, UUID accountId) {
		return this.jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM job.crew_row WHERE job_id = :job AND member_account_id = :id
				    AND released_reason = 'LEFT' AND activated_at IS NOT NULL)
				""").param("job", jobId).param("id", accountId).query(Boolean.class).single();
	}

	/**
	 * What N-28 tells a member about to leave, as Milestone numbers from 1 in the Agreement's order.
	 * @param party the Milestones they stay a split party of (R9)
	 * @param forfeited the Milestones whose part they lose by leaving now (R72), in a Self-mentored Job only
	 */
	record LeaveMilestones(List<Integer> party, List<Integer> forfeited) {
	}

	/**
	 * {@link LeaveMilestones} for an {@code ACTIVE} member. They stay a party of each Milestone with a split not
	 * {@code FINAL} where they are one, and of each Held Milestone of a normal Job. In a Self-mentored Job a Held
	 * Milestone is lost by leaving before it is accepted (R72), unless a Dispute froze the Job, whose settlement fixes
	 * who was a member at the freeze ({@link #partiesOfARelease}). A Held Milestone of a Self-mentored Job that the
	 * member joined too late to be a party of ({@link #JOINED_BY}) is in neither list.
	 */
	LeaveMilestones leaveMilestones(Job job, UUID accountId) {
		List<Integer> held = this.jdbc.sql("SELECT n FROM (SELECT m.state, " + JOINED_BY.formatted("m.state") + """
				 AS joined_by,
				        CAST(row_number() OVER (ORDER BY m.position, m.created_at, m.id) AS INTEGER) AS n
				    FROM job.milestone m JOIN job.job j ON j.id = m.job_id
				    WHERE m.job_id = :job AND m.removed_at IS NULL) numbered
				WHERE state IN (:held) AND (joined_by IS NULL OR EXISTS (SELECT 1 FROM job.crew_row c
				    WHERE c.job_id = :job AND c.member_account_id = :id AND c.activated_at <= numbered.joined_by))
				ORDER BY 1
				""")
			.param("job", job.id())
			.param("id", accountId)
			.param("held", MilestoneState.held().stream().map(Enum::name).toList())
			.query(Integer.class)
			.list();
		List<Integer> open = this.jdbc.sql("""
				SELECT s.milestone_number FROM job.milestone_split s JOIN job.milestone_split_party p ON p.split_id = s.id
				WHERE s.job_id = :job AND s.status <> 'FINAL' AND p.party_account_id = :id
				ORDER BY 1
				""").param("job", job.id()).param("id", accountId).query(Integer.class).list();
		if (job.selfMentored() && job.frozenAt() == null) {
			return new LeaveMilestones(open, held);
		}
		return new LeaveMilestones(Stream.concat(held.stream(), open.stream()).distinct().sorted().toList(), List.of());
	}

	/** Whether the account is locked now (AD-19): {@code identity.lockedAmong}. */
	boolean locked(UUID accountId) {
		return !this.capabilities.lockedAmong(List.of(accountId)).isEmpty();
	}

	@Override
	@Transactional(readOnly = true)
	public CrewRelationship crewRelationship(UUID jobId, UUID accountId) {
		List<Row> mine = this.jdbc.sql("SELECT " + ROW_COLUMNS + " FROM job.crew_row WHERE job_id = :job AND member_account_id = :id"
				+ " ORDER BY created_at DESC, id")
			.param("job", jobId)
			.param("id", accountId)
			.query(CrewService::mapRow)
			.list();
		Optional<Row> open = mine.stream().filter(row -> !row.released()).findFirst();
		if (open.isPresent()) {
			Row row = open.get();
			return row.active() ? new CrewRelationship(Relationship.ACTIVE, row.signedAt(), null)
					: new CrewRelationship(Relationship.ASSIGNED, row.signedAt(), null);
		}
		return mine.stream()
			.filter(row -> row.activatedAt() != null)
			.findFirst()
			.map(row -> new CrewRelationship(Relationship.FORMER, row.signedAt(), row.windowEnd()))
			.orElse(CrewRelationship.NONE);
	}

	@Override
	@Transactional(readOnly = true)
	public List<CrewMember> crewOf(UUID jobId, Selection selection) {
		return rows(jobId).stream()
			.filter(row -> switch (selection) {
				case UNRELEASED -> !row.released();
				case ACTIVE -> row.active();
				case EVER_ACTIVE -> row.activatedAt() != null;
			})
			.map(row -> new CrewMember(row.id(), row.studentId(), row.status(), row.signedAt(), row.activatedAt(), row.windowEnd()))
			.toList();
	}

	/**
	 * {@inheritDoc} By {@link #ACTIVE_DURING_ACCEPTED_WORK}: a member active when a Milestone was funded or accepted
	 * shares its work, the history as Crew member counts the same Jobs (AD-41).
	 */
	@Override
	@Transactional(readOnly = true)
	public List<UUID> activeDuringAcceptedWork(UUID jobId) {
		return this.jdbc.sql("SELECT r.member_account_id FROM job.crew_row r WHERE r.job_id = :job AND "
				+ ACTIVE_DURING_ACCEPTED_WORK + " GROUP BY r.member_account_id ORDER BY min(r.created_at), r.member_account_id")
			.param("job", jobId)
			.query(UUID.class)
			.list();
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<UUID> runningCrewOf(UUID studentId) {
		return this.jdbc.sql("SELECT job_id FROM job.crew_row WHERE member_account_id = :id AND status <> 'RELEASED'")
			.param("id", studentId)
			.query(UUID.class)
			.optional();
	}

	/**
	 * Whether the account has a counted Crew row on the Job (AD-43): one that is not released, or that was
	 * released after it was activated. The triggers of {@code V202610271100__job_one_role_per_job.sql} use the same
	 * rule.
	 */
	boolean countedRow(UUID jobId, UUID accountId) {
		return this.jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM job.crew_row WHERE job_id = :job AND member_account_id = :id
				    AND (status <> 'RELEASED' OR activated_at IS NOT NULL))
				""").param("job", jobId).param("id", accountId).query(Boolean.class).single();
	}

	/**
	 * One role per Job (AD-43): the Job's Customer or Mentor never joins its Crew. The command checks it first,
	 * under the Job lock, and the {@code job.crew_row} trigger is the backstop.
	 * @throws ApiException {@code GUARD_FAILED ROLE_TAKEN}
	 */
	static void requireNoOtherRole(Job job, UUID memberId) {
		if (memberId.equals(job.customerId()) || memberId.equals(job.mentorId())) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.ROLE_TAKEN);
		}
	}

	/** The Job's rows, oldest first. */
	List<Row> rows(UUID jobId) {
		return this.jdbc.sql("SELECT " + ROW_COLUMNS + " FROM job.crew_row WHERE job_id = :job ORDER BY created_at, id")
			.param("job", jobId)
			.query(CrewService::mapRow)
			.list();
	}

	private List<Row> unreleased(UUID jobId) {
		return this.jdbc.sql("SELECT " + ROW_COLUMNS + " FROM job.crew_row WHERE job_id = :job AND status <> 'RELEASED' ORDER BY id")
			.param("job", jobId)
			.query(CrewService::mapRow)
			.list();
	}

	Optional<Row> row(UUID rowId) {
		return this.jdbc.sql("SELECT " + ROW_COLUMNS + " FROM job.crew_row WHERE id = :id")
			.param("id", rowId)
			.query(CrewService::mapRow)
			.optional();
	}

	/**
	 * The Job locked as its Mentor's command needs it, at the Crew version the screen loaded (AD-23).
	 * @throws ApiException {@code NOT_FOUND} for anyone but the Job's Mentor; {@code STALE} for another Crew version
	 */
	Job lockMentorJob(UUID mentorId, UUID jobId, long crewVersion) {
		Job job = lockJob(jobId);
		if (!mentorId.equals(job.mentorId())) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		if (crewVersion(jobId) != crewVersion) {
			throw new ApiException(ErrorCode.STALE);
		}
		return job;
	}

	long crewVersion(UUID jobId) {
		return this.jdbc.sql("SELECT crew_version FROM job.job WHERE id = :id").param("id", jobId).query(Long.class).single();
	}

	/** The Job as it stands, read under the lock its caller already holds. */
	Job current(UUID jobId) {
		return this.jdbc.sql("SELECT " + Jobs.COLUMNS + " FROM job.job WHERE id = :id AND " + Jobs.LIVE)
			.param("id", jobId)
			.query(Jobs::job)
			.single();
	}

	/**
	 * The Job row lock, first in the caller's transaction (AD-4).
	 * @throws ApiException {@code NOT_FOUND} for no such Job
	 */
	Job lockJob(UUID jobId) {
		return this.jdbc.sql("SELECT " + Jobs.COLUMNS + " FROM job.job WHERE id = :id AND " + Jobs.LIVE + " FOR UPDATE")
			.param("id", jobId)
			.query(Jobs::job)
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
	}

	Map<UUID, PersonCard> cards(List<UUID> studentIds) {
		Map<UUID, PersonCard> cards = new HashMap<>();
		if (studentIds.isEmpty()) {
			return cards;
		}
		this.people.cards(studentIds).forEach(card -> cards.put(card.accountId(), card));
		return cards;
	}

	/** The GitHub usernames of the Job's {@code ACTIVE} members, in the order they joined: what the Customer sees. */
	List<String> activeUsernames(UUID jobId) {
		List<UUID> active = rows(jobId).stream().filter(Row::active).map(Row::studentId).toList();
		Map<UUID, PersonCard> cards = cards(active);
		return active.stream()
			.map(cards::get)
			.filter(card -> card != null && card.githubLogin() != null)
			.map(PersonCard::githubLogin)
			.toList();
	}

	/** The accounts among {@code accountIds} that are locked now (AD-41): {@code identity.lockedAmong}. */
	Set<UUID> lockedAmong(List<UUID> accountIds) {
		return accountIds.isEmpty() ? Set.of() : this.capabilities.lockedAmong(accountIds).keySet();
	}

	private static Row mapRow(ResultSet rs, int n) throws SQLException {
		Timestamp signed = rs.getTimestamp("signed_at");
		Timestamp activated = rs.getTimestamp("activated_at");
		Timestamp window = rs.getTimestamp("window_end");
		return new Row(rs.getObject("id", UUID.class), rs.getObject("job_id", UUID.class),
				rs.getObject("member_account_id", UUID.class), rs.getString("status"),
				signed == null ? null : signed.toInstant(), activated == null ? null : activated.toInstant(),
				window == null ? null : window.toInstant(), rs.getTimestamp("created_at").toInstant(),
				rs.getString("released_reason"), rs.getObject("crew_application_id", UUID.class), rs.getString("left_note"));
	}

}
