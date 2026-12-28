package vn.vibefix.repo.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.audit.AuditActor;
import vn.vibefix.audit.AuditEntry;
import vn.vibefix.audit.AuditLog;
import vn.vibefix.audit.AuditObject;
import vn.vibefix.job.JobBusy;
import vn.vibefix.job.JobBusy.BusyJob;
import vn.vibefix.job.JobCompletion;
import vn.vibefix.job.JobFreezes;
import vn.vibefix.notification.Todos;
import vn.vibefix.operations.ExternalOperations;
import vn.vibefix.operations.OperationRequest;
import vn.vibefix.operations.OperationTicket;
import vn.vibefix.repo.HandoverBranches;
import vn.vibefix.repo.internal.FinalMergeAuthorizations.Authorization;
import vn.vibefix.repo.internal.FinalMerges.FinalMerge;
import vn.vibefix.repo.internal.JobSetups.Setup;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.timers.DeadlineRequest;
import vn.vibefix.timers.Deadlines;

/**
 * The code receipt (FR-38, D10, UX-DR116, Story 23.10a): the Customer's own record that they have the finished code.
 * "Tôi đã tự tải / clone từ GitHub" writes one row per Job -- who confirmed and when -- in the transaction that
 * spends the closing choice, closes its to-do and applies J9 with {@code SELF_DOWNLOAD}: Closed, or Cancelled when
 * Closing was entered by a confirmed cancellation. A Job already Cancelled at J10 with accepted work keeps the path
 * until its repositories are deleted, and has no J9 left to apply.
 * <p>
 * The Final Merge is never recorded here: a branch read back is its own evidence
 * ({@code repo.final_merge.status = 'DONE'}), and once it is read back the receipt is refused. The two paths do not
 * close each other before that: a run that is dispatched, out, or failed with a named reason leaves the receipt
 * allowed, and the Final Merge's busy marker goes with it, so J9 passes and the run still out finds its marker gone
 * and ends {@code Obsolete}.
 * <p>
 * Story 23.10b: the closing choice's row is no longer required. A Job Cancelled at J10 before any choice row existed
 * never had a choice to make, and a Job the deadline ended as {@code UNCONFIRMED} has spent its row, yet both still
 * hold handover work in the Intermediary Repository, so both accept the receipt -- which also closes
 * {@value Revocations#DOWNLOAD_TODO}. What is left to fetch, {@link #unfetched}, is what opens that to-do and what
 * the download reminders re-check.
 */
@Component
class CodeReceipts {

	private static final Logger log = LoggerFactory.getLogger(CodeReceipts.class);

	/** How long before the closing-choice deadline its chip warns (EXPERIENCE.md, Deadline chip). */
	static final Duration SOON = Duration.ofHours(48);

	/** The Job states the closing choice and the self-download belong to: Closing, and after it. */
	private static final List<String> ENDING = List.of("CLOSING", "CLOSED", "CANCELLED");

	/** One receipt, as its row holds it. */
	record CodeReceipt(UUID jobId, UUID setupId, UUID confirmedBy, Instant confirmedAt) {
	}

	/**
	 * Which ways of receiving the code are open now (UX-DR116).
	 * @param deadlineAt the closing-choice deadline, from J8 on
	 * @param near the deadline is within 48 h, so its chip warns
	 * @param finalMerge "Hợp nhất vào dự án của bạn" may still be set going
	 * @param selfDownload "Tôi đã tự tải / clone từ GitHub" may still be confirmed
	 * @param download "Tải mã về máy" may be asked for (R97, Story 26.8): the Customer's alone, from Closing until
	 * the repositories are deleted, whether or not the receipt is given
	 * @param intermediaryUrl the Intermediary Repository's page, for a Customer whose "Xem mã trên GitHub" is on and
	 * whose invitation is accepted (R84), until it is deleted
	 * @param deletionAt when the repositories are deleted, once the Job has ended and the Deadline is running
	 * @param link "Liên kết kho GitHub để nhận mã" may be started (R95, Story 26.8 Tier 2): the Customer's alone, while
	 * the Job is Closing and the choice is open with no repository
	 * @param linkRefusal why no repository can be linked although the choice is open with none: {@code
	 * WORKFLOW_FILES_CHANGED} when the accepted code's history is known to hold a workflow file (R96); none otherwise
	 */
	record Choice(@Nullable Instant deadlineAt, boolean near, boolean finalMerge, boolean selfDownload, boolean download,
			@Nullable String intermediaryUrl, @Nullable Instant deletionAt, boolean link, @Nullable String linkRefusal) {
	}

