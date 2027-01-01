package vn.vibefix.job.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.job.MilestoneFunding;
import vn.vibefix.job.internal.JobLifecycle.Applied;
import vn.vibefix.job.internal.JobLifecycle.Planned;
import vn.vibefix.job.internal.Jobs.Job;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;

/**
 * {@link MilestoneFunding} (FR-41, AD-4): the Milestones of a Job whose Agreement is confirmed, and M1
 * with its cascade. Milestone 1 of a Job in Agreement funds with J6 first; J7 waits for {@code repo}'s Setup (Story
 * 23.11a), except for a Job with no repositories, which J7 makes Active in the same cascade (Story 26.3). A later
 * Milestone funds with M1 alone.
 */
@Component
class Fundings implements MilestoneFunding {

	private static final UUID DRY_RUN = new UUID(0, 0);

	private final JdbcClient jdbc;

	private final JobLifecycle lifecycle;

	private final ObjectProvider<ChangeRequests> requests;

	private final ObjectProvider<J6Start> start;

	Fundings(JdbcClient jdbc, JobLifecycle lifecycle, ObjectProvider<ChangeRequests> requests, ObjectProvider<J6Start> start) {
		this.start = start;
		this.jdbc = jdbc;
		this.lifecycle = lifecycle;
		this.requests = requests;
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<TopUp> topUpOf(UUID jobId) {
		ChangeRequests requests = this.requests.getObject();
		return waiting(requests, jobId)
			.map(request -> new TopUp(request.id(), request.topUpMilestoneId(),
					requests.milestones(jobId)
						.stream()
						.filter(milestone -> milestone.id().equals(request.topUpMilestoneId()))
						.findFirst()
						.map(ChangeRequests.LiveMilestone::number)
						.orElse(0),
					request.topUpVnd()));
	}

	@Override
	@Transactional(readOnly = true)
	public @Nullable ApiException topUpRefusal(UUID jobId) {
		Job job = job(jobId).orElse(null);
		if (job == null) {
			return new ApiException(ErrorCode.NOT_FOUND);
		}
		if (job.frozenAt() != null) {
			return new ApiException(ErrorCode.CONFLICT, JobReason.JOB_FROZEN);
		}
		ChangeRequests requests = this.requests.getObject();
		ChangeRequests.ChangeRequest waiting = waiting(requests, jobId).orElse(null);
		// AD-14: no order for a payment that would not apply the request.
		return waiting == null ? new ApiException(ErrorCode.GUARD_FAILED, JobReason.NO_TOP_UP)
				: requests.topUpRefusal(job, waiting);
	}

	/** The Job's Change Request that waits for its top-up, with the amount and the Milestone it names. */
	private static Optional<ChangeRequests.ChangeRequest> waiting(ChangeRequests requests, UUID jobId) {
		return requests.open(jobId)
			.filter(request -> "AWAITING_TOP_UP".equals(request.status()) && request.topUpVnd() != null
					&& request.topUpMilestoneId() != null);
	}

	@Override
	@Transactional
	public Optional<TopUp> tryTopUp(UUID jobId, UUID changeRequestId, UUID paymentOrderId) {
		Optional<TopUp> waiting = topUpOf(jobId).filter(topUp -> topUp.changeRequestId().equals(changeRequestId));
		if (waiting.isEmpty() || !this.requests.getObject().applyTopUp(jobId, changeRequestId)) {
			return Optional.empty();
		}
		return waiting;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void lockForOrder(UUID jobId) {
		this.jdbc.sql("SELECT id FROM job.job WHERE id = :id FOR UPDATE").param("id", jobId).query(UUID.class).optional();
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<FundingJob> forCustomer(UUID customerId, UUID jobId) {
		return byId(jobId).filter(job -> job.customerId().equals(customerId));
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<FundingJob> byId(UUID jobId) {
		return job(jobId).filter(job -> job.agreementVersionNo() != null)
			.map(this::view);
	}

	@Override
	@Transactional(readOnly = true)
	public List<FundingJob> ofMentor(UUID mentorId) {
		return this.jdbc.sql("SELECT " + Jobs.COLUMNS + " FROM job.job WHERE mentor_account_id = :mentor AND NOT self_mentored"
				+ " AND agreement_version_no IS NOT NULL AND " + Jobs.LIVE + " ORDER BY updated_at DESC, id")
			.param("mentor", mentorId)
			.query(Jobs::job)
			.list()
			.stream()
			.map(this::view)
			.toList();
	}

	private FundingJob view(Job job) {
		return new FundingJob(job.id(), job.productId(), job.customerId(), job.mentorId(), job.title(), job.state().name(),
				job.version(), job.frozenAt() != null, job.agreementVersionNo(), milestones(job.id()));
	}

	@Override
	@Transactional(readOnly = true)
	public @Nullable ApiException refusal(UUID jobId, UUID milestoneId) {
		Job job = job(jobId).orElse(null);
		if (job == null) {
			return new ApiException(ErrorCode.NOT_FOUND);
		}
		return this.lifecycle.refusal(jobId, Trigger.SYSTEM, cascade(job, milestoneId, DRY_RUN, null));
	}

	@Override
	@Transactional
	public Optional<Funded> tryFund(UUID jobId, UUID milestoneId, UUID paymentOrderId, long paidVnd) {
		Job job = job(jobId).orElse(null);
		if (job == null) {
			return Optional.empty();
		}
		Optional<List<Applied>> applied = this.lifecycle.tryApplyCascade(jobId, Trigger.SYSTEM,
				cascade(job, milestoneId, paymentOrderId, paidVnd));
		if (applied.isEmpty()) {
			return Optional.empty();
		}
		UUID transition = applied.get()
			.stream()
			.filter(step -> "FUNDED".equals(step.to()))
			.map(Applied::transitionId)
			.findFirst()
			.orElseThrow();
		return milestones(jobId).stream()
			.filter(milestone -> milestone.milestoneId().equals(milestoneId))
			.findFirst()
			.map(milestone -> new Funded(transition, milestone.number()));
	}

	/**
	 * AD-4: Milestone 1 of a Job in Agreement funds with J6 first. Only a Job with no repositories reaches J7 from here
	 * (Story 26.3): since Story 23.11a an Assessment Job with repositories has a Setup of its own, which copies the Source Repository into one private read-only
	 * repository on the Customer's GitHub Actions and applies J7 once that copy reads back (R6, FR-18).
	 * @param paidVnd the verified payment M1 compares with the Milestone's price; {@code null} for the dry run, which
	 * has no payment to compare
	 */
	private List<Planned> cascade(Job job, UUID milestoneId, UUID paymentOrderId, @Nullable Long paidVnd) {
		List<Planned> cascade = new ArrayList<>();
		boolean starts = job.state() == JobState.AGREEMENT;
		if (starts) {
			cascade.add(Planned.job(Transition.J6));
		}
		cascade.add(Planned.milestone(Transition.M1, milestoneId, paidVnd == null ? Map.of("paymentOrderId", paymentOrderId)
				: Map.of("paymentOrderId", paymentOrderId, M1Fund.PAID_VND, paidVnd)));
		if (starts && !this.start.getObject().repositories(job)) {
			// Story 26.3 (R86): no repository to set up, so the Job is Active at once, with no setup, invitation or wait.
			cascade.add(new Planned(Transition.J7, null, Map.of(J7Activate.NO_REPOSITORIES, true), null));
		}
		return cascade;
	}

	private Optional<Job> job(UUID jobId) {
		return this.jdbc.sql("SELECT " + Jobs.COLUMNS + " FROM job.job WHERE id = :id AND " + Jobs.LIVE)
			.param("id", jobId)
			.query(Jobs::job)
			.optional();
	}

	private List<FundingMilestone> milestones(UUID jobId) {
		return this.jdbc.sql("""
				SELECT id, title, coalesce(price_vnd, 0) AS price, state,
				       row_number() OVER (ORDER BY position, created_at, id) AS n
				FROM job.milestone WHERE job_id = :job AND removed_at IS NULL ORDER BY position, created_at, id
				""")
			.param("job", jobId)
			.query((rs, n) -> new FundingMilestone(rs.getObject("id", UUID.class), rs.getInt("n"), rs.getString("title"),
					rs.getLong("price"), rs.getString("state")))
			.list();
	}

}
