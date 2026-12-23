package vn.vibefix.repo.internal;

import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import vn.vibefix.job.JobBusy;
import vn.vibefix.operations.Lane;
import vn.vibefix.operations.OperationHandler;
import vn.vibefix.operations.OperationRun;
import vn.vibefix.operations.Outcome;

/**
 * {@value #TYPE} (FR-37, FR-21, Story 26.8, its second review): the read of GitHub that a Closing Job with no recorded
 * merge needs before it may end as holding no code. "No accepted code" is read from the records of merges, and a
 * record can be lost; so every pull request of the Job's handovers that was never read back is read here, off the
 * Deadline poller and with no Job row locked ({@link CodeReceipts#mergesReadBack}). Then the Job's ending is decided
 * again on what is recorded ({@link CodeReceipts#closingReadBack}): the closing choice when a merge was found, the
 * Deadline that ends the Job with no code otherwise.
 * <p>
 * It only reads, and what it records is recorded once, so trying it again is safe. While GitHub does not answer, or a
 * merge it shows cannot be recorded, the attempt is {@code Transient}: it is retried under the default policy, and
 * one that exhausts it lands in the Administrators' failed queue (FR-64), where it can be tried again. Until a read
 * succeeds the Job stays Closing: it never ends as holding no code on what GitHub was not asked. It does not wait on
 * that retry alone: a day after each request the Job is looked at again and a new read is asked for
 * ({@link ClosingWithoutChoiceDeadline#READ_AGAIN}). A Job that is no longer Closing is obsolete. It never takes the
 * busy marker.
 */
@Component
class ClosingReadBackOperation implements OperationHandler {

	static final String TYPE = "repo.closing_read_back";

	private final ObjectProvider<CodeReceipts> receipts;

	private final ObjectProvider<JobBusy> busy;

	ClosingReadBackOperation(ObjectProvider<CodeReceipts> receipts, ObjectProvider<JobBusy> busy) {
		this.receipts = receipts;
		this.busy = busy;
	}

	@Override
	public String type() {
		return TYPE;
	}

	@Override
	public Lane lane() {
		return Lane.GITHUB_SHORT;
	}

	@Override
	public Outcome run(OperationRun run) {
		UUID jobId = UUID.fromString(String.valueOf(run.payload().get("jobId")));
		if (this.busy.getObject().job(jobId).filter(job -> "CLOSING".equals(job.state())).isEmpty()) {
			return new Outcome.Obsolete("JOB_NOT_CLOSING");
		}
		CodeReceipts receipts = this.receipts.getObject();
		if (!receipts.mergesReadBack(jobId)) {
			return new Outcome.Transient("MERGES_NOT_READ_BACK");
		}
		receipts.closingReadBack(jobId);
		return Outcome.succeeded();
	}

}
