package vn.vibefix.job.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import vn.vibefix.job.internal.JobLifecycle.Applying;
import vn.vibefix.job.internal.Jobs.Job;
import vn.vibefix.notification.Audience;
import vn.vibefix.notification.NotificationRequest;
import vn.vibefix.notification.Notifications;
import vn.vibefix.notification.Recipient;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;

/**
 * M1 (FR-41): the verified payment of a Milestone's Payment Order makes it Funded. Its guards: no
 * other Held Milestone, the Job in Agreement (Milestone 1, after FR-17) or Active, the Milestone
 * the first Planned one, and the payment the Milestone's price as it stands (AD-14): an order is made for the price of
 * its day, and a Change Request may have moved the price since (FR-36). It records when, which bounds the Milestone's
 * split parties (FR-42, AD-41); the Mentor and the active Crew are told, and its due date is watched (FR-48). It only
 * runs in a cascade, after J6 for Milestone 1.
 */
@Component
class M1Fund implements JobLifecycle.Step {

	static final String FUNDED = "job.milestone_funded";

	/** The input that carries the verified payment in whole VND, a {@code Long}; a dry run has none. */
	static final String PAID_VND = "paidVnd";

	private final JdbcClient jdbc;

	private final CrewService crews;

	private final Notifications notifications;

	private final DueDates dueDates;

	M1Fund(JdbcClient jdbc, CrewService crews, Notifications notifications, DueDates dueDates) {
		this.jdbc = jdbc;
		this.crews = crews;
		this.notifications = notifications;
		this.dueDates = dueDates;
	}

	@Override
	public Transition transition() {
		return Transition.M1;
	}

	/**
	 * @throws ApiException {@code GUARD_FAILED MILESTONE_HELD}, or {@code MILESTONE_NOT_FUNDABLE}, also for a payment
	 * that is not the Milestone's price
	 */
	@Override
	public void check(Applying applying) {
		Job job = applying.job();
		UUID milestone = applying.milestoneId();
		Boolean held = this.jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM job.milestone WHERE job_id = :job AND id <> :id AND removed_at IS NULL
				    AND state IN ('FUNDED', 'REVISION_REQUESTED', 'SUBMITTED'))
				""").param("job", job.id()).param("id", milestone).query(Boolean.class).single();
		if (held) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.MILESTONE_HELD);
		}
		UUID next = this.jdbc.sql("""
				SELECT id FROM job.milestone WHERE job_id = :job AND removed_at IS NULL AND state = 'PLANNED'
				ORDER BY position, created_at, id LIMIT 1
				""").param("job", job.id()).query(UUID.class).optional().orElse(null);
		boolean first = milestone.equals(firstMilestone(job.id()));
		boolean agreement = job.state() == JobState.AGREEMENT && job.agreementVersionNo() != null && first;
		if (!milestone.equals(next) || !(agreement || job.state() == JobState.ACTIVE)) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.MILESTONE_NOT_FUNDABLE);
		}
		if (!applying.dryRun()) {
			// AD-14: read under the Job lock, which a Change Request also takes to write a price. A dry run asks
			// whether an order may be made, and has no payment yet.
			long price = this.jdbc.sql("SELECT coalesce(price_vnd, 0) FROM job.milestone WHERE id = :id AND job_id = :job")
				.param("id", milestone)
				.param("job", job.id())
				.query(Long.class)
				.single();
			if (price != (Long) applying.input(PAID_VND)) {
				throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.MILESTONE_NOT_FUNDABLE);
			}
		}
	}

	@Override
	public void apply(Applying applying) {
		UUID job = applying.job().id();
		applying.set("funded_at", applying.now());
		this.dueDates.fundedLate(applying);
		applying.fact("milestoneId", applying.milestoneId().toString());
		applying.fact("paymentOrderId", String.valueOf(applying.input("paymentOrderId")));
		applying.fact("number", String.valueOf(number(job, applying.milestoneId())));
	}

	@Override
	public void afterWrite(Applying applying) {
		Job job = applying.job();
		List<Recipient> team = new ArrayList<>(List.of(new Recipient(Objects.requireNonNull(job.mentorId()), Audience.MENTOR)));
		this.crews.rows(job.id())
			.stream()
			.filter(row -> "ACTIVE".equals(row.status()))
			.forEach(row -> team.add(new Recipient(row.studentId(), Audience.CREW_ACTIVE)));
		this.notifications.send(new NotificationRequest(FUNDED, applying.transitionId(), team,
				Map.of("job", job.title(), "n", String.valueOf(number(job.id(), applying.milestoneId()))), "/cong-viec/" + job.id(),
				job.id(), null));
		this.dueDates.schedule(job.id(), applying.milestoneId());
		this.dueDates.announce(applying);
	}

	private UUID firstMilestone(UUID jobId) {
		return this.jdbc.sql("""
				SELECT id FROM job.milestone WHERE job_id = :job AND removed_at IS NULL ORDER BY position, created_at, id LIMIT 1
				""").param("job", jobId).query(UUID.class).optional().orElse(null);
	}

	/** The Milestone's number from 1, in the Agreement's order. */
	int number(UUID jobId, UUID milestoneId) {
		return this.jdbc.sql("""
				SELECT n FROM (SELECT id, row_number() OVER (ORDER BY position, created_at, id) AS n FROM job.milestone
				    WHERE job_id = :job AND removed_at IS NULL) numbered WHERE id = :id
				""").param("job", jobId).param("id", milestoneId).query(Integer.class).single();
	}

}
