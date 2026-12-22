package vn.vibefix.repo.internal;

import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import vn.vibefix.job.ClosureProposalChanged;
import vn.vibefix.job.JobBusy;
import vn.vibefix.job.JobFreezes;
import vn.vibefix.job.JobTransitioned;
import vn.vibefix.shared.ProcessedEvents;

/**
 * What moves a Job's closing choice (FR-37, FR-38, FR-67, D10): the first closure proposal opens its row and a
 * declined one ends it while the Job is still Active; J8 sets the FR-37 deadline, schedules its reminder and starts
 * the Final Merge check, and J10 ends the row {@code CANCELLED}. The row opens only for a Job that holds accepted
 * code, with or without a linked repository; a Job with a Working Repository and none has nothing to receive, and J8
 * schedules {@link ClosingWithoutChoiceDeadline} for it instead (Story 26.8).
 * <p>
 * Since Story 23.10a {@code CANCELLED} ends the Final Merge alone. A Job Cancelled at J10 with accepted work keeps
 * the self-download path -- "Tôi đã tự tải / clone từ GitHub" and its code receipt -- until its repositories are
 * deleted ({@link CodeReceipts}), with no Final Merge card and no second deadline.
 * <p>
 * Story 23.9a retired the Merge App (R1), so no {@code installation} or {@code installation_repositories} webhook
 * and no daily reconciliation is listened for any more: there is no app to install at the end, and Story 23.9b took
 * the App and those deliveries away altogether.
 */
@Component
class FinalMergeListeners {

	private final FinalMergeAuthorizations authorizations;

	private final FinalMerges merges;

	private final CodeReceipts receipts;

	private final JobBusy busy;

	private final JobFreezes freezes;

	private final ProcessedEvents processedEvents;

	FinalMergeListeners(FinalMergeAuthorizations authorizations, FinalMerges merges, CodeReceipts receipts, JobBusy busy,
			JobFreezes freezes, ProcessedEvents processedEvents) {
		this.authorizations = authorizations;
		this.merges = merges;
		this.receipts = receipts;
		this.busy = busy;
		this.freezes = freezes;
		this.processedEvents = processedEvents;
	}

	@ApplicationModuleListener
	void onClosureProposalChanged(ClosureProposalChanged event) {
		if (!this.processedEvents.markProcessed("repo.FinalMergeListeners.onClosureProposalChanged", event.eventId())) {
			return;
		}
		if (event.status() == ClosureProposalChanged.Status.OPEN) {
			this.authorizations.open(event.jobId());
		}
		else if (this.busy.job(event.jobId()).filter(job -> "ACTIVE".equals(job.state())).isPresent()) {
			this.authorizations.endOf(event.jobId(), "PROPOSAL_ENDED");
		}
	}

	@ApplicationModuleListener
	void onJobTransitioned(JobTransitioned event) {
		boolean relevant = "J8".equals(event.transition()) || "J10".equals(event.transition());
		if (!relevant || !this.processedEvents.markProcessed("repo.FinalMergeListeners.onJobTransitioned", event.eventId())) {
			return;
		}
		if ("J8".equals(event.transition())) {
			// AD-4: the Job row lock first, as a pausable Deadline's handler takes it. A Dispute's decision applies J8
			// while the Job is still frozen and thaws it in its next step, and a Deadline scheduled here with no lock
			// could read "frozen" and be written paused after that thaw had resumed every paused one: nothing would
			// ever resume it, and it is what ends the Job. Under the lock it is written before the thaw, which resumes
			// it, or after it, pending.
			this.freezes.lock(event.jobId());
			if (this.authorizations.closing(event.jobId())) {
				// The code the Customer may receive is checked as soon as the Job is Closing.
				this.merges.prepare(event.jobId());
			}
			else {
				// Story 26.8: no accepted code, so no choice and no row. The Job ends by a Deadline of its own.
				this.receipts.closingWithoutCode(event.jobId());
			}
		}
		else {
			this.authorizations.endOf(event.jobId(), "CANCELLED");
		}
	}

}
