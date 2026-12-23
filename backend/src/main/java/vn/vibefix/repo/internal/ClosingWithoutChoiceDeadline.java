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
 * is only ever applied by {@code repo}. {@link CodeReceipts#closing} schedules it at J8 for now, with the Job as its
 * subject, and it ends the Job {@link JobCompletion.Finish#NO_CODE}; the repositories are then revoked and deleted
 * on schedule ({@link Revocations}).
 * <p>
 * A Job that holds accepted code when it fires has a choice to make after all -- a merge that was recorded after J8,
 * or a row of Story 26.7, which scheduled this Deadline for a Job with no linked repository and which Story 26.8's
 * migration made due. Its closing choice is opened here as J8 opens one, with the whole period from now, and that
 * choice's own Deadline ends the Job.
 * <p>
 * "No accepted code" is concluded from the records of merges, and a record can be lost. This handler never reads
 * GitHub: it runs on the Deadline poller, inside its transaction. A Job that still has a pull request nobody read
 * back -- a Deadline scheduled before Story 26.8, or one scheduled by hand -- is handed to
 * {@link ClosingReadBackOperation} instead of being ended, which schedules this Deadline again once every pull
 * request was read ({@link CodeReceipts#closing}).
 * <p>
 * That read can fail for good: GitHub away for longer than the operation's attempts last. So each request of it
 * schedules this Deadline once more, {@link #READ_AGAIN_AFTER} later ({@link #READ_AGAIN}). A Job that is still
 * Closing with an unread pull request then gets a new read, under that Deadline's own id, and so on once a day; a
 * Job that ended, or whose choice opened, makes it obsolete. A Job never waits in Closing on an Administrator's
 * retry alone (third review of Story 26.8).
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

	/** The generation of the Deadline that looks at the Job again after a read of GitHub was asked for. */
	static final String READ_AGAIN = "read-again";

	/**
	 * How long after a read of GitHub was asked for the Job is looked at again. The read's own attempts last about an
	 * hour; one more read a day costs GitHub little and, when it fails again, alerts the Administrators once a day.
	 */
	static final java.time.Duration READ_AGAIN_AFTER = java.time.Duration.ofDays(1);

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
		CodeReceipts receipts = this.receipts.getObject();
		// Read before the records of merges are: a download reads GitHub back with no Job row lock, and a merge it
		// records between the two reads is then seen by one of them, never by neither (third review, finding 3).
		boolean unread = receipts.unread(jobId);
		if (authorizations.closing(jobId)) {
			// There is accepted code: the Customer gets the closing choice and its whole period, as at J8.
			this.merges.getObject().prepare(jobId);
			return DeadlineOutcome.FIRED;
		}
		if (unread) {
			// A pull request of the Job's was never read back, so the records may be short of a merge: the read of
			// GitHub is requested, and it schedules this Deadline again when it is done.
			receipts.closing(jobId, deadline.id());
			return DeadlineOutcome.FIRED;
		}
		if (job.busy().isPresent()) {
			return DeadlineOutcome.REARM;
		}
		return this.completion.getObject().finish(jobId, JobCompletion.Finish.NO_CODE, null) ? DeadlineOutcome.FIRED
				: DeadlineOutcome.REARM;
	}

}
