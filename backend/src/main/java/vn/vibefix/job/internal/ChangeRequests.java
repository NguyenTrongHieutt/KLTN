package vn.vibefix.job.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.vibefix.audit.AuditActor;
import vn.vibefix.audit.AuditEntry;
import vn.vibefix.audit.AuditLog;
import vn.vibefix.audit.AuditObject;
import vn.vibefix.job.AgreementConfirmed;
import vn.vibefix.job.AgreementConfirmed.ConfirmedMilestone;
import vn.vibefix.job.HandoverObject;
import vn.vibefix.job.internal.Agreements.Content;
import vn.vibefix.job.internal.Agreements.Criterion;
import vn.vibefix.job.internal.Agreements.Milestone;
import vn.vibefix.job.internal.Agreements.Problem;
import vn.vibefix.job.internal.AgreementReviews.Confirmed;
import vn.vibefix.job.internal.JobLifecycle.Planned;
import vn.vibefix.job.internal.Jobs.Job;
import vn.vibefix.notification.Audience;
import vn.vibefix.notification.NotificationRequest;
import vn.vibefix.notification.Notifications;
import vn.vibefix.notification.Recipient;
import vn.vibefix.notification.TodoRequest;
import vn.vibefix.notification.Todos;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.IdGenerator;
import vn.vibefix.timers.DeadlineOutcome;
import vn.vibefix.timers.DeadlineRequest;
import vn.vibefix.timers.Deadlines;

/**
 * Change Requests (FR-36, AD-29, UX-DR57): the Customer or the Mentor proposes new due dates, and in the
 * full form a new scope, Milestone titles and prices, added or removed Milestones, and added, edited, or
 * removed Acceptance Criteria, never a share or the Crew; the resulting Agreement must pass FR-16. The
 * Mentor states the cost and time impact, the Customer approves and the Mentor confirms on the loaded Job
 * version, and the confirmation cancels the removed Milestones (M6, or M7 with the full refund), changes
 * the live entities without re-keying, writes the next immutable confirmed Agreement version, and
 * publishes it ({@link AgreementConfirmed}) so new Milestones get their ledger accounts and new criteria
 * their Stories. A raised Held Milestone price (Story 14.2) waits after the confirmation for the Customer's
 * top-up ({@code AWAITING_TOP_UP}) and takes effect in the top-up's IPN transaction; a cut takes effect at
 * once and is refunded when the Milestone ends. One is open per Job, waiting or not; it lapses when a
 * touched Milestone is accepted or settled, or the Job enters Closing or Cancelled, and a waiting one at its
 * top-up when R94 keeps it from ever taking effect ({@link #applyTopUp}). Every command takes the Job row lock
 * first (AD-4).
 */
@Component
class ChangeRequests {

	static final String PROPOSED = "job.change_request_proposed";

	static final String IMPACT_ADDED = "job.change_request_impact_added";

	static final String APPLIED = "job.change_request_applied";

	static final String LAPSED = "job.change_request_lapsed";

	static final String ADD_IMPACT = "job.add_change_impact";

	static final String ANSWER = "job.answer_change_request";

	static final String AWAITING_TOP_UP = "job.change_request_awaiting_top_up";

	/** {@code payment}'s to-do for the top-up, which {@code job} opens and closes with the request. */
	static final String FUND_TOP_UP = "payment.fund_top_up";

	static final Set<JobState> RUNNING = Set.of(JobState.AGREEMENT, JobState.STARTING, JobState.ACTIVE);

	static final Set<String> FINAL = Set.of("ACCEPTED", "CANCELLED", "SETTLED");

	static final Set<String> HELD = Set.of("FUNDED", "REVISION_REQUESTED", "SUBMITTED");

	private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

	private static final JsonMapper JSON = JsonMapper.builder().build();

	enum Party {
		CUSTOMER, MENTOR
	}

	/** One touched Milestone: its number from 1, title, and old and new due dates. */
	record Item(UUID milestoneId, int number, String title, @Nullable LocalDate oldDueOn, LocalDate newDueOn) {
	}

	/**
	 * A live Milestone's new title, price or objects, or its removal (FR-36).
	 * @param objects what it is to deliver from now on (AD-50, R94): only a Planned Milestone's change; none keeps them
	 */
	record MilestoneChange(UUID milestoneId, @Nullable String title, @Nullable Long priceVnd, boolean remove,
			@Nullable Set<HandoverObject> objects) {
	}

	/** One criterion of an added Milestone. */
	record NewCriterion(UUID id, String statement, String checkSteps) {
	}

	/**
	 * A Milestone added after the live ones, Planned, with its criteria.
	 * @param objects what it delivers (AD-50); none asked is what a Milestone delivered before Story 26.2: code, or an
	 * Assessment's report link
	 */
	record AddedMilestone(UUID id, String title, long priceVnd, LocalDate dueOn, int revisionRounds,
			List<NewCriterion> criteria, @Nullable Set<HandoverObject> objects) {

		List<HandoverObject> named(boolean assessment) {
			return this.objects == null ? MilestoneObjects.before26(assessment) : MilestoneObjects.sorted(this.objects);
		}

	}

	/** A criterion added to a live Milestone. */
	record AddedCriterion(UUID id, UUID milestoneId, String statement, String checkSteps) {
	}

	/** A live criterion's new statement and steps. */
	record EditedCriterion(UUID criterionId, String statement, String checkSteps) {
	}

	/** What a request changes beyond due dates (FR-36): never a share or the Crew. */
	record Changes(@Nullable String scope, List<MilestoneChange> milestones, List<AddedMilestone> addedMilestones,
			List<AddedCriterion> addedCriteria, List<EditedCriterion> editedCriteria, List<UUID> removedCriteria) {

		static final Changes NONE = new Changes(null, List.of(), List.of(), List.of(), List.of(), List.of());

		Changes {
			milestones = milestones == null ? List.of() : List.copyOf(milestones);
			addedMilestones = addedMilestones == null ? List.of() : List.copyOf(addedMilestones);
			addedCriteria = addedCriteria == null ? List.of() : List.copyOf(addedCriteria);
			editedCriteria = editedCriteria == null ? List.of() : List.copyOf(editedCriteria);
			removedCriteria = removedCriteria == null ? List.of() : List.copyOf(removedCriteria);
		}

		boolean isEmpty() {
			return this.scope == null && this.milestones.isEmpty() && this.addedMilestones.isEmpty()
					&& this.addedCriteria.isEmpty() && this.editedCriteria.isEmpty() && this.removedCriteria.isEmpty();
		}

	}

	/**
	 * @param answerBy in a Self-mentored Job, the end of the period in which the members asked agree (R57); empty
	 * where nobody is asked
	 * @param datesMovedAlone in a Self-mentored Job, it only moved due dates later and took effect at once with nobody
	 * asked (R19): the version it wrote restates no other date, so {@link DueDates} does not count late funding from it
	 */
	record ChangeRequest(UUID id, UUID jobId, Party proposer, @Nullable String description, @Nullable String impact,
			List<Item> items, String status, @Nullable Instant customerApprovedAt, @Nullable Instant mentorConfirmedAt,
			@Nullable Integer agreementVersionNo, Instant createdAt, @Nullable Instant closedAt, Changes changes,
			@Nullable Long topUpVnd, @Nullable UUID topUpMilestoneId, @Nullable Instant answerBy, boolean datesMovedAlone) {
	}

	/** One live Milestone as the form lists it. */
	record LiveMilestone(UUID id, int number, String title, @Nullable LocalDate dueOn, String state) {
	}

	private final JdbcClient jdbc;

	private final Jobs jobs;

	private final AgreementReviews reviews;

	private final Notifications notifications;

	private final Todos todos;

	private final AuditLog auditLog;

	private final IdGenerator ids;

	private final Clock clock;

	private final DueDates dueDates;

	private final Agreements agreements;

	private final JobLifecycle lifecycle;

	private final ApplicationEventPublisher events;

	private final CrewService crews;

	private final AgreementReads reads;

	private final ProposalAnswers answers;

	private final Deadlines deadlines;

	private final ClosureProposals closures;

	ChangeRequests(JdbcClient jdbc, Jobs jobs, AgreementReviews reviews, Notifications notifications, Todos todos,
			AuditLog auditLog, IdGenerator ids, Clock clock, DueDates dueDates, Agreements agreements, JobLifecycle lifecycle,
			ApplicationEventPublisher events, CrewService crews, AgreementReads reads, ProposalAnswers answers,
			Deadlines deadlines, ClosureProposals closures) {
		this.closures = closures;
		this.answers = answers;
		this.deadlines = deadlines;
		this.reads = reads;
		this.crews = crews;
		this.agreements = agreements;
		this.lifecycle = lifecycle;
		this.events = events;
		this.jdbc = jdbc;
		this.jobs = jobs;
		this.reviews = reviews;
		this.notifications = notifications;
		this.todos = todos;
		this.auditLog = auditLog;
		this.ids = ids;
		this.clock = clock;
		this.dueDates = dueDates;
	}

