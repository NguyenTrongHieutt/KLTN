package vn.vibefix.job.internal;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import vn.vibefix.audit.AuditActor;
import vn.vibefix.audit.AuditEntry;
import vn.vibefix.audit.AuditLog;
import vn.vibefix.audit.AuditObject;
import vn.vibefix.job.internal.JobLifecycle.Applying;
import vn.vibefix.job.internal.Jobs.Job;
import vn.vibefix.notification.Audience;
import vn.vibefix.notification.NotificationRequest;
import vn.vibefix.notification.Notifications;
import vn.vibefix.notification.Recipient;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.timers.DeadlineRequest;
import vn.vibefix.timers.Deadlines;

/**
 * M5 (FR-33, FR-35, AD-5): the Customer accepts the current handover, or Auto-acceptance does (Story
 * 6.4). The Milestone records when and whether automatically, and its one split is created with its
 * parties fixed (AD-29, AD-41); the Customer and the Mentor get {@code job.milestone_accepted}.
 * {@code delivery} then has {@code payment} write the RELEASE_POOLED in the same transaction, so nobody is
 * paid at the release. With a Planned Milestone after it, the Customer hears that it waits for payment, and
 * {@link MilestoneUnfunded} reminds both sides if it still does 14 days later (FR-41).
 * <p>
 * In a Self-mentored Job {@code job.milestone_accepted} goes to the Customer and the active Crew members, who handed
 * over (AD-47 exception 12 b, Story 25.5).
 */
@Component
class M5Accept implements JobLifecycle.Step {

	static final String ACCEPTED = "job.milestone_accepted";

	private final JdbcClient jdbc;

	private final M1Fund numbers;

	static final String AUTO_ACCEPTED = "job.milestone_auto_accepted";

	private final Notifications notifications;

	private final AuditLog auditLog;

	private final ClosureProposals closures;

	private final Deadlines deadlines;

	private final JobMilestoneSplits splits;

	private final CrewService crews;

	/** The next Planned Milestone and its price. */
	private record Next(UUID id, long priceVnd) {
	}

	private final CancellationMoot moot;

	private final ObjectProvider<ConfirmedCriteria> criteria;

	M5Accept(JdbcClient jdbc, M1Fund numbers, Notifications notifications, AuditLog auditLog, ClosureProposals closures,
			Deadlines deadlines, JobMilestoneSplits splits, CrewService crews, CancellationMoot moot,
			ObjectProvider<ConfirmedCriteria> criteria) {
		this.criteria = criteria;
		this.moot = moot;
		this.crews = crews;
		this.splits = splits;
		this.jdbc = jdbc;
		this.deadlines = deadlines;
		this.numbers = numbers;
		this.notifications = notifications;
		this.auditLog = auditLog;
		this.closures = closures;
	}

	@Override
	public Transition transition() {
		return Transition.M5;
	}

