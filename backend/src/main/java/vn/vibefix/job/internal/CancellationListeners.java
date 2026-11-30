package vn.vibefix.job.internal;

import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import vn.vibefix.job.CrewMemberRemoved;
import vn.vibefix.shared.ProcessedEvents;

/**
 * A member who leaves a Self-mentored Job, or is locked, no longer counts for its open cancellation proposal or Change
 * Request (AD-47 exceptions 3 and 6, R56, Story 25.7): their answer to-do closes, and when those who still count have
 * all agreed the proposal takes effect then, not only at its date. Replay-safe through {@link ProcessedEvents}: the two
 * run in the listener's one transaction, and each does nothing the second time, its to-do closed and its proposal
 * decided.
 */
@Component
class CancellationListeners {

	private final Cancellations cancellations;

	private final ChangeRequests changeRequests;

	private final ProcessedEvents processedEvents;

	CancellationListeners(Cancellations cancellations, ChangeRequests changeRequests, ProcessedEvents processedEvents) {
		this.cancellations = cancellations;
		this.changeRequests = changeRequests;
		this.processedEvents = processedEvents;
	}

	@ApplicationModuleListener
	void onCrewMemberRemoved(CrewMemberRemoved event) {
		if (!this.processedEvents.markProcessed("job.CancellationListeners.onCrewMemberRemoved", event.eventId())) {
			return;
		}
		this.cancellations.memberGone(event.jobId(), event.studentId());
		this.changeRequests.memberGone(event.jobId(), event.studentId());
	}

}