	/**
	 * A proposal; the Mentor's carries its impact.
	 * @throws ApiException {@code STALE STATE_CHANGED}; {@code GUARD_FAILED NO_CONFIRMED_AGREEMENT} or
	 * {@code HELD_PRICE_CHANGE}; {@code CONFLICT CHANGE_REQUEST_OPEN}; {@code VALIDATION MILESTONE_FINAL};
	 * {@code VALIDATION AGREEMENT_INCOMPLETE} with the FR-16 {@code problems}; {@code VALIDATION};
	 * {@code CONFLICT JOB_FROZEN} in a Self-mentored Job a Dispute freezes, for all but later dates alone (R72)
	 */
	@Transactional
	ChangeRequest propose(UUID jobId, UUID account, Party party, long version, @Nullable String description,
			@Nullable String impact, Map<UUID, LocalDate> dueDates, Changes changes) {
		Job job = locked(jobId, version);
		running(job);
		if (open(jobId).isPresent()) {
			throw new ApiException(ErrorCode.CONFLICT, JobReason.CHANGE_REQUEST_OPEN);
		}
		String text = blankToNull(description);
		String effect = blankToNull(impact);
		if ((party == Party.CUSTOMER && text == null) || (party == Party.MENTOR && effect == null)
				|| (dueDates.isEmpty() && changes.isEmpty()) || (text != null && text.length() > 2000)
				|| (effect != null && effect.length() > 1000)) {
			throw new ApiException(ErrorCode.VALIDATION);
		}
		Map<UUID, LiveMilestone> live = new HashMap<>();
		milestones(jobId).forEach(milestone -> live.put(milestone.id(), milestone));
		LocalDate today = LocalDate.now(this.clock.withZone(VIETNAM));
		List<Item> items = new ArrayList<>();
		for (Map.Entry<UUID, LocalDate> change : dueDates.entrySet()) {
			LiveMilestone milestone = live.get(change.getKey());
			if (milestone == null) {
				throw new ApiException(ErrorCode.VALIDATION);
			}
			if (FINAL.contains(milestone.state())) {
				throw new ApiException(ErrorCode.VALIDATION, JobReason.MILESTONE_FINAL);
			}
			if (!change.getValue().isAfter(today) || change.getValue().equals(milestone.dueOn())) {
				throw new ApiException(ErrorCode.VALIDATION);
			}
			items.add(new Item(milestone.id(), milestone.number(), milestone.title(), milestone.dueOn(), change.getValue()));
		}
		items.sort((a, b) -> Integer.compare(a.number(), b.number()));
		Content current = this.reviews.confirmed(jobId).orElseThrow().content();
		// R88 (Story 26.3): a Job that started with no repositories gets none later. Any other Job that is no Assessment
		// names code with or without a linked repository (Story 26.7).
		JobReason codeRefusal = job.repositories() ? null : JobReason.JOB_HAS_NO_REPOSITORIES;
		changes = withObjects(changes, current.assessment(), job.wantedObjects(), codeRefusal == null, codeByDefault(job));
		check(current, live, changes, today, codeRefusal);
		List<Problem> problems = changes.isEmpty() ? List.of()
				: this.agreements.problems(resulting(current, dueDates, changes));
		if (!problems.isEmpty()) {
			throw new ApiException(ErrorCode.VALIDATION, JobReason.AGREEMENT_INCOMPLETE,
					Map.of("problems", problems.stream().map(problem -> problem.code().name()).distinct().toList()));
		}
		UUID id = this.ids.newId();
		Instant now = this.clock.instant();
		// In a Self-mentored Job the proposer is both sides: their proposal is their approval. Later dates that shorten
		// nobody's time take effect at once; any other change gives the members who count the period of a cancellation's
		// confirmation to agree (AD-47 exception 3, R19, R57).
		boolean datesAlone = job.selfMentored() && laterDatesThatShortenNothing(live.values(), current, items, changes);
		boolean asks = job.selfMentored() && !datesAlone && !this.crews.countedActive(jobId).isEmpty();
		// R72: while a Dispute freezes the Job the parties of its Held Milestone are those of the freeze, who may have
		// left since and are not the members this request would ask; with none who counts it would apply at once. So only
		// later dates that shorten nobody's time are proposed meanwhile.
		if (job.selfMentored() && !datesAlone && job.frozenAt() != null) {
			throw new ApiException(ErrorCode.CONFLICT, JobReason.JOB_FROZEN);
		}
		Instant answerBy = asks ? now.plus(Duration.ofDays(answerDays(jobId))) : null;
		this.jdbc.sql("""
				INSERT INTO job.change_request (id, job_id, proposer, proposer_account_id, description, impact, items, changes,
				    status, created_at, customer_approved_at, customer_account_id, answer_by, dates_moved_alone)
				VALUES (:id, :job, :proposer, :account, :description, :impact, CAST(:items AS JSONB), CAST(:changes AS JSONB),
				    'OPEN', :now, :approved, :approver, :answerBy, :datesAlone)
				""")
			.param("id", id)
			.param("job", jobId)
			.param("proposer", party.name())
			.param("account", account)
			.param("description", text)
			.param("impact", effect)
			.param("items", JSON.writeValueAsString(items))
			.param("changes", JSON.writeValueAsString(changes))
			.param("now", Timestamp.from(now))
			.param("approved", job.selfMentored() ? Timestamp.from(now) : null)
			.param("approver", job.selfMentored() ? account : null)
			.param("answerBy", answerBy == null ? null : Timestamp.from(answerBy))
			.param("datesAlone", datesAlone)
			.update();
		audit(account, "job.change_request_proposed", id, jobId);
		String link = "/cong-viec/" + jobId + "/thoa-thuan";
		if (job.selfMentored()) {
			return proposedByTheCustomerWhoMentors(job, find(id).orElseThrow());
		}
		UUID mentor = Objects.requireNonNull(job.mentorId());
		if (party == Party.CUSTOMER) {
			this.notifications.send(new NotificationRequest(PROPOSED, id, List.of(new Recipient(mentor, Audience.MENTOR)),
					Map.of("job", job.title()), link, jobId, null));
			this.todos.open(new TodoRequest(ADD_IMPACT, mentor, Audience.MENTOR, id, Map.of("job", job.title()), link, null,
					jobId));
		}
		else {
			this.notifications.send(new NotificationRequest(PROPOSED, id,
					List.of(new Recipient(job.customerId(), Audience.CUSTOMER)), Map.of("job", job.title()), link, jobId, null));
			this.todos.open(new TodoRequest(ANSWER, job.customerId(), Audience.CUSTOMER, id, Map.of("job", job.title()), link,
					null, jobId));
		}
		return find(id).orElseThrow();
	}

	/**
	 * Whether a request only moves due dates later and shortens no Milestone's time (R19, FR-87, FR-68). Such a request
	 * takes effect at once in a Self-mentored Job; any other asks the members.
	 * <ul>
	 * <li>Every date it names is later than the one in force, and ends later than that date really does, a freeze's
	 * time included ({@link DueDates#endsLater}).</li>
	 * <li>Each Milestone still to finish that follows a moved one moves at least as far, because a Milestone's work is
	 * planned from the due date before it. The distance is measured between agreed dates, as {@link DueDates} plans
	 * from the agreed date: a date in force that late funding or a rework moved is later than the agreed one, so the
	 * new agreed date moves further than the date in force does.</li>
	 * </ul>
	 */
	private boolean laterDatesThatShortenNothing(Collection<LiveMilestone> live, Content agreement, List<Item> items,
			Changes changes) {
		if (!changes.isEmpty() || items.isEmpty()) {
			return false;
		}
		Map<UUID, LocalDate> agreed = new HashMap<>();
		agreement.milestones().forEach(milestone -> agreed.put(milestone.id(), milestone.dueOn()));
		Map<UUID, Long> moved = new HashMap<>();
		for (Item item : items) {
			if (item.oldDueOn() == null || !item.newDueOn().isAfter(item.oldDueOn())
					|| !this.dueDates.endsLater(item.milestoneId(), item.newDueOn())) {
				return false;
			}
			LocalDate from = agreed.get(item.milestoneId());
			moved.put(item.milestoneId(), ChronoUnit.DAYS.between(from == null ? item.oldDueOn() : from, item.newDueOn()));
		}
		long before = 0;
		for (LiveMilestone milestone : live.stream().sorted(Comparator.comparingInt(LiveMilestone::number)).toList()) {
			if (milestone.dueOn() == null) {
				// No date to shorten, and nothing is planned from it.
				continue;
			}
			long days = moved.getOrDefault(milestone.id(), 0L);
			if (days < before && !FINAL.contains(milestone.state())) {
				return false;
			}
			before = days;
		}
		return true;
	}

	/**
	 * A Self-mentored Job's proposal (AD-47 exception 3, R19, R56, R57): later due dates that shorten nobody's time take
	 * effect at once; any other change asks every member who counts now, who answer through {@link #answer} by the
	 * request's {@code answerBy}. With no member who counts, the rule for a cancellation holds here too (R49, R72):
	 * the change takes effect at once, since a member who left has no part of a Held Milestone.
	 * @throws ApiException for a change applied at once, what {@link #applyAgreed} refuses
	 */
	private ChangeRequest proposedByTheCustomerWhoMentors(Job job, ChangeRequest request) {
		if (request.datesMovedAlone()) {
			return applyAgreed(job, request);
		}
		List<Recipient> members = this.answers.ask(job.id(), ProposalAnswers.Kind.CHANGE_REQUEST, request.id())
			.stream()
			.map(member -> new Recipient(member, Audience.CREW_ACTIVE))
			.toList();
		Instant answerBy = request.answerBy();
		if (members.isEmpty() || answerBy == null) {
			return applyAgreed(job, request);
		}
		this.deadlines.schedule(new DeadlineRequest(ChangeRequestAnswer.KEY, request.id(), request.id().toString(), job.id(),
				answerBy));
		String link = "/cong-viec/" + job.id() + "/thoa-thuan";
		// The other side is the members who count, never the proposer's own account (B-05 a).
		this.notifications.send(new NotificationRequest(PROPOSED, request.id(), members, Map.of("job", job.title()), link,
				job.id(), null));
		for (Recipient member : members) {
			this.todos.open(new TodoRequest(ANSWER, member.accountId(), member.audience(), request.id(),
					Map.of("job", job.title()), link, answerBy, job.id()));
		}
		return find(request.id()).orElseThrow();
	}

