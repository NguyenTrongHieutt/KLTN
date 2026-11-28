package vn.vibefix.job.internal;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import vn.vibefix.timers.DeadlineHandler;
import vn.vibefix.timers.DeadlineKind;
import vn.vibefix.timers.DeadlineOutcome;
import vn.vibefix.timers.DueDeadline;

/**
 * {@value #KEY} (FR-36, AD-7, AD-47 exception 3, R57): the end of the period in which the members of a Self-mentored
 * Job agree to the Customer's Change Request. A request every member who still counts agreed to takes effect, and comes
 * again while the Job is busy (AD-28); any other lapses at the date. A member's leave, or a last agreement that could
 * not take effect just then, schedules one due at once, which applies the complete agreement as soon as it can.
 * Pausable: a frozen Job pauses it. The date's own Deadline has the request as its generation; the others name the
 * member after it. A request that moved on leaves each {@code OBSOLETE}. Collaborators are looked up on use.
 */
@Component
class ChangeRequestAnswer implements DeadlineHandler {

	static final String KEY = "job.change_request_answer";

	static final DeadlineKind KIND = new DeadlineKind(KEY, true, true);

	private final ObjectProvider<ChangeRequests> requests;

	private final ObjectProvider<Jobs> jobs;

	ChangeRequestAnswer(ObjectProvider<ChangeRequests> requests, ObjectProvider<Jobs> jobs) {
		this.requests = requests;
		this.jobs = jobs;
	}

	@Override
	public DeadlineKind kind() {
		return KIND;
	}

	@Override
	public DeadlineOutcome handle(DueDeadline deadline) {
		if (deadline.jobId() != null && this.jobs.getObject().lock(deadline.jobId()).map(job -> job.frozenAt() != null)
			.orElse(false)) {
			return DeadlineOutcome.REPAUSE;
		}
		return this.requests.getObject()
			.atDate(deadline.subjectId(), deadline.subjectId().toString().equals(deadline.generation()));
	}

}
