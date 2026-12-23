package vn.vibefix.repo.internal;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import vn.vibefix.audit.AuditActor;
import vn.vibefix.audit.AuditEntry;
import vn.vibefix.audit.AuditLog;
import vn.vibefix.audit.AuditObject;
import vn.vibefix.github.GitHubException;
import vn.vibefix.github.PlatformRepositories;
import vn.vibefix.github.PlatformRepositories.PlatformRepository;
import vn.vibefix.job.JobBusy.BusyJob;
import vn.vibefix.repo.internal.JobSetups.Setup;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.RateLimitedException;

/**
 * "Tải mã về máy" (R97, R98, FR-38, Story 26.8; proven by Spike S7 part C): the Customer's browser downloads the Job's
 * accepted code from GitHub, with no GitHub account. On the Customer's request the Platform App asks GitHub for the
 * archive of the Intermediary Repository, and the address GitHub answers with is handed to the browser. vibefix
 * neither downloads nor stores the code, so the retired ZIP Fallback does not come back.
 * <p>
 * The archive is taken at the commit the last recorded merge left on the Intermediary default branch, the head J9's
 * guard expects (SG-9): it is the accepted code and nothing else, whatever the branch holds when the Customer asks.
 * A record can be lost, and the archive would then be the code from before that merge, so the pull requests with no
 * recorded merge are read back first ({@link CodeReceipts#mergesReadBack}); while GitHub does not answer for one, no
 * address is handed out.
 * <p>
 * The address opens with no credential for a few minutes. It is asked for only when the Customer asks, returned to
 * them alone, and never logged, audited or stored; the request itself is audited before the address leaves. It
 * records no receipt: the Customer still confirms "Tôi đã tự tải / clone từ GitHub" ({@link CodeReceipts}).
 * <p>
 * Each request spends calls of the Platform App's one budget on GitHub, which every Job's operations share, so a Job
 * gets {@value #PER_JOB} addresses in {@link #WINDOW}: an address lasts about five minutes, and nobody downloading
 * needs more. The count is in memory, so per application instance and from scratch after a restart, as the Actions
 * exchange's limits are.
 * <p>
 * No transaction spans the read of GitHub.
 */
@Component
class CodeDownloads {

	private static final Logger log = LoggerFactory.getLogger(CodeDownloads.class);

	/** Addresses a Job may ask for in {@link #WINDOW}; the next is refused {@code DOWNLOAD_LIMIT}. */
	static final int PER_JOB = 10;

	static final Duration WINDOW = Duration.ofMinutes(10);

	/** Jobs counted before finished windows are dropped, so the count cannot grow without end. */
	private static final int MAX_TRACKED = 10_000;

	private record Window(long start, int count) {
	}

	private final Map<UUID, Window> asked = new ConcurrentHashMap<>();

	private final CodeReceipts receipts;

	private final FinalMerges merges;

	private final PlatformRepositories repositories;

	private final AuditLog auditLog;

	private final TransactionTemplate transactions;

	private final Clock clock;

	CodeDownloads(CodeReceipts receipts, FinalMerges merges, PlatformRepositories repositories, AuditLog auditLog,
			PlatformTransactionManager transactions, Clock clock) {
		this.receipts = receipts;
		this.merges = merges;
		this.repositories = repositories;
		this.auditLog = auditLog;
		this.transactions = new TransactionTemplate(transactions);
		this.clock = clock;
	}

	/**
	 * The address of the archive of the Job's accepted code, for its Customer.
	 * @throws ApiException {@code CONFLICT NO_CODE_TO_DOWNLOAD} for a Job that is not Closing or ended, holds no
	 * accepted code, or whose repositories were deleted; {@code GUARD_FAILED DOWNLOAD_UNAVAILABLE} when GitHub names
	 * no address now
	 * @throws RateLimitedException {@code DOWNLOAD_LIMIT} past {@value #PER_JOB} requests of the Job in {@link #WINDOW}
	 */
	URI address(BusyJob job, UUID customerId) {
		if (!CodeReceipts.ending(job)) {
			throw new ApiException(ErrorCode.CONFLICT, RepoReason.NO_CODE_TO_DOWNLOAD);
		}
		// Counted before GitHub is asked: a request GitHub refuses has spent its calls too.
		count(job.jobId());
		if (!this.receipts.mergesReadBack(job.jobId())) {
			throw new ApiException(ErrorCode.GUARD_FAILED, RepoReason.DOWNLOAD_UNAVAILABLE);
		}
		Setup setup = this.receipts.downloadable(job) ? this.receipts.downloadFrom(job.jobId()).orElse(null) : null;
		PlatformRepository intermediary = setup == null ? null : setup.intermediary();
		String approved = setup == null ? null : setup.approvedSha();
		if (setup == null || intermediary == null || approved == null) {
			throw new ApiException(ErrorCode.CONFLICT, RepoReason.NO_CODE_TO_DOWNLOAD);
		}
		String sha = this.merges.expectedHead(job.jobId(), approved);
		URI address;
		try {
			address = this.repositories.archiveAddress(intermediary, sha);
		}
		catch (GitHubException unavailable) {
			// The status alone: nothing GitHub answered is repeated here.
			log.warn("GitHub named no archive address for Job {}: HTTP {}", job.jobId(), unavailable.status());
			throw new ApiException(ErrorCode.GUARD_FAILED, RepoReason.DOWNLOAD_UNAVAILABLE);
		}
		// Audited before the address leaves, and without it: who asked, and for which Job's repositories.
		this.transactions.executeWithoutResult(status -> this.auditLog.record(AuditEntry
			.of(AuditActor.user(customerId), "repo.code_download_requested", AuditObject.of("repo.job_setup", setup.id()))
			.forJob(job.jobId())));
		return address;
	}

	/** Counts one request of the Job in the window that holds now. */
	private void count(UUID jobId) {
		long now = this.clock.millis();
		long length = WINDOW.toMillis();
		if (this.asked.size() > MAX_TRACKED) {
			this.asked.values().removeIf(window -> now - window.start() >= length);
		}
		Window window = this.asked.merge(jobId, new Window(now, 1),
				(old, fresh) -> now - old.start() < length ? new Window(old.start(), old.count() + 1) : fresh);
		if (window.count() > PER_JOB) {
			throw new RateLimitedException(Duration.ofMillis(window.start() + length - now), RepoReason.DOWNLOAD_LIMIT);
		}
	}

}