	/**
	 * A member of a Self-mentored Job answers the Customer's Change Request (AD-47 exception 3, R56, B-04): once, and
	 * only a member who was asked and still counts. A refusal makes the agreement impossible, so the request lapses
	 * then. When every such member has agreed the request takes effect (or waits for the Customer's top-up); where it
	 * cannot just then, as on a busy Job (AD-28) or one a Dispute freezes (R72), the agreement stays recorded and a
	 * Deadline due at once applies it as soon as it can; where it never can, it lapses ({@link #readiness}).
	 * @throws ApiException {@code NOT_FOUND} in a normal Job; {@code CONFLICT CHANGE_REQUEST_NOT_AWAITING};
	 * {@code FORBIDDEN NOT_ASKED}; {@code CONFLICT PROPOSAL_ANSWERED}
	 */
	@Transactional
	ChangeRequest answer(UUID requestId, UUID account, boolean agree) {
		Job job = this.jobs.lock(existing(requestId).jobId()).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		if (!job.selfMentored()) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		ChangeRequest request = openOne(requestId);
		if (!this.answers.asked(job.id(), requestId, account)) {
			throw new ApiException(ErrorCode.FORBIDDEN, JobReason.NOT_ASKED);
		}
		if (!this.answers.record(requestId, account, agree)) {
			throw new ApiException(ErrorCode.CONFLICT, JobReason.PROPOSAL_ANSWERED);
		}
		this.todos.close(ANSWER, account, requestId);
		audit(account, agree ? "job.change_request_agreed" : "job.change_request_refused", requestId, job.id());
		if (!agree) {
			lapseNow(job, request);
		}
		else if (this.answers.tally(job.id(), requestId).agreedByAll()) {
			agreementComplete(requestId);
			switch (readiness(job, request).when()) {
				case NOW -> applyAgreed(job, request);
				case NEVER -> lapseNow(job, request);
				case LATER -> this.deadlines.schedule(new DeadlineRequest(ChangeRequestAnswer.KEY, requestId,
						requestId + ":agreed:" + account, job.id(), this.clock.instant()));
			}
		}
		return find(requestId).orElseThrow();
	}

	/** When an agreed request of a Self-mentored Job can take effect. */
	private enum When {

		NOW, LATER, NEVER

	}

	/** @param refusal what refuses it; {@code null} when it can take effect now */
	private record Readiness(When when, @Nullable ApiException refusal) {
	}

	/**
	 * Whether the request the members agreed to can take effect now, with no write. Never: the Job no longer runs, or a
	 * Milestone the request touches ended or was funded since it was proposed, so the members answered about another
	 * situation than the one it would now change (a removal that was free then would now refund Held money). Later: a
	 * Dispute freezes the Job (R72), the Job is busy (AD-28), a Milestone it touches is Submitted, or the lifecycle
	 * refuses a removal for now. The caller holds the Job lock.
	 */
	private Readiness readiness(Job job, ChangeRequest request) {
		if (!RUNNING.contains(job.state()) || this.reviews.confirmed(job.id()).isEmpty()) {
			return new Readiness(When.NEVER, new ApiException(ErrorCode.GUARD_FAILED, JobReason.NO_CONFIRMED_AGREEMENT));
		}
		Set<UUID> touched = touched(request);
		Map<UUID, String> states = new HashMap<>();
		milestones(job.id()).forEach(milestone -> states.put(milestone.id(), milestone.state()));
		boolean submitted = false;
		for (UUID milestone : touched) {
			String state = states.get(milestone);
			if (state == null || FINAL.contains(state)) {
				return new Readiness(When.NEVER, new ApiException(ErrorCode.VALIDATION, JobReason.MILESTONE_FINAL));
			}
			submitted |= "SUBMITTED".equals(state);
		}
		if (fundedSince(request, touched)) {
			return new Readiness(When.NEVER, new ApiException(ErrorCode.STALE, JobReason.STATE_CHANGED));
		}
		ApiException noRepositories = codeWithoutRepositories(job, request.changes());
		if (noRepositories != null) {
			return new Readiness(When.NEVER, noRepositories);
		}
		// R72: under a Dispute's freeze only later dates that shorten nobody's time take effect, whenever the request was
		// proposed. The agreement stays recorded: the request's Deadlines are paused with the Job and apply it after the thaw.
		if (job.frozenAt() != null && !request.datesMovedAlone()) {
			return new Readiness(When.LATER, new ApiException(ErrorCode.CONFLICT, JobReason.JOB_FROZEN));
		}
		if (JobBusyMarkers.isBusy(this.jdbc, job.id())) {
			return new Readiness(When.LATER, new ApiException(ErrorCode.JOB_BUSY));
		}
		if (submitted) {
			return new Readiness(When.LATER, new ApiException(ErrorCode.GUARD_FAILED, JobReason.MILESTONE_SUBMITTED));
		}
		List<Planned> cascade = removals(job.id(), request.changes());
		ApiException refusal = cascade.isEmpty() ? null : this.lifecycle.refusal(job.id(), Trigger.USER, cascade);
		return refusal == null ? new Readiness(When.NOW, null) : new Readiness(When.LATER, refusal);
	}

	/**
	 * The request every side agreed to takes effect, as the Mentor's confirmation makes it in a normal Job, or waits for
	 * the top-up when it raises a Held Milestone's price. The Customer who mentors is recorded as both sides. The caller
	 * holds the Job lock.
	 * @throws ApiException what {@link #readiness} refuses, before any write
	 */
	private ChangeRequest applyAgreed(Job job, ChangeRequest request) {
		ApiException refusal = readiness(job, request).refusal();
		if (refusal != null) {
			throw refusal;
		}
		Confirmed confirmed = this.reviews.confirmed(job.id()).orElseThrow();
		TopUpNeed need = topUpNeed(job.id(), confirmed.content(), request.changes());
		return need != null ? awaitTopUp(job, request, job.customerId(), need)
				: apply(job, request, job.customerId(), confirmed);
	}

	/**
	 * The request's Deadline: the end of its period ({@code theDate}), or one due at once that a member's leave or a
	 * last agreement scheduled. A request every member who still counts agreed to takes effect when it can, lapses when
	 * it never can, and otherwise comes again; at the date it comes again only for a busy Job (AD-28) and lapses for
	 * any other refusal. A request not agreed by all lapses at the date, which is the Deadline's own, so a freeze that
	 * paused it moved it too.
	 */
	@Transactional
	DeadlineOutcome atDate(UUID requestId, boolean theDate) {
		UUID jobId = find(requestId).map(ChangeRequest::jobId).orElse(null);
		Job job = jobId == null ? null : this.jobs.lock(jobId).orElse(null);
		// Read again under the Job lock: an answer or a withdrawal may have ended it since.
		ChangeRequest request = job == null ? null : find(requestId).orElse(null);
		if (request == null || !job.selfMentored() || !"OPEN".equals(request.status()) || request.answerBy() == null) {
			return DeadlineOutcome.OBSOLETE;
		}
		if (!this.answers.tally(job.id(), requestId).agreedByAll()) {
			if (!theDate) {
				return DeadlineOutcome.OBSOLETE;
			}
			lapseNow(job, request);
			return DeadlineOutcome.FIRED;
		}
		Readiness readiness = readiness(job, request);
		if (readiness.when() == When.NOW) {
			applyAgreed(job, request);
			return DeadlineOutcome.FIRED;
		}
		boolean busy = readiness.refusal() != null && readiness.refusal().code() == ErrorCode.JOB_BUSY;
		if (readiness.when() == When.LATER && (!theDate || busy)) {
			return DeadlineOutcome.REARM;
		}
		lapseNow(job, request);
		return DeadlineOutcome.FIRED;
	}

	/**
	 * M1 of a Milestone in a Self-mentored Job (review M3): the members were asked about a Milestone that held no money,
	 * and a removal or a price that cost nothing then would now move Held money, so the open request that touches it
	 * lapses and the Customer proposes again. {@link #readiness} refuses the same case where this has not run yet.
	 */
	@Transactional
	void funded(UUID jobId, UUID milestoneId) {
		Job job = this.jobs.lock(jobId).orElse(null);
		ChangeRequest request = job == null || !job.selfMentored() ? null
				: open(jobId).filter(found -> "OPEN".equals(found.status()) && found.answerBy() != null).orElse(null);
		// The event may come late: a request proposed after the funding asked the members about the Held Milestone.
		if (request != null && touched(request).contains(milestoneId) && fundedSince(request, Set.of(milestoneId))) {
			lapseNow(job, request);
		}
	}