	/**
	 * @throws ApiException {@code FORBIDDEN CUSTOMER_ONLY}; {@code STALE STATE_CHANGED} or {@code HANDOVER_CHANGED};
	 * {@code GUARD_FAILED HANDOVER_NOT_MERGED} for a Code Job whose merge did not come first
	 */
	@Override
	public void check(Applying applying) {
		requireCustomerOnCurrent(this.jdbc, applying);
		// AD-50 fact 3 (Story 26.3): a Milestone that names code is merged before it is accepted.
		if (this.criteria.getObject().namesCode(applying.job().id(), applying.milestoneId()) && !applying.has("merged")) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.HANDOVER_NOT_MERGED);
		}
		// AD-29: a release needs a split party, checked here, before every write of the transition. A Self-mentored
		// Job's handover has none once every member with a part of it left (R72). A Code Job's merge is not requested
		// for such a handover and no member leaves while it runs or, after a failure, is unresolved, so after a merge
		// only an account locked meanwhile can leave M5 without a party.
		this.splits.requireParty(applying.job(), applying.milestoneId(), applying.from(), applying.now());
	}

	@Override
	public void apply(Applying applying) {
		boolean auto = applying.trigger() == Trigger.AUTO;
		applying.set("accepted_at", applying.now());
		applying.set("auto_accepted", auto);
		applying.fact("milestoneId", applying.milestoneId().toString());
		applying.fact("handoverId", applying.input("handoverId").toString());
		applying.fact("number", String.valueOf(this.numbers.number(applying.job().id(), applying.milestoneId())));
		applying.fact("auto", String.valueOf(auto));
	}

	@Override
	public void afterWrite(Applying applying) {
		Job job = applying.job();
		boolean auto = applying.trigger() == Trigger.AUTO;
		this.splits.createAtRelease(job, applying.milestoneId(), this.numbers.number(job.id(), applying.milestoneId()),
				applying.from(), applying.now());
		// A Self-mentored Job's open cancellation asked the members about this Milestone while it was held.
		this.moot.heldChanged(job);
		if (auto) {
			this.auditLog.record(AuditEntry.of(AuditActor.system(), AUTO_ACCEPTED,
					AuditObject.of("job.milestone", applying.milestoneId())).forJob(job.id()));
		}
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
		this.notifications.send(new NotificationRequest(ACCEPTED, applying.transitionId(), told,
				Map.of("n", String.valueOf(this.numbers.number(job.id(), applying.milestoneId())), "job", job.title(), "how",
						auto ? "tự nghiệm thu" : "nghiệm thu"),
				"/cong-viec/" + job.id() + "/ban-giao/" + applying.input("handoverId"), job.id(), null));
		next(job.id()).ifPresent(next -> awaitFunding(applying, job, next));
		this.closures.proposeAutomatically(job, applying.transitionId());
	}

	/** FR-41: the next Milestone waits for the Customer's payment, with its 14-day reminder. */
	private void awaitFunding(Applying applying, Job job, Next next) {
		int n = this.numbers.number(job.id(), next.id());
		UUID cause = UUID.nameUUIDFromBytes((job.id() + ":funding:" + next.id()).getBytes(StandardCharsets.UTF_8));
		this.notifications.send(new NotificationRequest(AgreementReviews.AWAITING_FUNDING, cause,
				List.of(new Recipient(job.customerId(), Audience.CUSTOMER)),
				Map.of("job", job.title(), "n", String.valueOf(n), "amount", AgreementReviews.vnd(next.priceVnd())),
				"/cong-viec/" + job.id(), job.id(), null));
		this.deadlines.schedule(new DeadlineRequest(MilestoneUnfunded.KEY, next.id(), applying.milestoneId().toString(), job.id(),
				applying.now().plus(MilestoneUnfunded.WAIT)));
	}

	private Optional<Next> next(UUID jobId) {
		return this.jdbc.sql("""
				SELECT id, price_vnd FROM job.milestone WHERE job_id = :job AND state = 'PLANNED' AND removed_at IS NULL
				ORDER BY position, created_at, id LIMIT 1
				""").param("job", jobId).query((rs, n) -> new Next(rs.getObject("id", UUID.class), rs.getLong("price_vnd")))
			.optional();
	}

	/** The actor is the Customer, the Job is Active, and the handover is the Milestone's current one. */
	static void requireCustomerOnCurrent(JdbcClient jdbc, Applying applying) {
		Job job = applying.job();
		if (applying.trigger() == Trigger.USER && !Objects.equals(applying.actor().accountId(), job.customerId())) {
			throw new ApiException(ErrorCode.FORBIDDEN, JobReason.CUSTOMER_ONLY);
		}
		if (job.state() != JobState.ACTIVE) {
			throw new ApiException(ErrorCode.STALE, JobReason.STATE_CHANGED);
		}
		UUID current = jdbc.sql("SELECT handover_id FROM job.milestone WHERE id = :id")
			.param("id", applying.milestoneId())
			.query(UUID.class)
			.optional()
			.orElse(null);
		if (!Objects.equals(current, applying.input("handoverId"))) {
			throw new ApiException(ErrorCode.STALE, JobReason.HANDOVER_CHANGED);
		}
	}

}
