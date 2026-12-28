package vn.vibefix.job.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.identity.GitHubAccountIds;
import vn.vibefix.job.ClosingLinks;
import vn.vibefix.job.JobRepositoryLinkChanged;
import vn.vibefix.job.internal.Jobs.Job;
import vn.vibefix.product.ProductDirectory;
import vn.vibefix.product.ProductLinks;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.IdGenerator;

/**
 * AD-49's link window (R82): the Customer links a GitHub repository to their Job's Product, replaces it or removes it
 * while the Job is a Draft, Open, Selecting, or in Agreement with no confirmed version; after that the link is fixed
 * until the closing choice. The window is checked before anything is read and again under the Job's lock.
 * A change in Open, Selecting or Agreement tells the applicants ({@link JobRepositoryLinkChanged}); in Agreement it
 * clears the signatures, because the Agreement names the link ({@link Agreements#repositoryChanged}).
 * <p>
 * The team already chosen must not have contributed to the repository linked now (FR-13, FR-81, the author's decision
 * of 2026-12-10): once the Job is published, the link reads the new repository's contributors before its transaction,
 * and under the Job's lock refuses them if the Job's Mentor (not a Customer who mentors their own Job) or a Crew member
 * picked or active is among them, or if they could not be read while there is a team to compare.
 * <p>
 * The last window (R95, Story 26.8 Tier 2): a Job that started with repositories and no link may link one while it is
 * Closing and its closing choice is open with no repository, which {@code repo} answers ({@link ClosingLinks}). It is
 * a window to link once: nothing is replaced or removed in it, and the choice then has its repository. Before any
 * repository is checked, the accepted code must be code a Final Merge can push there at all. In the link's
 * transaction, under the repository's advisory lock, no other Job may be running on the repository (AD-49, R76, the
 * rule J6 enforces), nor wait to start on it with a complete Agreement; then the choice is given the repository and
 * the Job's version moves on, so a command from a page loaded before the link is stale. The contributors are not
 * read: FR-13 and FR-81 guard the choice of a team, which is over. Nobody is told, since there is no applicant, and no
 * Agreement changes.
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

	private final GitHubAccountIds accounts;

	private final ProductDirectory products;

	/** {@code repo}'s answer about the closing choice; looked up on use, since {@code repo} is built after {@code job}. */
	private final ObjectProvider<ClosingLinks> closing;

	RepositoryLinks(JdbcClient jdbc, Jobs jobs, ProductLinks links, Agreements agreements, ApplicationEventPublisher events,
			IdGenerator ids, Clock clock, GitHubAccountIds accounts, ProductDirectory products,
			ObjectProvider<ClosingLinks> closing) {
		this.products = products;
		this.closing = closing;
		this.jdbc = jdbc;
		this.jobs = jobs;
		this.links = links;
		this.agreements = agreements;
		this.events = events;
		this.ids = ids;
		this.clock = clock;
		this.accounts = accounts;
	}

	/**
	 * Links the repository to the Job's Product, in place of the one it had. {@code product} reads GitHub with no lock
	 * held, then records the link in a short transaction that locks the Job first and checks again that the window is
	 * open and that {@code recheck} passes. Never called inside a transaction.
	 * @param recheck what the caller checks again under the Job's lock, such as the caller's standing
	 * @param held the same check, holding what it read until the link commits: used at the closing choice, where a
	 * link is never taken back
	 * @throws ApiException {@code NOT_FOUND} for a Job that is not the Customer's; {@code GUARD_FAILED
	 * REPOSITORY_LINK_FIXED} outside the window; at the closing choice {@code GUARD_FAILED WORKFLOW_FILES_CHANGED},
	 * {@code GUARD_FAILED GITHUB_UNAVAILABLE} and {@code GUARD_FAILED REPOSITORY_HAS_RUNNING_JOB}; as
	 * {@link ProductLinks#link}
	 */
	ProductLinks.Linked link(UUID customerId, UUID jobId, ProductLinks.Link link, Runnable recheck, Runnable held) {
		Job job = this.jobs.find(customerId, jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		if (job.state() == JobState.CLOSING) {
			return linkAtClosing(customerId, job, link, held);
		}
		requireWindow(job);
		AtomicReference<Job> locked = new AtomicReference<>();
		return this.links.link(customerId, job.productId(), link, new ProductLinks.Window(contributors -> {
			Job current = lock(customerId, jobId);
			requireWindow(current);
			recheck.run();
			requireNoTeamContributor(current, contributors);
			locked.set(current);
		}, () -> changed(locked.get()), job.state() != JobState.DRAFT));
	}

	/**
	 * The link at the closing choice (R95, Story 26.8 Tier 2): the window first; then {@code product}'s own checks,
	 * between whose count and whose repository checks the accepted code is asked whether a Final Merge can push it at
	 * all; then the link's transaction, which locks the Job, checks the window and the caller again, records the link
	 * and ends in {@link #linkedAtClosing}.
	 */
	private ProductLinks.Linked linkAtClosing(UUID customerId, Job job, ProductLinks.Link link, Runnable held) {
		requireClosingWindow(job);
		AtomicReference<Job> locked = new AtomicReference<>();
		return this.links.link(customerId, job.productId(), link, new ProductLinks.Window(contributors -> {
			Job current = lock(customerId, job.id());
			requireClosingWindow(current);
			if (this.products.find(current.productId()).filter(ProductDirectory.ProductInfo::linked).isPresent()) {
				// A choice with no repository belongs to a Product with no link. Linking the repository it already has
				// would change nothing, so nothing would give the choice its repository: it is refused instead.
				throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.REPOSITORY_LINK_FIXED);
			}
			held.run();
			locked.set(current);
		}, () -> linkedAtClosing(locked.get()), false, () -> requireReceivable(job.id())));
	}

	/**
	 * What a link at the closing choice does to the Job, in the link's transaction, after {@code product} recorded it
	 * under the repository's advisory lock: the repository must be free of every other Job (AD-49, R76), the closing
	 * choice takes it, and the Job's version moves on. Each refusal throws, which takes the recorded link back.
	 */
	private void linkedAtClosing(Job locked) {
		ProductDirectory.ProductInfo product = this.products.find(locked.productId())
			.filter(ProductDirectory.ProductInfo::linked)
			.orElseThrow(() -> new IllegalStateException("The Product of Job " + locked.id() + " holds no link to bind"));
		long repository = java.util.Objects.requireNonNull(product.repositoryId());
		RepositoryJobs.lock(this.jdbc, repository);
		if (RepositoryJobs.taken(this.jdbc, this.products, repository, locked.id(), true)) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.REPOSITORY_HAS_RUNNING_JOB);
		}
		ClosingLinks.Bound bound = closing()
			.bind(locked.id(), repository, java.util.Objects.requireNonNull(product.repositoryFullName()));
		if (bound == ClosingLinks.Bound.TAKEN) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.REPOSITORY_HAS_RUNNING_JOB);
		}
		if (bound != ClosingLinks.Bound.BOUND) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.REPOSITORY_LINK_FIXED);
		}
		this.jdbc.sql("UPDATE job.job SET version = version + 1, updated_at = :now WHERE id = :id")
			.param("id", locked.id())
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
	}

	/** R95: Closing, with the closing choice open and no repository yet, which {@code repo} answers. */
	private void requireClosingWindow(Job job) {
		if (job.state() != JobState.CLOSING || !closing().open(job.id())) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.REPOSITORY_LINK_FIXED);
		}
	}

	/** R96: code whose history holds a workflow file can be pushed into no repository, whichever is linked. */
	private void requireReceivable(UUID jobId) {
		switch (closing().receivable(jobId)) {
			case WORKFLOW_FILES -> throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.WORKFLOW_FILES_CHANGED);
			case UNAVAILABLE -> throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.GITHUB_UNAVAILABLE);
			case YES -> {
			}
		}
	}

	/** A deployment with no {@code repo} has no closing choice, and so no last window. */
	private ClosingLinks closing() {
		ClosingLinks closing = this.closing.getIfAvailable();
		if (closing == null) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.REPOSITORY_LINK_FIXED);
		}
		return closing;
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

	/**
	 * FR-13 and FR-81 at the link: the Job's Mentor, unless the Customer mentors it themself, and its Crew rows picked
	 * or active must not be among the new repository's contributors, read before the transaction.
	 * @throws ApiException {@code GUARD_FAILED TEAM_MEMBER_IS_CONTRIBUTOR}; {@code GUARD_FAILED
	 * REPOSITORY_CONTRIBUTORS_UNKNOWN} when there is a team and the contributors are unknown (fails closed, A-03)
	 */
	private void requireNoTeamContributor(Job locked, Optional<Set<Long>> contributors) {
		List<UUID> team = new ArrayList<>();
		if (locked.mentorId() != null && !locked.mentorId().equals(locked.customerId())) {
			team.add(locked.mentorId());
		}
		team.addAll(this.jdbc.sql("""
				SELECT member_account_id FROM job.crew_row WHERE job_id = :job AND status IN ('ASSIGNED', 'ACTIVE')
				ORDER BY created_at
				""").param("job", locked.id()).query(UUID.class).list());
		if (team.isEmpty()) {
			return;
		}
		Set<Long> ids = contributors
			.orElseThrow(() -> new ApiException(ErrorCode.GUARD_FAILED, JobReason.REPOSITORY_CONTRIBUTORS_UNKNOWN));
		for (UUID person : team) {
			Optional<Long> github = this.accounts.githubUserId(person);
			if (github.isPresent() && ids.contains(github.get())) {
				throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.TEAM_MEMBER_IS_CONTRIBUTOR);
			}
		}
	}

	/**
	 * R82: a Draft, Open, Selecting, or an Agreement with no confirmed version. Closing is never in it: the link at
	 * the closing choice has its own window, and nothing is replaced or removed there.
	 */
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