	/** Whether the Job has an open request its members are answering: only a Self-mentored Job's can be. No lock. */
	boolean awaitsMembers(UUID jobId) {
		return open(jobId).filter(found -> "OPEN".equals(found.status()) && found.answerBy() != null).isPresent();
	}

	/**
	 * Whether one of the Milestones was funded since the request was proposed. A Milestone funded before it was funded
	 * strictly earlier, both under the Job lock, so the same instant counts as since.
	 */
	private boolean fundedSince(ChangeRequest request, Set<UUID> milestones) {
		return !milestones.isEmpty() && this.jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM job.milestone WHERE job_id = :job AND id IN (:ids) AND funded_at >= :proposed)
				""")
			.param("job", request.jobId())
			.param("ids", milestones)
			.param("proposed", Timestamp.from(request.createdAt()))
			.query(Boolean.class)
			.single();
	}

	/**
	 * A member left the Self-mentored Job or was locked (R56): they no longer count for its open request, so their to-do
	 * closes, and when those who still count have all agreed a Deadline due at once applies the agreement they left
	 * complete, coming again while the Job is busy. Nothing in a normal Job.
	 */
	@Transactional
	void memberGone(UUID jobId, UUID memberId) {
		Job job = this.jobs.lock(jobId).orElse(null);
		ChangeRequest request = job == null || !job.selfMentored() ? null
				: open(jobId).filter(found -> "OPEN".equals(found.status())).orElse(null);
		if (request == null) {
			return;
		}
		this.todos.close(ANSWER, memberId, request.id());
		if (this.answers.tally(jobId, request.id()).agreedByAll()) {
			agreementComplete(request.id());
			this.deadlines.schedule(new DeadlineRequest(ChangeRequestAnswer.KEY, request.id(),
					request.id() + ":agreed:" + memberId, jobId, this.clock.instant()));
		}
	}

	/**
	 * FR-87: the agreement of the members became complete now, by the last answer or by the leave of the member who had
	 * not answered. The request may take effect later (a busy Job, a Dispute's freeze), and its dates were stated now:
	 * {@link DueDates} counts late funding from this moment. Kept once set.
	 */
	private void agreementComplete(UUID requestId) {
		this.jdbc.sql("UPDATE job.change_request SET agreed_at = :now WHERE id = :id AND agreed_at IS NULL")
			.param("id", requestId)
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
	}

	/** The Job's own period for a cancellation's confirmation, which the members' answer to a request shares (R57). */
	private int answerDays(UUID jobId) {
		Integer days = this.jdbc.sql("SELECT (rules ->> 'CANCELLATION_CONFIRMATION_DAYS')::int FROM job.job WHERE id = :id")
			.param("id", jobId)
			.query(Integer.class)
			.optional()
			.orElse(null);
		return days == null ? Cancellations.DEFAULT_DAYS : days;
	}

	/** Where the members' answers to a Self-mentored Job's request stand; {@code null} where nobody was asked. */
	ProposalAnswers.@Nullable Tally tally(Job job, ChangeRequest request) {
		return job.selfMentored() && request.answerBy() != null ? this.answers.tally(job.id(), request.id()) : null;
	}

	/** Whether the member is asked about the open request, still counts, and has not answered. */
	boolean mayAnswer(Job job, ChangeRequest request, UUID account) {
		return job.selfMentored() && "OPEN".equals(request.status()) && this.answers.asked(job.id(), request.id(), account)
				&& this.answers.answerOf(request.id(), account) == null;
	}

	/** The member's own answer to the request, if they gave one. */
	@Nullable String answerOf(ChangeRequest request, UUID account) {
		return this.answers.answerOf(request.id(), account);
	}

	/** The request lapses now: a refusal, or its date. The caller holds the Job lock. */
	private void lapseNow(Job job, ChangeRequest request) {
		int lapsed = this.jdbc.sql("""
				UPDATE job.change_request SET status = 'LAPSED', closed_at = :now
				WHERE id = :id AND status IN ('OPEN', 'AWAITING_TOP_UP')
				""").param("id", request.id()).param("now", Timestamp.from(this.clock.instant())).update();
		if (lapsed == 0) {
			return;
		}
		this.auditLog.record(AuditEntry.of(AuditActor.system(), "job.change_request_lapsed",
				AuditObject.of("job.change_request", request.id())).forJob(job.id()));
		closeTodos(request.id());
		this.notifications.send(new NotificationRequest(LAPSED, request.id(), told(job), Map.of("job", job.title()),
				"/cong-viec/" + job.id() + "/thoa-thuan", job.id(), null));
	}

	/**
	 * The Mentor's time impact on the Customer's proposal.
	 * @throws ApiException {@code CONFLICT CHANGE_REQUEST_NOT_AWAITING}
	 */
	@Transactional
	ChangeRequest addImpact(UUID requestId, UUID mentor, String impact) {
		ChangeRequest request = existing(requestId);
		Job job = this.jobs.lock(request.jobId()).orElseThrow();
		normalJob(job);
		ChangeRequest current = openOne(requestId);
		String effect = blankToNull(impact);
		if (current.impact() != null || current.proposer() != Party.CUSTOMER) {
			throw new ApiException(ErrorCode.CONFLICT, JobReason.CHANGE_REQUEST_NOT_AWAITING);
		}
		if (effect == null || effect.length() > 1000) {
			throw new ApiException(ErrorCode.VALIDATION);
		}
		this.jdbc.sql("UPDATE job.change_request SET impact = :impact WHERE id = :id")
			.param("id", requestId)
			.param("impact", effect)
			.update();
		this.todos.close(ADD_IMPACT, mentor, requestId);
		String link = "/cong-viec/" + job.id() + "/thoa-thuan";
		this.notifications.send(new NotificationRequest(IMPACT_ADDED, requestId,
				List.of(new Recipient(job.customerId(), Audience.CUSTOMER)), Map.of("job", job.title()), link, job.id(), null));
		this.todos.open(new TodoRequest(ANSWER, job.customerId(), Audience.CUSTOMER, requestId, Map.of("job", job.title()),
				link, null, job.id()));
		return find(requestId).orElseThrow();
	}

	/**
	 * The Customer's approval on the loaded Job version.
	 * @throws ApiException {@code STALE STATE_CHANGED}; {@code GUARD_FAILED IMPACT_MISSING} or
	 * {@code MILESTONE_SUBMITTED}; {@code CONFLICT CHANGE_REQUEST_NOT_AWAITING}
	 */
	@Transactional
	ChangeRequest approve(UUID requestId, UUID customer, long version) {
		Job job = locked(existing(requestId).jobId(), version);
		normalJob(job);
		ChangeRequest request = openOne(requestId);
		if (request.customerApprovedAt() != null) {
			throw new ApiException(ErrorCode.CONFLICT, JobReason.CHANGE_REQUEST_NOT_AWAITING);
		}
		if (request.impact() == null) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.IMPACT_MISSING);
		}
		notSubmitted(request);
		requireRepositoriesForCode(job, request.changes());
		this.jdbc.sql("""
				UPDATE job.change_request SET customer_approved_at = :now, customer_account_id = :customer WHERE id = :id
				""").param("id", requestId).param("customer", customer).param("now", Timestamp.from(this.clock.instant())).update();
		audit(customer, "job.change_request_approved", requestId, job.id());
		this.todos.close(ANSWER, customer, requestId);
		UUID mentor = Objects.requireNonNull(job.mentorId());
		this.todos.open(new TodoRequest(ANSWER, mentor, Audience.MENTOR, requestId, Map.of("job", job.title()),
				"/cong-viec/" + job.id() + "/thoa-thuan", null, job.id()));
		return find(requestId).orElseThrow();
	}

	/**
	 * The Mentor's confirmation on the loaded Job version: the request takes effect, or waits for the Customer's top-up
	 * when it raises a Held Milestone's price. R94 is read before that wait too: a request that also changes the objects
	 * of a Milestone funded since it was proposed can never take effect, so it never waits for money that could only be
	 * refunded.
	 * @throws ApiException as {@link #approve}; {@code CONFLICT CHANGE_REQUEST_NOT_AWAITING} before the
	 * Customer's approval; {@code JOB_BUSY} while the Job is busy (AD-28); {@code GUARD_FAILED MILESTONE_OBJECTS_FIXED}
	 */
	@Transactional
	ChangeRequest confirm(UUID requestId, UUID mentor, long version) {
		Job job = locked(existing(requestId).jobId(), version);
		normalJob(job);
		running(job);
		if (JobBusyMarkers.isBusy(this.jdbc, job.id())) {
			// AD-28: a Change Request does not take effect while a precondition operation runs.
			throw new ApiException(ErrorCode.JOB_BUSY);
		}
		ChangeRequest request = openOne(requestId);
		if (request.customerApprovedAt() == null) {
			throw new ApiException(ErrorCode.CONFLICT, JobReason.CHANGE_REQUEST_NOT_AWAITING);
		}
		notSubmitted(request);
		requireRepositoriesForCode(job, request.changes());
		requireStillPlanned(job.id(), request.changes());
		Confirmed confirmed = this.reviews.confirmed(job.id())
			.orElseThrow(() -> new ApiException(ErrorCode.GUARD_FAILED, JobReason.NO_CONFIRMED_AGREEMENT));
		TopUpNeed need = topUpNeed(job.id(), confirmed.content(), request.changes());
		if (need != null) {
			return awaitTopUp(job, request, mentor, need);
		}
		return apply(job, request, mentor, confirmed);
	}

	/** The raise of a Held Milestone's price a request carries, which waits for a top-up (Story 14.2). */
	private record TopUpNeed(UUID milestoneId, int number, long amountVnd) {
	}

	private @Nullable TopUpNeed topUpNeed(UUID jobId, Content content, Changes changes) {
		Map<UUID, LiveMilestone> live = new HashMap<>();
		milestones(jobId).forEach(milestone -> live.put(milestone.id(), milestone));
		for (MilestoneChange change : changes.milestones()) {
			LiveMilestone milestone = live.get(change.milestoneId());
			if (change.remove() || change.priceVnd() == null || milestone == null || !HELD.contains(milestone.state())) {
				continue;
			}
			Long before = content.milestones()
				.stream()
				.filter(agreed -> agreed.id().equals(change.milestoneId()))
				.findFirst()
				.map(Milestone::priceVnd)
				.orElse(null);
			if (before != null && change.priceVnd() > before) {
				return new TopUpNeed(change.milestoneId(), milestone.number(), change.priceVnd() - before);
			}
		}
		return null;
	}

	/** Both sides agreed to a raise of the Held Milestone's price: the request waits for the Customer's top-up. */
	private ChangeRequest awaitTopUp(Job job, ChangeRequest request, UUID mentor, TopUpNeed need) {
		Instant now = this.clock.instant();
		this.jdbc.sql("""
				UPDATE job.change_request SET status = 'AWAITING_TOP_UP', mentor_confirmed_at = :now, mentor_account_id = :mentor,
				    top_up_vnd = :amount, top_up_milestone_id = :milestone
				WHERE id = :id
				""")
			.param("id", request.id())
			.param("mentor", mentor)
			.param("amount", need.amountVnd())
			.param("milestone", need.milestoneId())
			.param("now", Timestamp.from(now))
			.update();
		audit(mentor, "job.change_request_awaiting_top_up", request.id(), job.id());
		this.todos.closeAll(ANSWER, request.id());
		String amount = vnd(need.amountVnd());
		String link = "/cong-viec/" + job.id() + "/thoa-thuan";
		this.notifications.send(new NotificationRequest(AWAITING_TOP_UP, request.id(),
				List.of(new Recipient(job.customerId(), Audience.CUSTOMER)), Map.of("job", job.title(), "amount", amount), link,
				job.id(), null));
		this.todos.open(new TodoRequest(FUND_TOP_UP, job.customerId(), Audience.CUSTOMER, request.id(),
				Map.of("amount", amount), link, null, job.id()));
		return find(request.id()).orElseThrow();
	}

	/**
	 * The top-up's verified payment applies the waiting request, in the IPN's transaction (Story 14.2). A refusal is
	 * answered and never thrown there (AD-14: a success is never rejected after money has moved): what {@link #apply}
	 * would throw for is read first, in {@link #topUpRefusal}.
	 * @return whether it applied; {@code false} when the request no longer waits or {@link #topUpRefusal} refuses, so
	 * the money is booked unapplied and refunded. Of those refusals only R94 lapses the request here: it holds for good,
	 * and left waiting the request would ask the Customer for the same money again. The others pass (a Submitted
	 * Milestone, a busy or frozen Job), or their own listener ends the request (an ended Milestone or Job, J6 for R88)
	 */
	@Transactional
	boolean applyTopUp(UUID jobId, UUID requestId) {
		Job job = this.jobs.lock(jobId).orElse(null);
		ChangeRequest request = find(requestId).orElse(null);
		if (job == null || request == null || !"AWAITING_TOP_UP".equals(request.status()) || !request.jobId().equals(jobId)) {
			return false;
		}
		if (objectsOfAFundedMilestone(jobId, request.changes()) != null) {
			// A funded Milestone is never Planned again: the request lapses, as one does that J6 left with code and no
			// repositories (startedWithoutRepositories).
			lapseNow(job, request);
			return false;
		}
		if (topUpRefusal(job, request) != null) {
			return false;
		}
		this.todos.closeAll(FUND_TOP_UP, requestId);
		apply(job, request, Objects.requireNonNull(job.mentorId()), this.reviews.confirmed(jobId).orElseThrow());
		return true;
	}

	/**
	 * What keeps the waiting request from taking effect on its top-up now, read with no write (AD-14: no order is made,
	 * and no payment applied, for a transition that would be refused). An order's creation and the IPN both ask it under
	 * the Job lock. It reads every refusal {@link #apply} throws for but a removal's: there the lifecycle refuses
	 * for the freeze or a busy Job, both read here, and M6 and M7 have no guard of their own. A guard given to either
	 * must be read here too.
	 * @return the refusal, or {@code null} when a top-up paid now would apply the request: {@code STALE STATE_CHANGED}
	 * for a Job or a touched Milestone that ended; {@code CONFLICT JOB_FROZEN}; {@code JOB_BUSY}; {@code GUARD_FAILED
	 * MILESTONE_OBJECTS_FIXED} (R94) or {@code MILESTONE_SUBMITTED}; {@code VALIDATION JOB_HAS_NO_REPOSITORIES} (R88)
	 */
	@Nullable ApiException topUpRefusal(Job job, ChangeRequest request) {
		if (!RUNNING.contains(job.state()) || this.reviews.confirmed(job.id()).isEmpty()) {
			return new ApiException(ErrorCode.STALE, JobReason.STATE_CHANGED);
		}
		if (job.frozenAt() != null) {
			return new ApiException(ErrorCode.CONFLICT, JobReason.JOB_FROZEN);
		}
		if (JobBusyMarkers.isBusy(this.jdbc, job.id())) {
			return new ApiException(ErrorCode.JOB_BUSY);
		}
		ApiException fixed = objectsOfAFundedMilestone(job.id(), request.changes());
		if (fixed != null) {
			return fixed;
		}
		try {
			notSubmitted(request);
		}
		catch (ApiException refused) {
			// A Submitted Milestone passes. One that ended lapses the request by its listener, which may not have run yet.
			return refused.code() == ErrorCode.GUARD_FAILED ? refused
					: new ApiException(ErrorCode.STALE, JobReason.STATE_CHANGED);
		}
		return codeWithoutRepositories(job, request.changes());
	}

	/**
	 * R88 where a request takes effect, and not only where it is proposed (Story 26.7): a request that names code may
	 * be proposed before J6, while the Job's repositories are not decided yet, and J6 decides them from the Agreement
	 * in force, which does not hold the request. Once J6 recorded that the Job has no repositories, such a request
	 * would give the Job code it has nowhere to hand over, so it never takes effect. J6's own listener lapses it
	 * ({@link #startedWithoutRepositories}); this refusal holds for the moments before that, and for any other path.
	 * @return the refusal, or {@code null} when the request names no code or the Job may have repositories
	 */
	private static @Nullable ApiException codeWithoutRepositories(Job job, Changes changes) {
		if (job.repositories()) {
			return null;
		}
		boolean assessment = Agreements.assessment(job);
		boolean code = changes.milestones()
			.stream()
			.anyMatch(change -> !change.remove() && change.objects() != null && change.objects().contains(HandoverObject.CODE))
				|| changes.addedMilestones()
					.stream()
					.anyMatch(added -> added.named(assessment).contains(HandoverObject.CODE));
		return code ? new ApiException(ErrorCode.VALIDATION, JobReason.JOB_HAS_NO_REPOSITORIES) : null;
	}

	private static void requireRepositoriesForCode(Job job, Changes changes) {
		ApiException refusal = codeWithoutRepositories(job, changes);
		if (refusal != null) {
			throw refusal;
		}
	}

	/** The request takes effect: the shared step of a confirmation and of a top-up (FR-36, AD-29). */
	private ChangeRequest apply(Job job, ChangeRequest request, UUID mentor, Confirmed confirmed) {
		requireRepositoriesForCode(job, request.changes());
		UUID requestId = request.id();
		Map<UUID, LocalDate> dueDates = new HashMap<>();
		request.items().forEach(item -> dueDates.put(item.milestoneId(), item.newDueOn()));
		Changes changes = request.changes();
		requireStillPlanned(job.id(), changes);
		Content changed = resulting(confirmed.content(), dueDates, changes);
		List<Planned> cascade = removals(job.id(), changes);
		if (!cascade.isEmpty()) {
			ApiException refusal = this.lifecycle.refusal(job.id(), Trigger.USER, cascade);
			if (refusal != null) {
				throw refusal;
			}
			this.lifecycle.tryApplyCascade(job.id(), Trigger.USER, cascade)
				.orElseThrow(() -> new IllegalStateException("The removals of " + requestId + " passed their checks but did not apply"));
		}
		int next = confirmed.versionNo() + 1;
		Instant now = this.clock.instant();
		this.jdbc.sql("""
				INSERT INTO job.confirmed_agreement (job_id, version_no, draft_version_no, content, crew_usernames, live_access_ids,
				    freeze_committed, customer_account_id, approved_at, mentor_account_id, confirmed_at)
				SELECT job_id, :next, draft_version_no, CAST(:content AS JSONB), CAST(:crew AS TEXT[]), live_access_ids, freeze_committed,
				       :customer, :approved, :mentor, :now
				FROM job.confirmed_agreement WHERE job_id = :job AND version_no = :current
				""")
			.param("job", job.id())
			.param("next", next)
			.param("current", confirmed.versionNo())
			.param("content", JSON.writeValueAsString(changed))
			.param("crew", this.crews.activeUsernames(job.id()).toArray(String[]::new))
			.param("customer", job.customerId())
			.param("approved", Timestamp.from(Objects.requireNonNull(request.customerApprovedAt())))
			.param("mentor", mentor)
			.param("now", Timestamp.from(now))
			.update();
		for (Item item : request.items()) {
			// FR-87: a rework may have moved the date since the request was proposed. The parties then agreed to their
			// new date against a date that no longer stands, so it applies only where it is not earlier than the date in
			// force; the confirmed Agreement still records the date they agreed.
			this.jdbc.sql("""
					UPDATE job.milestone
					SET due_on = CASE WHEN due_on IS NOT DISTINCT FROM :old THEN :due ELSE GREATEST(due_on, :due) END
					WHERE id = :id AND job_id = :job
					""")
				.param("id", item.milestoneId())
				.param("job", job.id())
				.param("old", item.oldDueOn())
				.param("due", item.newDueOn())
				.update();
			this.dueDates.rescheduled(job.id(), item.milestoneId());
		}
		applyLive(job.id(), changes, now, Agreements.assessment(job));
		// FR-67: the System proposed closure because nothing was left to do. A Milestone added here makes that untrue,
		// and one removed here may leave nothing to do with no acceptance to follow.
		if (!this.closures.withdrawOutdated(job.id()) && !cascade.isEmpty()) {
			this.closures.proposeAfterRemoval(job, requestId);
		}
		this.jdbc.sql("""
				UPDATE job.job SET agreement_version_no = :next, version = version + 1, updated_at = :now WHERE id = :id
				""").param("id", job.id()).param("next", next).param("now", Timestamp.from(now)).update();
		List<ConfirmedMilestone> published = new ArrayList<>();
		for (Milestone milestone : changed.milestones()) {
			published.add(new ConfirmedMilestone(milestone.id(), published.size() + 1, milestone.title(),
					milestone.priceVnd() == null ? 0 : milestone.priceVnd()));
		}
		this.events.publishEvent(new AgreementConfirmed(this.ids.newId(), job.id(), job.productId(), job.customerId(),
				job.title(), next, published));
		this.jdbc.sql("""
				UPDATE job.change_request SET status = 'APPLIED', mentor_confirmed_at = coalesce(mentor_confirmed_at, :now),
				    mentor_account_id = :mentor, agreement_version_no = :next, closed_at = :now
				WHERE id = :id
				""").param("id", requestId).param("mentor", mentor).param("next", next).param("now", Timestamp.from(now)).update();
		audit(mentor, "job.change_request_applied", requestId, job.id());
		this.todos.closeAll(ANSWER, requestId);
		this.notifications.send(new NotificationRequest(APPLIED, requestId, told(job), Map.of("job", job.title()),
				"/cong-viec/" + job.id() + "/thoa-thuan", job.id(), null));
		// FR-75, Story 25.1b: the Crew reads every confirmed version, so whoever read an earlier one is told.
		this.reads.newer(job.id(), job.title(), new AgreementReads.Mark(true, next));
		return find(requestId).orElseThrow();
	}

	/** The proposer withdraws an open request. */
	@Transactional
	ChangeRequest withdraw(UUID requestId, UUID account) {
		ChangeRequest request = existing(requestId);
		this.jobs.lock(request.jobId()).orElseThrow();
		ChangeRequest current = existing(requestId);
		if (!"OPEN".equals(current.status()) && !"AWAITING_TOP_UP".equals(current.status())) {
			throw new ApiException(ErrorCode.CONFLICT, JobReason.CHANGE_REQUEST_NOT_AWAITING);
		}
		this.jdbc.sql("UPDATE job.change_request SET status = 'WITHDRAWN', closed_at = :now WHERE id = :id")
			.param("id", requestId)
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
		audit(account, "job.change_request_withdrawn", requestId, current.jobId());
		closeTodos(requestId);
		return find(requestId).orElseThrow();
	}

	/**
	 * The open request lapses: on M5 or M8 of a touched Milestone ({@code milestoneId}), or on J8 or J10
	 * ({@code milestoneId} null).
	 */
	@Transactional
	void lapse(UUID jobId, @Nullable UUID milestoneId) {
		ChangeRequest request = open(jobId).orElse(null);
		if (request == null || (milestoneId != null && !touched(request).contains(milestoneId))) {
			return;
		}
		Job job = this.jobs.lock(jobId).orElseThrow();
		int lapsed = this.jdbc.sql("""
				UPDATE job.change_request SET status = 'LAPSED', closed_at = :now
				WHERE id = :id AND status IN ('OPEN', 'AWAITING_TOP_UP')
				""")
			.param("id", request.id())
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
		if (lapsed == 0) {
			return;
		}
		this.auditLog.record(AuditEntry.of(AuditActor.system(), "job.change_request_lapsed",
				AuditObject.of("job.change_request", request.id())).forJob(jobId));
		closeTodos(request.id());
		if (job.mentorId() != null) {
			this.notifications.send(new NotificationRequest(LAPSED, request.id(), told(job), Map.of("job", job.title()),
					"/cong-viec/" + jobId + "/thoa-thuan", jobId, null));
		}
	}

	/**
	 * J6 recorded that the Job has no repositories (R88, Story 26.7): an open request that names code can never take
	 * effect any more, so it lapses, as one does whose Milestone ended. Both sides are told and may propose again;
	 * left open, it would keep the other side's to-do unanswerable and every new request refused until its proposer
	 * withdrew it. A request that names no code stays.
	 */
	@Transactional
	void startedWithoutRepositories(UUID jobId) {
		if (open(jobId).isEmpty()) {
			return;
		}
		Job job = this.jobs.lock(jobId).orElseThrow();
		// Read again under the Job lock: an answer or a withdrawal may have ended it since.
		ChangeRequest request = open(jobId).orElse(null);
		if (request != null && codeWithoutRepositories(job, request.changes()) != null) {
			lapseNow(job, request);
		}
	}

	Optional<ChangeRequest> open(UUID jobId) {
		return this.jdbc.sql("SELECT * FROM job.change_request WHERE job_id = :job AND status IN ('OPEN', 'AWAITING_TOP_UP')")
			.param("job", jobId)
			.query(ChangeRequests::request)
			.optional();
	}

	List<ChangeRequest> history(UUID jobId) {
		return this.jdbc.sql("SELECT * FROM job.change_request WHERE job_id = :job ORDER BY created_at DESC, id")
			.param("job", jobId)
			.query(ChangeRequests::request)
			.list();
	}

	Optional<ChangeRequest> find(UUID requestId) {
		return this.jdbc.sql("SELECT * FROM job.change_request WHERE id = :id")
			.param("id", requestId)
			.query(ChangeRequests::request)
			.optional();
	}

	/** The Job's live Milestones in order, numbered from 1. */
	List<LiveMilestone> milestones(UUID jobId) {
		return this.jdbc.sql("""
				SELECT id, row_number() OVER (ORDER BY position) AS number, title, due_on, state FROM job.milestone
				WHERE job_id = :job AND removed_at IS NULL ORDER BY position
				""")
			.param("job", jobId)
			.query((rs, n) -> new LiveMilestone(rs.getObject("id", UUID.class), rs.getInt("number"), rs.getString("title"),
					rs.getObject("due_on", LocalDate.class), rs.getString("state")))
			.list();
	}

	private Job locked(UUID jobId, long version) {
		Job job = this.jobs.lock(jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		if (job.version() != version) {
			throw new ApiException(ErrorCode.STALE, JobReason.STATE_CHANGED);
		}
		return job;
	}

	/** The impact, the approval and the confirmation are a normal Job's steps (AD-47 exception 3). */
	private static void normalJob(Job job) {
		if (job.selfMentored()) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
	}

	private void running(Job job) {
		if (!RUNNING.contains(job.state()) || job.mentorId() == null || this.reviews.confirmed(job.id()).isEmpty()) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.NO_CONFIRMED_AGREEMENT);
		}
	}

	private ChangeRequest existing(UUID requestId) {
		return find(requestId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
	}

	private ChangeRequest openOne(UUID requestId) {
		ChangeRequest request = existing(requestId);
		if (!"OPEN".equals(request.status())) {
			throw new ApiException(ErrorCode.CONFLICT, JobReason.CHANGE_REQUEST_NOT_AWAITING);
		}
		return request;
	}

	private void notSubmitted(ChangeRequest request) {
		Map<UUID, String> states = new HashMap<>();
		milestones(request.jobId()).forEach(milestone -> states.put(milestone.id(), milestone.state()));
		for (UUID touched : touched(request)) {
			String state = states.get(touched);
			if ("SUBMITTED".equals(state)) {
				throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.MILESTONE_SUBMITTED);
			}
			if (state == null || FINAL.contains(state)) {
				throw new ApiException(ErrorCode.VALIDATION, JobReason.MILESTONE_FINAL);
			}
		}
	}

	/** The live Milestones a request touches: its due dates, its Milestone changes, and its criteria's Milestones. */
	Set<UUID> touched(ChangeRequest request) {
		Set<UUID> touched = new HashSet<>();
		request.items().forEach(item -> touched.add(item.milestoneId()));
		Changes changes = request.changes();
		changes.milestones().forEach(change -> touched.add(change.milestoneId()));
		changes.addedCriteria().forEach(added -> touched.add(added.milestoneId()));
		List<UUID> criteria = new ArrayList<>(changes.removedCriteria());
		changes.editedCriteria().forEach(edited -> criteria.add(edited.criterionId()));
		if (!criteria.isEmpty()) {
			touched.addAll(this.jdbc.sql("SELECT milestone_id FROM job.acceptance_criterion WHERE id IN (:ids)")
				.param("ids", criteria)
				.query(UUID.class)
				.list());
		}
		return touched;
	}

	/**
	 * The checks a proposal's changes pass against the live Milestones (FR-36): every reference is live
	 * and on a Milestone that is not final, a Held Milestone's price stays (Story 14.2), and every value
	 * fits the Agreement editor's bounds.
	 */
	private void check(Content current, Map<UUID, LiveMilestone> live, Changes changes, LocalDate today,
			@Nullable JobReason codeRefusal) {
		Map<UUID, UUID> criterionMilestones = new HashMap<>();
		Map<UUID, Long> prices = new HashMap<>();
		for (Milestone milestone : current.milestones()) {
			prices.put(milestone.id(), milestone.priceVnd());
			milestone.criteria().forEach(criterion -> criterionMilestones.put(criterion.id(), milestone.id()));
		}
		Set<UUID> seen = new HashSet<>();
		int rises = 0;
		for (MilestoneChange change : changes.milestones()) {
			LiveMilestone milestone = changeable(live, change.milestoneId());
			if (!seen.add(change.milestoneId()) || (change.title() != null && (change.title().isBlank() || change.title().length() > 120))
					|| (change.priceVnd() != null && (change.priceVnd() < 1000 || change.priceVnd() > 1_000_000_000))) {
				throw new ApiException(ErrorCode.VALIDATION);
			}
			if (change.remove() && change.objects() != null) {
				throw new ApiException(ErrorCode.VALIDATION);
			}
			if (!change.remove() && change.objects() != null) {
				// R94: the objects of a Held or Accepted Milestone stay; an unfunded one's change like its scope.
				if (!"PLANNED".equals(milestone.state())) {
					throw new ApiException(ErrorCode.VALIDATION, JobReason.MILESTONE_HELD);
				}
				objects(change.objects(), current.assessment(), codeRefusal);
			}
			Long before = prices.get(change.milestoneId());
			if (!change.remove() && change.priceVnd() != null && HELD.contains(milestone.state()) && before != null
					&& change.priceVnd() > before && ++rises > 1) {
				// Story 14.2: one top-up at a time.
				throw new ApiException(ErrorCode.VALIDATION);
			}
		}
		for (AddedCriterion added : changes.addedCriteria()) {
			changeable(live, added.milestoneId());
			criterion(added.statement(), added.checkSteps());
		}
		for (EditedCriterion edited : changes.editedCriteria()) {
			changeable(live, criterionOn(criterionMilestones, edited.criterionId()));
			criterion(edited.statement(), edited.checkSteps());
		}
		for (UUID removed : changes.removedCriteria()) {
			changeable(live, criterionOn(criterionMilestones, removed));
		}
		for (AddedMilestone added : changes.addedMilestones()) {
			if (added.title().isBlank() || added.title().length() > 120 || added.priceVnd() < 1000
					|| added.priceVnd() > 1_000_000_000 || !added.dueOn().isAfter(today) || added.revisionRounds() < 0
					|| added.revisionRounds() > 10 || live.containsKey(added.id())) {
				throw new ApiException(ErrorCode.VALIDATION);
			}
			added.criteria().forEach(criterion -> criterion(criterion.statement(), criterion.checkSteps()));
			objects(added.named(current.assessment()), current.assessment(), codeRefusal);
		}
		if (changes.scope() != null && (changes.scope().isBlank() || changes.scope().length() > 4000)) {
			throw new ApiException(ErrorCode.VALIDATION);
		}
	}

	private static LiveMilestone changeable(Map<UUID, LiveMilestone> live, UUID milestoneId) {
		LiveMilestone milestone = live.get(milestoneId);
		if (milestone == null) {
			throw new ApiException(ErrorCode.VALIDATION);
		}
		if (FINAL.contains(milestone.state())) {
			throw new ApiException(ErrorCode.VALIDATION, JobReason.MILESTONE_FINAL);
		}
		return milestone;
	}

	/**
	 * The changes with each added Milestone's objects decided: what was asked, or with none asked the draft editor's
	 * default ({@link MilestoneObjects#defaulted}), an Assessment's report link (Story 26.2, review A3).
	 */
	private static Changes withObjects(Changes changes, boolean assessment, List<HandoverObject> hint, boolean codeAllowed,
			boolean codeByDefault) {
		if (changes.addedMilestones().stream().allMatch(added -> added.objects() != null)) {
			return changes;
		}
		List<AddedMilestone> added = changes.addedMilestones()
			.stream()
			.map(milestone -> milestone.objects() != null ? milestone
					: new AddedMilestone(milestone.id(), milestone.title(), milestone.priceVnd(), milestone.dueOn(),
							milestone.revisionRounds(), milestone.criteria(),
							java.util.EnumSet.copyOf(assessment ? List.of(HandoverObject.LINK)
									: MilestoneObjects.defaulted(null, hint, codeAllowed, codeByDefault))))
			.toList();
		return new Changes(changes.scope(), changes.milestones(), added, changes.addedCriteria(), changes.editedCriteria(),
				changes.removedCriteria());
	}

	/**
	 * What a Milestone a Change Request adds delivers when neither the request nor the posting's hint says: code where
	 * the Job already has repositories, or will get them from its Product's link (Story 26.7).
	 */
	private boolean codeByDefault(Job job) {
		return Boolean.TRUE.equals(job.hasRepositories()) || this.agreements.linked(job);
	}

	/**
	 * Objects a Milestone may name (AD-50, R90): one at least; never code for an Assessment, nor in a Job that started
	 * with no repositories ({@code codeRefusal}, R88). A linked repository is not needed (Story 26.7).
	 */
	private static void objects(java.util.Collection<HandoverObject> objects, boolean assessment,
			@Nullable JobReason codeRefusal) {
		if (objects.isEmpty() || assessment && (objects.contains(HandoverObject.CODE) || !objects.contains(HandoverObject.LINK))) {
			throw new ApiException(ErrorCode.VALIDATION);
		}
		if (objects.contains(HandoverObject.CODE) && codeRefusal != null) {
			throw new ApiException(ErrorCode.VALIDATION, codeRefusal);
		}
	}

	private static UUID criterionOn(Map<UUID, UUID> criterionMilestones, UUID criterionId) {
		UUID milestone = criterionMilestones.get(criterionId);
		if (milestone == null) {
			throw new ApiException(ErrorCode.VALIDATION);
		}
		return milestone;
	}

	private static void criterion(String statement, String checkSteps) {
		if (statement.isBlank() || statement.length() > 500 || checkSteps.isBlank() || checkSteps.length() > 2000) {
			throw new ApiException(ErrorCode.VALIDATION);
		}
	}

	/**
	 * The Agreement a request leads to: the new scope, every kept Milestone with its new title, price,
	 * due date, and criteria, then the added Milestones; the price is their sum (FR-16).
	 */
	static Content resulting(Content content, Map<UUID, LocalDate> dueDates, Changes changes) {
		Map<UUID, MilestoneChange> edits = new HashMap<>();
		changes.milestones().forEach(change -> edits.put(change.milestoneId(), change));
		Map<UUID, EditedCriterion> edited = new HashMap<>();
		changes.editedCriteria().forEach(change -> edited.put(change.criterionId(), change));
		Set<UUID> removedCriteria = Set.copyOf(changes.removedCriteria());
		List<Milestone> milestones = new ArrayList<>();
		for (Milestone milestone : content.milestones()) {
			MilestoneChange change = edits.get(milestone.id());
			if (change != null && change.remove()) {
				continue;
			}
			List<Criterion> criteria = new ArrayList<>();
			for (Criterion criterion : milestone.criteria()) {
				if (removedCriteria.contains(criterion.id())) {
					continue;
				}
				EditedCriterion edit = edited.get(criterion.id());
				criteria.add(edit == null ? criterion : new Criterion(criterion.id(), edit.statement(), edit.checkSteps()));
			}
			changes.addedCriteria()
				.stream()
				.filter(added -> added.milestoneId().equals(milestone.id()))
				.forEach(added -> criteria.add(new Criterion(added.id(), added.statement(), added.checkSteps())));
			milestones.add(new Milestone(milestone.id(),
					change != null && change.title() != null ? change.title().strip() : milestone.title(),
					change != null && change.priceVnd() != null ? change.priceVnd() : milestone.priceVnd(),
					dueDates.getOrDefault(milestone.id(), milestone.dueOn()), milestone.revisionRounds(), List.copyOf(criteria),
					change != null && change.objects() != null ? MilestoneObjects.sorted(change.objects()) : milestone.objects()));
		}
		for (AddedMilestone added : changes.addedMilestones()) {
			milestones.add(new Milestone(added.id(), added.title().strip(), added.priceVnd(), added.dueOn(), added.revisionRounds(),
					added.criteria()
						.stream()
						.map(criterion -> new Criterion(criterion.id(), criterion.statement(), criterion.checkSteps()))
						.toList(), added.named(content.assessment())));
		}
		long price = milestones.stream().mapToLong(milestone -> milestone.priceVnd() == null ? 0 : milestone.priceVnd()).sum();
		return new Content(changes.scope() != null ? changes.scope().strip() : content.scope(),
				changes.isEmpty() ? content.priceVnd() : Long.valueOf(price), content.codeJob(), content.assessment(),
				content.skills(), List.copyOf(milestones), content.externalAccess(), content.repository());
	}

	/**
	 * R94 where a request takes effect or starts to wait for its top-up: a Milestone whose objects it changes must still
	 * be Planned. One funded since the proposal keeps what it was funded for, and the request is refused; its proposer
	 * withdraws it, and either side may then propose again (Story 26.2, review A1).
	 * @throws ApiException {@code GUARD_FAILED MILESTONE_OBJECTS_FIXED}
	 */
	private void requireStillPlanned(UUID jobId, Changes changes) {
		ApiException refusal = objectsOfAFundedMilestone(jobId, changes);
		if (refusal != null) {
			throw refusal;
		}
	}

	/**
	 * {@link #requireStillPlanned} for a caller that must not throw: the top-up's order and its IPN.
	 * @return the refusal, or {@code null} when every Milestone whose objects the request changes is still Planned
	 */
	private @Nullable ApiException objectsOfAFundedMilestone(UUID jobId, Changes changes) {
		Map<UUID, String> states = new HashMap<>();
		milestones(jobId).forEach(milestone -> states.put(milestone.id(), milestone.state()));
		for (MilestoneChange change : changes.milestones()) {
			if (!change.remove() && change.objects() != null && !"PLANNED".equals(states.get(change.milestoneId()))) {
				return new ApiException(ErrorCode.GUARD_FAILED, JobReason.MILESTONE_OBJECTS_FIXED);
			}
		}
		return null;
	}

	/** The removed Milestones' cancellations: M6 for a Planned one, M7 with the full refund for a Held one. */
	private List<Planned> removals(UUID jobId, Changes changes) {
		Map<UUID, String> states = new HashMap<>();
		milestones(jobId).forEach(milestone -> states.put(milestone.id(), milestone.state()));
		List<Planned> cascade = new ArrayList<>();
		for (MilestoneChange change : changes.milestones()) {
			String state = states.get(change.milestoneId());
			if (!change.remove() || state == null) {
				continue;
			}
			if ("PLANNED".equals(state)) {
				cascade.add(Planned.milestone(Transition.M6, change.milestoneId(), Map.of(), Trigger.USER));
			}
			else if (HELD.contains(state)) {
				cascade.add(Planned.milestone(Transition.M7, change.milestoneId(), Map.of(), Trigger.USER));
			}
		}
		return cascade;
	}

	/** The live entities follow the request without re-keying; removed ones are marked removed (AD-29). */
	private void applyLive(UUID jobId, Changes changes, Instant now, boolean assessment) {
		Timestamp at = Timestamp.from(now);
		for (MilestoneChange change : changes.milestones()) {
			if (change.remove()) {
				this.jdbc.sql("UPDATE job.milestone SET removed_at = :now WHERE id = :id AND job_id = :job")
					.param("now", at).param("id", change.milestoneId()).param("job", jobId).update();
				this.jdbc.sql("""
						UPDATE job.acceptance_criterion SET removed_at = :now WHERE milestone_id = :id AND removed_at IS NULL
						""").param("now", at).param("id", change.milestoneId()).update();
				continue;
			}
			this.jdbc.sql("""
					UPDATE job.milestone SET title = coalesce(:title, title), price_vnd = coalesce(:price, price_vnd),
					    handover_objects = coalesce(CAST(:objects AS TEXT[]), handover_objects)
					WHERE id = :id AND job_id = :job
					""")
				.param("title", change.title() == null ? null : change.title().strip())
				.param("price", change.priceVnd())
				.param("objects", change.objects() == null ? null : MilestoneObjects.array(change.objects()))
				.param("id", change.milestoneId())
				.param("job", jobId)
				.update();
		}
		for (UUID removed : changes.removedCriteria()) {
			this.jdbc.sql("UPDATE job.acceptance_criterion SET removed_at = :now WHERE id = :id AND job_id = :job")
				.param("now", at).param("id", removed).param("job", jobId).update();
		}
		for (EditedCriterion edited : changes.editedCriteria()) {
			this.jdbc.sql("""
					UPDATE job.acceptance_criterion SET statement = :statement, check_steps = :steps WHERE id = :id AND job_id = :job
					""")
				.param("statement", edited.statement().strip())
				.param("steps", edited.checkSteps().strip())
				.param("id", edited.criterionId())
				.param("job", jobId)
				.update();
		}
		for (AddedCriterion added : changes.addedCriteria()) {
			insertCriterion(jobId, added.milestoneId(), added.id(), added.statement(), added.checkSteps(), at);
		}
		for (AddedMilestone added : changes.addedMilestones()) {
			this.jdbc.sql("""
					INSERT INTO job.milestone (id, job_id, position, title, price_vnd, due_on, revision_rounds, created_at,
					    handover_objects)
					VALUES (:id, :job, (SELECT coalesce(max(position) + 1, 0) FROM job.milestone WHERE job_id = :job), :title, :price,
					    :due, :rounds, :now, CAST(:objects AS TEXT[]))
					""")
				.param("objects", MilestoneObjects.array(added.named(assessment)))
				.param("id", added.id())
				.param("job", jobId)
				.param("title", added.title().strip())
				.param("price", added.priceVnd())
				.param("due", added.dueOn())
				.param("rounds", added.revisionRounds())
				.param("now", at)
				.update();
			for (NewCriterion criterion : added.criteria()) {
				insertCriterion(jobId, added.id(), criterion.id(), criterion.statement(), criterion.checkSteps(), at);
			}
		}
	}

	private void insertCriterion(UUID jobId, UUID milestoneId, UUID id, String statement, String checkSteps, Timestamp at) {
		this.jdbc.sql("""
				INSERT INTO job.acceptance_criterion (id, job_id, milestone_id, position, statement, check_steps, created_at)
				VALUES (:id, :job, :milestone,
				    (SELECT coalesce(max(position) + 1, 0) FROM job.acceptance_criterion WHERE milestone_id = :milestone), :statement,
				    :steps, :now)
				""")
			.param("id", id)
			.param("job", jobId)
			.param("milestone", milestoneId)
			.param("statement", statement.strip())
			.param("steps", checkSteps.strip())
			.param("now", at)
			.update();
	}

	private void closeTodos(UUID requestId) {
		this.todos.closeAll(ADD_IMPACT, requestId);
		this.todos.closeAll(ANSWER, requestId);
		this.todos.closeAll(FUND_TOP_UP, requestId);
	}

	/** "1.000.000 VND", as notifications write money. */
	static String vnd(long amount) {
		return String.format(java.util.Locale.ROOT, "%,d", amount).replace(',', '.') + " VND";
	}

	/**
	 * Who hears that a request took effect or lapsed: both sides, and in a Self-mentored Job the Customer once and the
	 * active members (AD-47 exception 12, B-04).
	 */
	private List<Recipient> told(Job job) {
		List<Recipient> told = new ArrayList<>(List.of(new Recipient(job.customerId(), Audience.CUSTOMER)));
		if (job.selfMentored()) {
			this.crews.rows(job.id())
				.stream()
				.filter(CrewService.Row::active)
				.forEach(row -> told.add(new Recipient(row.studentId(), Audience.CREW_ACTIVE)));
		}
		else {
			told.add(new Recipient(Objects.requireNonNull(job.mentorId()), Audience.MENTOR));
		}
		return told;
	}

	private void audit(UUID account, String action, UUID requestId, UUID jobId) {
		this.auditLog.record(AuditEntry.of(AuditActor.user(account), action, AuditObject.of("job.change_request", requestId))
			.forJob(jobId));
	}

	private static @Nullable String blankToNull(@Nullable String text) {
		return text == null || text.isBlank() ? null : text.strip();
	}

	private static ChangeRequest request(ResultSet rs, int n) throws SQLException {
		List<Item> items = JSON.readValue(rs.getString("items"), new TypeReference<List<Item>>() {
		});
		Integer version = rs.getObject("agreement_version_no", Integer.class);
		Changes changes = JSON.readValue(rs.getString("changes"), Changes.class);
		return new ChangeRequest(rs.getObject("id", UUID.class), rs.getObject("job_id", UUID.class),
				Party.valueOf(rs.getString("proposer")), rs.getString("description"), rs.getString("impact"), items,
				rs.getString("status"), instant(rs, "customer_approved_at"), instant(rs, "mentor_confirmed_at"), version,
				rs.getTimestamp("created_at").toInstant(), instant(rs, "closed_at"), changes,
				rs.getObject("top_up_vnd", Long.class), rs.getObject("top_up_milestone_id", UUID.class),
				instant(rs, "answer_by"), rs.getBoolean("dates_moved_alone"));
	}

	private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
		Timestamp at = rs.getTimestamp(column);
		return at == null ? null : at.toInstant();
	}

}
