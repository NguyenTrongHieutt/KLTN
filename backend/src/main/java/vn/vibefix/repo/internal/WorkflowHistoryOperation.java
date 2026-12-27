package vn.vibefix.repo.internal;

import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import vn.vibefix.github.GitHubException;
import vn.vibefix.job.JobBusy;
import vn.vibefix.operations.Lane;
import vn.vibefix.operations.OperationHandler;
import vn.vibefix.operations.OperationRun;
import vn.vibefix.operations.Outcome;

/**
 * {@value #TYPE} (FR-37, R95, R96, Story 26.8 Tier 2): the accepted code's workflow history, read as soon as a Job is
 * Closing with a closing choice that names no repository ({@link WorkflowHistories}). A history that holds a workflow
 * file can never be pushed into a repository linked at the end, whichever repository that is, so the closing choice
 * says so before the Customer sets one up ({@code linkRefusal} in the view) instead of at the link step's last
 * button.
 * <p>
 * It reads, records a merge whose record was lost, and records each answer once, so trying it again is safe. While GitHub does not answer the
 * attempt is {@code Transient}. One that fails for good changes nothing: the choice then offers the link with the
 * history unknown, and the link itself reads what is missing before anything is linked. A Job that is no longer
 * Closing is obsolete. It never takes the busy marker.
 */
@Component
class WorkflowHistoryOperation implements OperationHandler {

	static final String TYPE = "repo.workflow_history_read";

	private final ObjectProvider<WorkflowHistories> histories;

	private final ObjectProvider<JobBusy> busy;

	private final ObjectProvider<CodeReceipts> receipts;

	WorkflowHistoryOperation(ObjectProvider<WorkflowHistories> histories, ObjectProvider<JobBusy> busy,
			ObjectProvider<CodeReceipts> receipts) {
		this.receipts = receipts;
		this.histories = histories;
		this.busy = busy;
	}

	@Override
	public String type() {
		return TYPE;
	}

	@Override
	public Lane lane() {
		// A history with many merges takes more requests than the short lane's lease allows.
		return Lane.GITHUB_LONG;
	}

	@Override
	public Outcome run(OperationRun run) {
		UUID jobId = UUID.fromString(String.valueOf(run.payload().get("jobId")));
		if (this.busy.getObject().job(jobId).filter(job -> "CLOSING".equals(job.state())).isEmpty()) {
			return new Outcome.Obsolete("JOB_NOT_CLOSING");
		}
		try {
			// A merged pull request whose record was lost is read back first, so that its history is read as well. One
			// that cannot be read back keeps nothing from the handovers on record: they are read, and it is tried again.
			boolean readBack = this.receipts.getObject().mergesReadBack(jobId);
			this.histories.getObject().read(jobId);
			return readBack ? Outcome.succeeded() : new Outcome.Transient("MERGES_NOT_READ_BACK");
		}
		catch (GitHubException failed) {
			return new Outcome.Transient(failed.status() == 0 ? "GITHUB_UNAVAILABLE" : "GITHUB_HTTP_" + failed.status());
		}
	}

}
