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
 * {@value #KEY} (FR-37, FR-38, R87, Story 26.7): the way out of {@code CLOSING} for a Job with a Working Repository
 * that has no closing choice. Its Product has no linked repository, so no Final Merge can open and
 * {@link FinalMergeDeadline}, which hangs off the choice's row, is never scheduled; yet J9 for such a Job is only
 * ever applied by {@code repo}. Without this Deadline a Job that started from the platform's own commit would stay
 * Closing for good whenever its Customer confirmed nothing, or had nothing to confirm. Story 26.8 gives that Job a
 * closing choice of its own (the download, and a repository linked at the end), which takes this over.
 * <p>
 * {@link CodeReceipts#closingWithoutChoice} schedules it at J8, with the Job as its subject:
 * <ul>
 * <li>{@value #WINDOW}, at the end of the closing choice's period: the Customer had as long as with a choice to say
 * they fetched the code, and the Job ends {@link JobCompletion.Finish#UNCONFIRMED} as it does there, keeping the
 * late receipt and the download reminders until the repositories are deleted ({@link Revocations}).</li>
 * <li>{@value #NOTHING}, at once, when no handover was merged: there is no code to receive, so nothing is waited
 * for. Code accepted since then leaves the ending to the other Deadline.</li>
 * </ul>
 * {@code OBSOLETE} once the Job is no longer Closing (the Customer's receipt applied J9) or a choice opened after
 * all, whose own Deadline ends the Job. Pausable: it takes the Job row lock first, so a frozen Job pauses it
 * (AD-4); another operation's busy marker answers {@code REARM} with nothing written (AD-28). Collaborators are
 * looked up on use.
 */
@Component
class ClosingWithoutChoiceDeadline implements DeadlineHandler {

	static final String KEY = "repo.closing_without_choice";

	static final DeadlineKind KIND = new DeadlineKind(KEY, true, true);

	/** The generation of the Deadline at the end of the closing choice's period. */
	static final String WINDOW = "window";

	/** The generation of the Deadline due at once, for a Job with no merged handover at J8. */
	static final String NOTHING = "nothing";

	private final ObjectProvider<FinalMergeAuthorizations> authorizations;

	private final ObjectProvider<JobFreezes> freezes;

	private final ObjectProvider<CodeReceipts> receipts;

	private final ObjectProvider<JobBusy> busy;

	private final ObjectProvider<JobCompletion> completion;

	ClosingWithoutChoiceDeadline(ObjectProvider<FinalMergeAuthorizations> authorizations, ObjectProvider<JobFreezes> freezes,
			ObjectProvider<CodeReceipts> receipts, ObjectProvider<JobBusy> busy, ObjectProvider<JobCompletion> completion) {
		this.authorizations = authorizations;
		this.freezes = freezes;
		this.receipts = receipts;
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
		DisputedJob disputed = this.freezes.getObject().lock(jobId).orElse(null);
		if (disputed != null && disputed.frozen()) {
			return DeadlineOutcome.REPAUSE;
		}
		BusyJob job = this.busy.getObject().job(jobId).orElse(null);
		// J9 is the only transition out of Closing: a Job that left it has no J9 left to apply.
		if (job == null || !"CLOSING".equals(job.state()) || this.authorizations.getObject().openOf(jobId).isPresent()) {
			return DeadlineOutcome.OBSOLETE;
		}
		if (NOTHING.equals(deadline.generation()) && this.receipts.getObject().acceptedWork(jobId)) {
			// Code was accepted after J8: the Customer has the whole period to fetch it.
			return DeadlineOutcome.OBSOLETE;
		}
		if (job.busy().isPresent()) {
			return DeadlineOutcome.REARM;
		}
		return this.completion.getObject().finish(jobId, JobCompletion.Finish.UNCONFIRMED, null) ? DeadlineOutcome.FIRED
				: DeadlineOutcome.REARM;
	}

}
