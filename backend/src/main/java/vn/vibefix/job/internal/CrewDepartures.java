package vn.vibefix.job.internal;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.identity.MentorDirectory;
import vn.vibefix.identity.MentorDirectory.MentorCard;
import vn.vibefix.identity.PersonDirectory;
import vn.vibefix.identity.PersonDirectory.PersonCard;
import vn.vibefix.job.CrewEmptied;
import vn.vibefix.job.CrewMemberRemoved;
import vn.vibefix.job.CrewLeaveHold;
import vn.vibefix.job.JobBusy;
import vn.vibefix.job.internal.CrewService.Row;
import vn.vibefix.job.internal.Jobs.Job;
import vn.vibefix.notification.Audience;
import vn.vibefix.notification.NotificationRequest;
import vn.vibefix.notification.Notifications;
import vn.vibefix.notification.Recipient;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.IdGenerator;

/**
 * A signed member's departure (FR-59, FR-82, AD-41, UX-DR104), the same consequences whether they left or a lock counted
 * as leaving, so nobody can tell the two apart: the Mentor and the other active members hear
 * {@code job.crew_member_left}, the Customer {@code job.crew_login_removed} with the GitHub username only (R15), the
 * Customer's grant to-dos for the member close, and {@link CrewMemberRemoved} lets {@code repo} react (FR-21,
 * FR-66). When no counted {@code ACTIVE} row is left, {@link CrewEmptied} lets {@code matching} and {@code payment}
 * react before J6, and after J6 the Customer hears {@code job.crew_empty}; no Dispute opens for a Job with no Crew (Q7). A
 * reason never reaches a notice, a to-do or an event: it stays on the row, for JOB-9's Mentor alone.
 *
 * <p>In a Self-mentored Job the Customer is the Mentor and hears once (AD-47 exception 12 c, Story 25.4): by
 * {@code job.crew_login_removed}, which there names the member, while {@code job.crew_member_left} goes to the other
 * members only; and {@code job.crew_empty}, which says the Mentor carries on, is not sent.
 */
@Component
class CrewDepartures {

	static final String MEMBER_LEFT = "job.crew_member_left";

	static final String LOGIN_REMOVED = "job.crew_login_removed";

	static final String CREW_EMPTY = "job.crew_empty";

	/** After J6, where an emptied Crew is told to the Customer (Q7). */
	private static final Set<JobState> STARTED = EnumSet.of(JobState.STARTING, JobState.ACTIVE, JobState.CLOSING);

	private final JdbcClient jdbc;

	private final CrewService crews;

	private final ExternalAccessGrants externalAccess;

	private final MentorDirectory mentors;

	private final PersonDirectory people;

	private final Notifications notifications;

	private final ApplicationEventPublisher events;

	private final IdGenerator ids;

	private final List<CrewLeaveHold> holds;

	CrewDepartures(JdbcClient jdbc, CrewService crews, ExternalAccessGrants externalAccess, MentorDirectory mentors,
			PersonDirectory people, Notifications notifications, ApplicationEventPublisher events, IdGenerator ids,
			List<CrewLeaveHold> holds) {
		this.holds = holds;
		this.jdbc = jdbc;
		this.crews = crews;
		this.externalAccess = externalAccess;
		this.mentors = mentors;
		this.people = people;
		this.notifications = notifications;
		this.events = events;
		this.ids = ids;
	}

	/**
	 * "Rời công việc" (FR-82): under the Job row lock, first in the transaction (AD-4), the member's row is released and
	 * everyone concerned is told.
	 * @param note the reason, for JOB-9's Mentor alone; {@code null} for none
	 * @throws vn.vibefix.shared.ApiException as {@link CrewService#leave}, {@code NOT_FOUND} for no such Job;
	 * {@code JOB_BUSY} for a member of a Self-mentored Job while an acceptance merges its Handover Commit, or after
	 * that merge failed while the Milestone is still Submitted and the merge is not read back as unmerged
	 */
	@Transactional
	void leave(UUID accountId, UUID jobId, @Nullable String note) {
		Job job = this.crews.lockJob(jobId);
		if (job.selfMentored() && held(job, accountId)) {
			throw new ApiException(ErrorCode.JOB_BUSY);
		}
		Row row = this.crews.leave(job, accountId, note);
		departed(job, row);
		emptied(job);
	}

	/**
	 * R72: the acceptance that is merging a Self-mentored Code Job's Handover Commit pays the members who are there when
	 * M5 applies. None leaves in between, where the leave would cost them the Milestone the Customer has just accepted,
	 * and with the last member gone would leave merged code with nobody to pay. A merge that failed may have merged all
	 * the same, and M5 then applies at the daily read-back, so the current handover of a Milestone that is Submitted
	 * now holds the members until then ({@link CrewLeaveHold}); once that Milestone left Submitted, by whichever
	 * transition, nothing is held for it. Only a member is held: anyone else gets the leave's own refusal.
	 */
	private boolean held(Job job, UUID accountId) {
		if (this.crews.rows(job.id()).stream().noneMatch(row -> row.active() && row.studentId().equals(accountId))) {
			return false;
		}
		if (JobBusyMarkers.isBusyWith(this.jdbc, job.id(), JobBusy.Purpose.ACCEPTANCE)) {
			return true;
		}
		return this.jdbc.sql("SELECT handover_id FROM job.milestone WHERE job_id = :job AND state = 'SUBMITTED'")
			.param("job", job.id())
			.query(UUID.class)
			.list()
			.stream()
			.anyMatch(handover -> this.holds.stream().anyMatch(hold -> hold.holds(handover)));
	}

