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
import vn.vibefix.product.ProductDirectory;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;

/**
 * J6 (FR-41): Milestone 1 is being funded, and the Job starts. Its guards are FR-17's confirmed
 * Agreement and the guard tagged FR-75 (R7, Story 21.5): at least one counted {@code ACTIVE} Crew row, an unlocked
 * member who signed, for every Job Type, read under the Job lock the cascade holds; a Code Job also takes the
 * Product's advisory lock and needs no other Code Job of the Product in Starting, Active, or Closing (AD-4, backed by
 * an index), and for a Code Job tells everyone the repositories are being prepared. It only runs in M1's cascade.
 */
@Component
class J6Start implements JobLifecycle.Step {

	static final String STARTING = "job.job_starting";

	private final JdbcClient jdbc;

	private final CrewService crews;

	private final Notifications notifications;

	private final ProductDirectory products;

	J6Start(JdbcClient jdbc, CrewService crews, Notifications notifications, ProductDirectory products) {
		this.products = products;
		this.jdbc = jdbc;
		this.crews = crews;
		this.notifications = notifications;
	}

	@Override
	public Transition transition() {
		return Transition.J6;
	}

	/**
	 * @throws ApiException {@code GUARD_FAILED AGREEMENT_NOT_CONFIRMED}, {@code NO_SIGNED_CREW}, or
	 * {@code REPOSITORY_HAS_RUNNING_JOB} (AD-49, R76)
	 */
	@Override
	public void check(Applying applying) {
		Job job = applying.job();
		if (job.agreementVersionNo() == null) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.AGREEMENT_NOT_CONFIRMED);
		}
		if (this.crews.countedActive(job.id()).isEmpty()) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.NO_SIGNED_CREW);
		}
		// AD-49, R76: at most one Job that is no Assessment runs per linked repository; an unlinked Job never collides.
		// The link is fixed once the Agreement is complete (R82), so the Product's link read here is the one J6 decides on.
		Long repository = job.assessment() ? null
				: this.products.find(job.productId()).map(ProductDirectory.ProductInfo::repositoryId).orElse(null);
		if (repository != null) {
			if (!applying.dryRun()) {
				this.jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:repository, 0))")
					.param("repository", ProductDirectory.repositoryLockKey(repository))
					.query(Object.class)
					.single();
			}
			List<UUID> linked = this.products.linkedTo(repository);
			Boolean running = linked.isEmpty() ? Boolean.FALSE : this.jdbc.sql("""
					SELECT EXISTS (SELECT 1 FROM job.job WHERE product_id IN (:products) AND id <> :id
					    AND state IN ('STARTING', 'ACTIVE', 'CLOSING') AND job_types <> ARRAY['ASSESSMENT']::TEXT[])
					""").param("products", linked).param("id", job.id()).query(Boolean.class).single();
			if (running) {
				throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.REPOSITORY_HAS_RUNNING_JOB);
			}
		}
	}

	@Override
	public void apply(Applying applying) {
		// AD-50 fact 2, R86 (Story 26.3): J6 decides once whether the Job has repositories, and every repository step
		// reads it. Until Story 26.7 a Milestone names code only when the Product has a linked repository, so the link
		// decides; an Assessment with a link has its read-only copy. repo sets them up on J6 (Story 7.2).
		boolean repositories = repositories(applying.job());
		applying.fact("repositories", String.valueOf(repositories));
		this.jdbc.sql("UPDATE job.job SET has_repositories = :repositories WHERE id = :id")
			.param("repositories", repositories)
			.param("id", applying.job().id())
			.update();
		// FR-40, Story 25.4: one column records both stalls, so an Agreement stall that passed before the Job went on is
		// forgotten here, in J6's own transaction. Nobody then cancels alone in Starting before its own period, and
		// the Starting stall is still recorded and told when it passes.
		this.jdbc.sql("UPDATE job.job SET stall_deadline_passed_at = NULL WHERE id = :id AND stall_deadline_passed_at IS NOT NULL")
			.param("id", applying.job().id())
			.update();
	}

	/** Whether the Job gets repositories at its start (Story 26.3): its Product has a linked repository. */
	boolean repositories(Job job) {
		return this.products.find(job.productId()).map(ProductDirectory.ProductInfo::linked).orElse(false);
	}

	@Override
	public void afterWrite(Applying applying) {
		Job job = applying.job();
		// "The repositories are being prepared" is told only where a Working Repository is made.
		if (job.assessment() || !repositories(job)) {
			return;
		}
		List<Recipient> everyone = new ArrayList<>(List.of(new Recipient(job.customerId(), Audience.CUSTOMER),
				new Recipient(Objects.requireNonNull(job.mentorId()), Audience.MENTOR)));
		this.crews.rows(job.id())
			.stream()
			.filter(CrewService.Row::active)
			.forEach(row -> everyone.add(new Recipient(row.studentId(), Audience.CREW_ACTIVE)));
		this.notifications.send(new NotificationRequest(STARTING, applying.transitionId(), everyone, Map.of("job", job.title()),
				"/cong-viec/" + job.id(), job.id(), null));
	}

}
