package vn.vibefix.job.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.job.JobRepositoryLinkChanged;
import vn.vibefix.job.internal.Jobs.Job;
import vn.vibefix.product.ProductLinks;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.IdGenerator;

/**
 * AD-49's link window (R82): the Customer links a GitHub repository to their Job's Product, replaces it or removes it
 * while the Job is a Draft, Open, Selecting, or in Agreement with no confirmed version; after that the link is fixed
 * until the closing choice (Story 26.8). The window is checked before anything is read and again under the Job's lock.
 * A change in Open, Selecting or Agreement tells the applicants ({@link JobRepositoryLinkChanged}); in Agreement it
 * clears the signatures, because the Agreement names the link ({@link Agreements#repositoryChanged}).
 */
@Component
class RepositoryLinks {

	private final JdbcClient jdbc;

	private final Jobs jobs;

	private final ProductLinks links;

	private final Agreements agreements;

	private final ApplicationEventPublisher events;

	private final IdGenerator ids;

	private final Clock clock;

	RepositoryLinks(JdbcClient jdbc, Jobs jobs, ProductLinks links, Agreements agreements, ApplicationEventPublisher events,
			IdGenerator ids, Clock clock) {
		this.jdbc = jdbc;
		this.jobs = jobs;
		this.links = links;
		this.agreements = agreements;
		this.events = events;
		this.ids = ids;
		this.clock = clock;
	}

	/**
	 * Links the repository to the Job's Product, in place of the one it had. {@code product} reads GitHub with no lock
	 * held, then records the link in a short transaction that locks the Job first and checks again that the window is
	 * open and that {@code recheck} passes. Never called inside a transaction.
	 * @param recheck what the caller checks again under the Job's lock, such as the caller's standing
	 * @throws ApiException {@code NOT_FOUND} for a Job that is not the Customer's; {@code GUARD_FAILED
	 * REPOSITORY_LINK_FIXED} outside the window; as {@link ProductLinks#link}
	 */
	ProductLinks.Linked link(UUID customerId, UUID jobId, ProductLinks.Link link, Runnable recheck) {
		Job job = this.jobs.find(customerId, jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		requireWindow(job);
		AtomicReference<Job> locked = new AtomicReference<>();
		return this.links.link(customerId, job.productId(), link, new ProductLinks.Window(() -> {
			Job current = lock(customerId, jobId);
			requireWindow(current);
			recheck.run();
			locked.set(current);
		}, () -> changed(locked.get())));
	}

	/**
	 * Removes the link of the Job's Product, under the Job's lock; with none nothing changes.
	 * @throws ApiException {@code NOT_FOUND} for a Job that is not the Customer's; {@code GUARD_FAILED
	 * REPOSITORY_LINK_FIXED} outside the window
	 */
	@Transactional
	void unlink(UUID customerId, UUID jobId) {
		Job locked = lock(customerId, jobId);
		requireWindow(locked);
		if (this.links.unlink(customerId, locked.productId())) {
			changed(locked);
		}
	}

	/**
	 * What a changed link does to the Job, in the link's transaction: in Agreement the Job's version moves on and the
	 * signatures are cleared; once published, the applicants are told.
	 */
	private void changed(Job locked) {
		if (locked.state() == JobState.AGREEMENT) {
			this.jdbc.sql("UPDATE job.job SET version = version + 1, updated_at = :now WHERE id = :id")
				.param("id", locked.id())
				.param("now", Timestamp.from(this.clock.instant()))
				.update();
			this.agreements.repositoryChanged(locked);
		}
		if (locked.state() != JobState.DRAFT) {
			this.events.publishEvent(
					new JobRepositoryLinkChanged(this.ids.newId(), locked.id(), locked.state() == JobState.AGREEMENT));
		}
	}

	/** R82: a Draft, Open, Selecting, or an Agreement with no confirmed version. */
	private static void requireWindow(Job job) {
		boolean open = switch (job.state()) {
			case DRAFT, OPEN, SELECTING -> true;
			case AGREEMENT -> job.agreementVersionNo() == null;
			default -> false;
		};
		if (!open) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.REPOSITORY_LINK_FIXED);
		}
	}

	/** The Customer's live Job, locked (AD-4); anyone else's is {@code NOT_FOUND}. */
	private Job lock(UUID customerId, UUID jobId) {
		return this.jdbc.sql("SELECT " + Jobs.COLUMNS + " FROM job.job WHERE id = :id AND customer_account_id = :customer AND "
				+ Jobs.LIVE + " FOR UPDATE")
			.param("id", jobId)
			.param("customer", customerId)
			.query(Jobs::job)
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
	}

}