	/** What the Job's people hear of the release of {@code row}, an {@code ACTIVE} row as it was before. */
	void departed(Job job, Row row) {
		UUID member = row.studentId();
		PersonCard card = card(member);
		String link = "/cong-viec/" + job.id();
		String login = card == null ? null : card.githubLogin();
		// AD-47 exception 12 (c): the Customer who mentors hears once, by the Customer's type, unless there is none to send.
		List<Recipient> crew = new ArrayList<>();
		if (!job.selfMentored() || login == null) {
			crew.add(new Recipient(Objects.requireNonNull(job.mentorId()), Audience.MENTOR));
		}
		this.crews.rows(job.id())
			.stream()
			.filter(Row::active)
			.forEach(other -> crew.add(new Recipient(other.studentId(), Audience.CREW_ACTIVE)));
		if (!crew.isEmpty()) {
			this.notifications.send(new NotificationRequest(MEMBER_LEFT, key(row.id() + ":left"), crew,
					Map.of("name", shownName(card), "job", job.title()), link, job.id(), null));
		}
		if (login != null) {
			// R15, UX-DR108: the Customer reads the GitHub username only, never a name or why. The Customer of a
			// Self-mentored Job recruited the member, and reads the name the Mentor's notice gives.
			this.notifications.send(new NotificationRequest(LOGIN_REMOVED, key(row.id() + ":login-removed"),
					List.of(new Recipient(job.customerId(), Audience.CUSTOMER)),
					Map.of("who", memberText(job, shownName(card), login), "job", job.title()), link, job.id(), null));
		}
		this.externalAccess.memberLeft(job, member);
		this.events.publishEvent(new CrewMemberRemoved(this.ids.newId(), job.id(), row.id(), member));
	}

	/** After a departure: with no counted {@code ACTIVE} row left, the Crew emptied (AD-41). */
	void emptied(Job job) {
		if (!this.crews.countedActive(job.id()).isEmpty()) {
			return;
		}
		UUID mentorId = Objects.requireNonNull(job.mentorId());
		this.events.publishEvent(new CrewEmptied(this.ids.newId(), job.id(), mentorId, job.state().name(),
				job.agreementVersionNo() != null, agreementDue(job.id())));
		if (STARTED.contains(job.state()) && !job.selfMentored()) {
			// In a Self-mentored Job nobody carries on, and the Customer was just told who left; JOB-1's banner says the rest.
			crewEmpty(job, mentorId);
		}
	}

	/**
	 * How a Customer-side notice names a member (R15, AD-47 exception 12 c): the GitHub username alone in a normal Job,
	 * and "{name} (@{login})" for the Customer of a Self-mentored Job.
	 */
	static String memberText(Job job, String name, String login) {
		return job.selfMentored() ? name + " (@" + login + ")" : "@" + login;
	}

	/** The member as the Crew reads their name. */
	String shownName(UUID memberId) {
		return shownName(card(memberId));
	}

	private @Nullable PersonCard card(UUID memberId) {
		return this.people.cards(List.of(memberId)).stream().findFirst().orElse(null);
	}

	private static String shownName(@Nullable PersonCard card) {
		return card == null || card.shownName().isBlank() ? "Một thành viên nhóm" : card.shownName();
	}

	/** The Agreement deadline, the open-recruitment to-do's (UX-DR112). */
	private @Nullable Instant agreementDue(UUID jobId) {
		return this.jdbc.sql("SELECT agreement_due_at FROM job.job WHERE id = :id")
			.param("id", jobId)
			.query(Timestamp.class)
			.optional()
			.map(Timestamp::toInstant)
			.orElse(null);
	}

	/**
	 * Q7, FR-82: the Customer hears that no Crew member is left and that the Mentor carries on. It is keyed by how
	 * many rows the Job ever activated, so two locks that empty the Crew together tell the Customer once, and a Crew
	 * that fills and empties again tells them again.
	 */
	private void crewEmpty(Job job, UUID mentorId) {
		long everActive = this.crews.rows(job.id()).stream().filter(row -> row.activatedAt() != null).count();
		String mentor = this.mentors.cards(List.of(mentorId)).stream().findFirst().map(MentorCard::displayName).orElse("");
		this.notifications.send(new NotificationRequest(CREW_EMPTY, key(job.id() + ":crew-empty:" + everActive),
				List.of(new Recipient(job.customerId(), Audience.CUSTOMER)), Map.of("job", job.title(), "mentor", mentor),
				"/cong-viec/" + job.id(), job.id(), null));
	}

	private static UUID key(String text) {
		return UUID.nameUUIDFromBytes(text.getBytes(StandardCharsets.UTF_8));
	}

}
