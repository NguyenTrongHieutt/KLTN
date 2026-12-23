package vn.vibefix.repo.internal;

import java.util.Objects;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.job.JobBusy;
import vn.vibefix.job.JobBusy.BusyJob;
import vn.vibefix.job.JobCompletion;
import vn.vibefix.job.JobFreezes;
import vn.vibefix.job.JobFreezes.DisputedJob;
import vn.vibefix.timers.DeadlineHandler;
import vn.vibefix.timers.DeadlineKind;
import vn.vibefix.timers.DeadlineOutcome;
import vn.vibefix.timers.DueDeadline;

/**
 * {@value #KEY} (FR-37, FR-21, Stories 26.7 and 26.8): the way out of {@code CLOSING} for a Job with a Working
 * Repository that has no closing choice, because no handover that names code was merged into its Intermediary
 * Repository. There is nothing to receive, so no choice is offered and no receipt is expected; yet J9 for such a Job
 * is only ever applied by {@code repo}. {@link CodeReceipts#closingWithoutCode} schedules it at J8 for now, with the
 * Job as its subject, and it ends the Job {@link JobCompletion.Finish#NO_CODE}; the repositories are then revoked
 * and deleted on schedule ({@link Revocations}).
 * <p>
 * A Job that holds accepted code when it fires has a choice to make after all -- a merge that was recorded after J8,
 * or a row of Story 26.7, which scheduled this Deadline for a Job with no linked repository and which Story 26.8's
 * migration made due. Its closing choice is opened here as J8 opens one, with the whole period from now, and that
 * choice's own Deadline ends the Job.
 * <p>
 * "No accepted code" is concluded from the records of merges, and a record can be lost. So before the Job row is
 * locked, every pull request of the Job's handovers that has no recorded merge is read back from GitHub
 * ({@link CodeReceipts#mergesReadBack}), which records the merged ones; while GitHub does not answer the Deadline
 * answers {@code REARM}, and the Job never ends as holding no code on what GitHub was not asked.
 * <p>
 * {@code OBSOLETE} once the Job is no longer Closing or a choice is open. Pausable: it takes the Job row lock first,
 * so a frozen Job pauses it (AD-4); another operation's busy marker answers {@code REARM} with nothing written
 * (AD-28). Collaborators are looked up on use.
 */
@Component
class ClosingWithoutChoiceDeadline implements DeadlineHandler {

	static final String KEY = "repo.closing_without_choice";

	static final DeadlineKind KIND = new DeadlineKind(KEY, true, true);

	/** The generation of the Deadline due at once, for a Job with no merged handover at J8. */
	static final String NOTHING = "nothing";

	private final ObjectProvider<FinalMergeAuthorizations> authorizations;

	private final ObjectProvider<FinalMerges> merges;

	private final ObjectProvider<CodeReceipts> receipts;

	private final ObjectProvider<JobFreezes> freezes;

	private final ObjectProvider<JobBusy> busy;

	private final ObjectProvider<JobCompletion> completion;

	ClosingWithoutChoiceDeadline(ObjectProvider<FinalMergeAuthorizations> authorizations, ObjectProvider<FinalMerges> merges,
			ObjectProvider<CodeReceipts> receipts, ObjectProvider<JobFreezes> freezes, ObjectProvider<JobBusy> busy,
			ObjectProvider<JobCompletion> completion) {
		this.authorizations = authorizations;
		this.merges = merges;
		this.receipts = receipts;
		this.freezes = freezes;
		this.busy = busy;
		this.completion = completion;
	}

	@Override
	public DeadlineKind kind() {
		return KIND;
	}

	@Override
	@Transactional
	public DeadlineOutcome handle(DueDeadline deadline) {
		UUID jobId = Objects.requireNonNull(deadline.jobId());
		// Before the lock, so that no Job row is held while GitHub is read: a merge GitHub shows and nothing recorded
		// is recorded now. A Job that already left Closing is not read for.
		boolean read = this.busy.getObject().job(jobId).filter(found -> "CLOSING".equals(found.state())).isEmpty()
				|| this.receipts.getObject().mergesReadBack(jobId);
		DisputedJob disputed = this.freezes.getObject().lock(jobId).orElse(null);
		if (disputed != null && disputed.frozen()) {
			return DeadlineOutcome.REPAUSE;
		}
		FinalMergeAuthorizations authorizations = this.authorizations.getObject();
		BusyJob job = this.busy.getObject().job(jobId).orElse(null);
		// J9 is the only transition out of Closing: a Job that left it has no J9 left to apply.
		if (job == null || !"CLOSING".equals(job.state()) || authorizations.openOf(jobId).isPresent()) {
			return DeadlineOutcome.OBSOLETE;
		}
		if (authorizations.closing(jobId)) {
			// There is accepted code: the Customer gets the closing choice and its whole period, as at J8.
			this.merges.getObject().prepare(jobId);
			return DeadlineOutcome.FIRED;
		}
		if (!read || job.busy().isPresent()) {
			// GitHub did not say whether a pull request with no record is merged, or another operation holds the Job.
			return DeadlineOutcome.REARM;
		}
		return this.completion.getObject().finish(jobId, JobCompletion.Finish.NO_CODE, null) ? DeadlineOutcome.FIRED
				: DeadlineOutcome.REARM;
	}

}