	private final JdbcClient jdbc;

	private final FinalMergeAuthorizations authorizations;

	private final FinalMerges merges;

	private final JobSetups setups;

	private final JobHandoverBranches branches;

	private final JobBusy busy;

	private final JobCompletion completion;

	private final Deadlines deadlines;

	private final Todos todos;

	private final AuditLog auditLog;

	private final Clock clock;

	private final JobFreezes freezes;

	private final ExternalOperations operations;

	private final WorkflowHistories histories;

	CodeReceipts(JdbcClient jdbc, FinalMergeAuthorizations authorizations, FinalMerges merges, JobSetups setups,
			JobHandoverBranches branches, JobBusy busy, JobCompletion completion, Deadlines deadlines, Todos todos,
			AuditLog auditLog, Clock clock, JobFreezes freezes, ExternalOperations operations,
			WorkflowHistories histories) {
		this.histories = histories;
		this.freezes = freezes;
		this.operations = operations;
		this.jdbc = jdbc;
		this.authorizations = authorizations;
		this.merges = merges;
		this.setups = setups;
		this.branches = branches;
		this.busy = busy;
		this.completion = completion;
		this.deadlines = deadlines;
		this.todos = todos;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	/**
	 * "Bạn đã có bản mã cuối cùng?" confirmed (FR-38): the receipt is recorded, the choice spent, and J9 applied.
	 * <p>
	 * What is already settled, and then whether either path is open, are both answered before the Job's version
	 * (AD-23): this command's own success bumps that version, and a Customer whose choice is long gone is told that
	 * rather than asked to reload. A Job with no choice row at all is accepted too, on its accepted work alone
	 * (Story 23.10b): a cancellation at J10 before the row existed never gave the Customer a choice to spend.
	 * <p>
	 * The Job's row is locked first and the Job read again under it (AD-4, Story 26.8 Tier 2). It used to write the
	 * choice's row and lock the Job only inside J9, the reverse of the closing choice's Deadline and of the link at
	 * the closing choice, which take the Job first: two of them at once could each hold what the other needed.
	 * @throws ApiException {@code CONFLICT CODE_RECEIPT_RECORDED}; {@code CONFLICT FINAL_MERGE_DONE};
	 * {@code CONFLICT NO_CLOSING_CHOICE_OPEN}; {@code STALE}; {@code JOB_BUSY}
	 */
	@Transactional
	CodeReceipt confirm(BusyJob loaded, UUID customerId, long expectedVersion) {
		this.freezes.lock(loaded.jobId());
		BusyJob job = this.busy.job(loaded.jobId()).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		if (find(job.jobId()).isPresent()) {
			throw new ApiException(ErrorCode.CONFLICT, RepoReason.CODE_RECEIPT_RECORDED);
		}
		Authorization authorization = this.authorizations.latest(job.jobId()).orElse(null);
		FinalMerge merge = authorization == null ? null : this.merges.find(authorization.id()).orElse(null);
		if (merge != null && "DONE".equals(merge.status())) {
			throw new ApiException(ErrorCode.CONFLICT, RepoReason.FINAL_MERGE_DONE);
		}
		Setup setup = readable(job.jobId()).orElse(null);
		// There must be something left to download: a readable Intermediary Repository, and either an open choice or
		// accepted work in it. A Job with no choice row ever (a cancellation at J10) qualifies on the work alone.
		if (setup == null || !selfDownloadOpen(job, authorization)) {
			throw new ApiException(ErrorCode.CONFLICT, RepoReason.NO_CLOSING_CHOICE_OPEN);
		}
		if (job.version() != expectedVersion) {
			throw new ApiException(ErrorCode.STALE);
		}
		int recorded = this.jdbc.sql("""
				INSERT INTO repo.code_receipt (job_id, setup_id, confirmed_by, confirmed_at)
				VALUES (:job, :setup, :by, :now)
				ON CONFLICT DO NOTHING
				""")
			.param("job", job.jobId())
			.param("setup", setup.id())
			.param("by", customerId)
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
		if (recorded == 0) {
			// A confirmation that raced this one wrote the Job's receipt first, and that one is the record.
			throw new ApiException(ErrorCode.CONFLICT, RepoReason.CODE_RECEIPT_RECORDED);
		}
		if (authorization != null && authorization.open()) {
			this.authorizations.used(authorization.id());
		}
		// FR-21, D10: the code is received, so the duty to fetch it before the deletion is done. Every reminder
		// still scheduled re-checks this row and answers OBSOLETE.
		this.todos.closeAll(Revocations.DOWNLOAD_TODO, job.jobId());
		// A Final Merge run still out holds the marker: it goes with the receipt, so J9 passes and the run ends
		// Obsolete on its next step. A Job already ended (a cancellation at J10, or the deadline) has no J9.
		boolean applied = this.completion.finish(job.jobId(), JobCompletion.Finish.SELF_DOWNLOAD,
				job.busy().filter(marker -> marker.purpose() == JobBusy.Purpose.FINAL_MERGE)
					.map(JobBusy.Busy::operationKey)
					.orElse(null));
		if (!applied && "CLOSING".equals(job.state())) {
			// Another operation's marker refused J9 (AD-28), a refusal JobLifecycle.tryApply hides. Nothing may
			// commit: the choice would be spent on a Job that never closed. The Customer confirms again after it.
			throw new ApiException(ErrorCode.JOB_BUSY);
		}
		this.auditLog.record(AuditEntry
			.of(AuditActor.user(customerId), "repo.code_receipt_recorded", AuditObject.of("repo.code_receipt", job.jobId()))
			.forJob(job.jobId()));
		return find(job.jobId()).orElseThrow();
	}

	/**
	 * J8 (FR-37, FR-38, Story 26.8), under the Job row lock: what the Job's code decides about its ending.
	 * <ul>
	 * <li>It holds accepted code: the closing choice gets its deadline, and the Final Merge is checked when there is
	 * a Source Repository.</li>
	 * <li>It holds none, and some pull request of its handovers was never read back: the records may be short of a
	 * merge, so {@link ClosingReadBackOperation} is requested, which reads GitHub and comes back to
	 * {@link #closingReadBack}. Nothing ends the Job before that. Should that read never come back, the Job is
	 * looked at again a day later ({@link ClosingWithoutChoiceDeadline#READ_AGAIN}), and the read asked for anew.</li>
	 * <li>It holds none and there is nothing left to read: nothing to receive, no choice and no receipt.
	 * {@link ClosingWithoutChoiceDeadline} is scheduled for now, and applies J9 as soon as nothing else holds the
	 * Job.</li>
	 * </ul>
	 * The lock comes first (AD-4), as a pausable Deadline's handler takes it: a Dispute's decision applies J8 while the
	 * Job is still frozen and thaws it in its next step, and a Deadline scheduled with no lock could be written paused
	 * after that thaw had resumed every paused one.
	 * @param cause the record that caused it: J8's transition, or the Deadline that found the Job with no choice
	 */
	@Transactional
	void closing(UUID jobId, UUID cause) {
		close(jobId, cause);
	}

	/** After {@link ClosingReadBackOperation} read every pull request back: the same decision, with nothing left to read. */
	@Transactional
	void closingReadBack(UUID jobId) {
		close(jobId, null);
	}

	private void close(UUID jobId, @Nullable UUID cause) {
		this.freezes.lock(jobId);
		if (this.authorizations.closing(jobId)) {
			// The code the Customer may receive is checked as soon as the Job is Closing.
			this.merges.prepare(jobId);
			this.authorizations.openOf(jobId).filter(Authorization::linkable).ifPresent(choice -> {
				// R96 (Story 26.8 Tier 2): whether this code can be pushed into a repository linked now is read at once,
				// so the choice says so before the Customer sets a repository up. The request joins its own key.
				OperationTicket ticket = this.operations.request(new OperationRequest(WorkflowHistoryOperation.TYPE,
						choice.id(), Map.of("jobId", jobId.toString()), null, null, 0));
				this.operations.wake(ticket.id());
			});
			return;
		}
		BusyJob job = this.busy.job(jobId).orElse(null);
		if (job == null || !job.code() || !"CLOSING".equals(job.state()) || this.authorizations.openOf(jobId).isPresent()) {
			return;
		}
		if (cause != null && unread(jobId)) {
			OperationTicket ticket = this.operations.request(new OperationRequest(ClosingReadBackOperation.TYPE, cause,
					Map.of("jobId", jobId.toString()), null, null, 0));
			this.operations.wake(ticket.id());
			// A read that exhausts its attempts waits for an Administrator's retry; the Job does not wait with it.
			this.deadlines.schedule(new DeadlineRequest(ClosingWithoutChoiceDeadline.KEY, jobId,
					ClosingWithoutChoiceDeadline.READ_AGAIN, jobId,
					this.clock.instant().plus(ClosingWithoutChoiceDeadline.READ_AGAIN_AFTER)));
			return;
		}
		this.deadlines.schedule(new DeadlineRequest(ClosingWithoutChoiceDeadline.KEY, jobId,
				ClosingWithoutChoiceDeadline.NOTHING, jobId, this.clock.instant()));
	}

	/** The Job's receipt, which Stories 23.10b and 23.10c read as "the Customer said they have the code". */
	@Transactional(readOnly = true)
	Optional<CodeReceipt> find(UUID jobId) {
		return this.jdbc
			.sql("SELECT job_id, setup_id, confirmed_by, confirmed_at FROM repo.code_receipt WHERE job_id = :job")
			.param("job", jobId)
			.query((rs, n) -> new CodeReceipt(rs.getObject("job_id", UUID.class), rs.getObject("setup_id", UUID.class),
					rs.getObject("confirmed_by", UUID.class), rs.getTimestamp("confirmed_at").toInstant()))
			.optional();
	}

	/**
	 * The closing choice as JOB-1 reads it: the deadline, and which of the two paths is still open. A Job that never
	 * had a choice row answers with the self-download alone and no deadline (Story 23.10b).
	 * <p>
	 * A Final Merge that was refused with its named reason leaves the row open so the deadline keeps running (Story
	 * 23.10c), but the merge itself is over: the refusal is final for this Job, so the card is not offered again. A
	 * row with no Source Repository never offers it (Story 26.8); it offers the link instead, to the Customer of a
	 * Closing Job, unless the accepted code's history is known to hold a workflow file, which no repository can
	 * receive (Tier 2). A history not read yet offers the link, and the link itself reads it.
	 */
	@Transactional(readOnly = true)
	Choice choice(BusyJob job, @Nullable Authorization authorization, boolean customer) {
		FinalMerge merge = authorization == null ? null : this.merges.find(authorization.id()).orElse(null);
		boolean spent = find(job.jobId()).isPresent() || (merge != null && "DONE".equals(merge.status()));
		boolean refused = merge != null && merge.refusal() != null;
		// The deadline runs while the Job is Closing: an ended Job has no date left to choose before.
		Instant deadline = authorization != null && "CLOSING".equals(job.state()) ? authorization.deadlineAt() : null;
		boolean readable = readable(job.jobId()).isPresent();
		String intermediary = customer && reads(job.jobId()) ? this.branches.intermediaryUrl(job.jobId()).orElse(null) : null;
		boolean linkable = customer && !spent && authorization != null && authorization.linkable()
				&& "CLOSING".equals(job.state());
		boolean workflows = linkable && this.histories.known(job.jobId()).filter(paths -> !paths.isEmpty()).isPresent();
		return new Choice(deadline, deadline != null && !deadline.isAfter(this.clock.instant().plus(SOON)),
				!spent && !refused && authorization != null && authorization.open() && authorization.linked()
						&& "CLOSING".equals(job.state()),
				!spent && selfDownloadOpen(job, authorization) && readable, customer && downloadable(job) && readable,
				intermediary,
				// The deletion date belongs to the Customer's own card: the Mentor reads the outcome and no date (R15).
				customer ? this.deadlines.dueAt(RepositoryDeletion.KEY, job.jobId()).orElse(null) : null,
				linkable && !workflows, workflows ? RepoReason.WORKFLOW_FILES_CHANGED.name() : null);
	}

	/**
	 * Whether the Job's handover work is still only in the Intermediary Repository, waiting for the Customer to
	 * fetch it (FR-21, FR-38, D10, Story 23.10b): a handover was merged there, that repository is still readable,
	 * the Customer has not said they have the code, and no Final Merge branch was read back. Once the repositories
	 * are deleted there is nothing left to fetch at all. It opens {@value Revocations#DOWNLOAD_TODO} and the two
	 * download reminders when the Job ends, and each reminder re-checks it at fire time. An Assessment Job has no
	 * handover work, so it never has any.
	 * <p>
	 * Story 23.10c retired the closure fallback: there is no file of vibefix's own left that could have carried the
	 * code instead, so the Intermediary Repository is the only place to fetch it from.
	 */
	@Transactional(readOnly = true)
	boolean unfetched(UUID jobId) {
		return acceptedWork(jobId) && readable(jobId).isPresent() && find(jobId).isEmpty() && this.jdbc.sql("""
				SELECT NOT EXISTS (SELECT 1 FROM repo.final_merge WHERE job_id = :job AND status = 'DONE')
				""").param("job", jobId).query(Boolean.class).single();
	}

	/**
	 * Whether the closure step has anything to answer with for a Job that never had a closing-choice row (Story
	 * 23.10b): the Job has ended, and either its handover work is still there to fetch or the Customer's own receipt
	 * is on the record. That second half is what keeps the step readable once the receipt is given, since
	 * {@link #unfetched} turns false then and the Customer must still see what they confirmed.
	 */
	@Transactional(readOnly = true)
	boolean step(BusyJob job) {
		return ENDING.contains(job.state()) && (unfetched(job.jobId()) || find(job.jobId()).isPresent());
	}

	/** The Source Repository the Job's Setup copied, which the closure view names when there is no choice row. */
	@Transactional(readOnly = true)
	Optional<String> source(UUID jobId) {
		return this.setups.latest(jobId).map(Setup::sourceFullName);
	}

	/**
	 * Whether the Customer may still say they have the code: while the choice is open in Closing, and afterwards for
	 * as long as there is accepted work to download -- a Final Merge that failed with its reason, a Job Closed at the
	 * closing choice's deadline, or one Cancelled at J10 (R5, D10).
	 */
	private boolean selfDownloadOpen(BusyJob job, @Nullable Authorization authorization) {
		if (!ENDING.contains(job.state())) {
			return false;
		}
		boolean open = authorization != null && authorization.open() && "CLOSING".equals(job.state());
		return open || acceptedWork(job.jobId());
	}

	/** Whether a handover was merged into the Intermediary default branch: the code there is the Customer's to take. */
	boolean acceptedWork(UUID jobId) {
		return this.authorizations.acceptedWork(jobId);
	}

	/**
	 * Whether "Tải mã về máy" has an archive to name (R97, R98, Story 26.8): the Job is Closing or has ended, and it
	 * holds accepted code. The receipt does not close it: the code stays downloadable until the repositories are
	 * deleted, which {@link #downloadFrom} checks.
	 */
	boolean downloadable(BusyJob job) {
		return ending(job) && acceptedWork(job.jobId());
	}

	/** Whether the Job is Closing or has ended, which is when its code is received. */
	static boolean ending(BusyJob job) {
		return ENDING.contains(job.state());
	}

	/** A handover's pull request with no recorded merge that GitHub was not asked about yet. */
	private record UnreadPull(int number, String commit) {
	}

	/**
	 * The pull requests {@code repo} opened for the Job's handovers that hold no recorded merge and were never read
	 * back as unmerged. None for a Job whose repositories are gone: nothing is left there to read or to receive.
	 */
	private List<UnreadPull> unreadPulls(UUID jobId) {
		if (readable(jobId).isEmpty()) {
			return List.of();
		}
		return this.jdbc.sql("""
				SELECT c.pull_number, c.handover_commit FROM repo.handover_copy c
				WHERE c.job_id = :job AND c.status = 'DONE' AND c.pull_number IS NOT NULL AND c.unmerged_read_at IS NULL
				    AND NOT EXISTS (SELECT 1 FROM repo.handover_merge m
				                    WHERE m.job_id = c.job_id AND m.pull_number = c.pull_number)
				ORDER BY c.pull_number
				""").param("job", jobId)
			.query((rs, n) -> new UnreadPull(rs.getInt("pull_number"), rs.getString("handover_commit")))
			.list();
	}

	/** Whether the records of the Job's merges may be short of one: a pull request of its own was never read back. */
	boolean unread(UUID jobId) {
		return !unreadPulls(jobId).isEmpty();
	}

	/**
	 * Reads back from GitHub every pull request of the Job's handovers that has no recorded merge (Story 26.8, its
	 * reviews). The record of a merge ({@code repo.handover_merge}) is what says that the Job holds accepted code, and
	 * which commit that code is; but it is written beside the merge, never with it, and a record that was lost would
	 * end the Job as holding no code, or hand the Customer an archive from before that merge. So, before either is
	 * concluded, each pull request {@code repo} opened for the Job that holds no merge is asked for, once:
	 * <ul>
	 * <li>one GitHub shows merged is recorded, in a transaction of its own ({@link JobHandoverBranches#merged}), and
	 * counts as read only once its record is there: "merged" with no record is not a read;</li>
	 * <li>one it shows unmerged belongs to a handover that was returned, revised or never accepted. The time of that
	 * answer is kept ({@code repo.handover_copy.unmerged_read_at}), so it is not asked for again. This is only ever
	 * read for a Job that is Closing or has ended, when no handover is merged any more.</li>
	 * </ul>
	 * Not transactional, and never called by a Deadline's handler or under a Job row lock: it reads GitHub.
	 * @return whether every such pull request was read; {@code false} when GitHub did not answer for one or a merge
	 * could not be recorded, so nothing may be concluded from the records yet
	 */
	boolean mergesReadBack(UUID jobId) {
		for (UnreadPull pull : unreadPulls(jobId)) {
			boolean merged;
			try {
				merged = this.branches.merged(jobId, pull.number(), pull.commit());
			}
			catch (HandoverBranches.Unavailable unavailable) {
				log.warn("Pull request {} of Job {} could not be read back: {}", pull.number(), jobId,
						unavailable.getMessage());
				return false;
			}
			if (!merged) {
				this.jdbc.sql("""
						UPDATE repo.handover_copy SET unmerged_read_at = :now
						WHERE job_id = :job AND pull_number = :pull AND unmerged_read_at IS NULL
						""").param("now", Timestamp.from(this.clock.instant())).param("job", jobId).param("pull", pull.number())
					.update();
				continue;
			}
			// The port answers "merged" whether or not its record could be written, so the record is looked for.
			boolean recorded = this.jdbc
				.sql("SELECT EXISTS (SELECT 1 FROM repo.handover_merge WHERE job_id = :job AND pull_number = :pull)")
				.param("job", jobId)
				.param("pull", pull.number())
				.query(Boolean.class)
				.single();
			if (!recorded) {
				log.error("Pull request {} of Job {} is merged on GitHub and its merge could not be recorded", pull.number(),
						jobId);
				return false;
			}
			log.warn("Pull request {} of Job {} was merged with no record of it; recorded now", pull.number(), jobId);
		}
		return true;
	}

	/** The Setup whose Intermediary Repository still holds the Job's code, for {@link CodeDownloads}. */
	Optional<Setup> downloadFrom(UUID jobId) {
		return readable(jobId);
	}

	/**
	 * Whether the Customer reads the Intermediary Repository on GitHub now (R84, Story 26.6): "Xem mã trên GitHub" is
	 * on and its invitation accepted, which is what an accepted grant of theirs says. Turning the switch off revokes it.
	 */
	private boolean reads(UUID jobId) {
		return this.jdbc
			.sql("SELECT EXISTS (SELECT 1 FROM repo.job_grant WHERE job_id = :job AND role = 'CUSTOMER' AND status = 'ACCEPTED')")
			.param("job", jobId)
			.query(Boolean.class)
			.single();
	}

	/** The Setup whose Intermediary Repository still exists, which is what the Customer downloads from. */
	private Optional<Setup> readable(UUID jobId) {
		return this.setups.latest(jobId)
			.filter(setup -> "DONE".equals(setup.status()) && setup.intermediary() != null)
			.filter(setup -> this.jdbc.sql("SELECT deleted_at IS NULL FROM repo.job_setup WHERE id = :id")
				.param("id", setup.id())
				.query(Boolean.class)
				.optional()
				.orElse(false));
	}

	/** Who confirmed, for the erasure: the row says nothing else, so it goes with the Customer's other rows. */
	static void erase(JdbcClient jdbc, UUID accountId) {
		jdbc.sql("DELETE FROM repo.code_receipt WHERE confirmed_by = :id").param("id", accountId).update();
	}

}
