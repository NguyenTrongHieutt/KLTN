package vn.vibefix.job.internal;

import java.util.Set;
import java.util.UUID;

import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import vn.vibefix.job.JobTransitioned;
import vn.vibefix.shared.ProcessedEvents;

/**
 * An open Change Request lapses (FR-36): on M5 or M8 of a Milestone it touches, or on J8 or J10. In a Self-mentored Job
 * one the members are answering lapses on M1 of a Milestone it touches too (Story 25.7): they were asked about a
 * Milestone that held no money. On a J6 that recorded no repositories, one that names code lapses (R88, Story 26.7): the
 * Job can never hand code over. Replay-safe.
 */
@Component
class ChangeRequestListeners {

	private static final Set<String> MILESTONE_ENDS = Set.of("M5", "M8");

	private static final Set<String> JOB_ENDS = Set.of("J8", "J10");

	private final ChangeRequests requests;

	private final ProcessedEvents processedEvents;

	ChangeRequestListeners(ChangeRequests requests, ProcessedEvents processedEvents) {
		this.requests = requests;
		this.processedEvents = processedEvents;
	}

	@ApplicationModuleListener
	void onJobTransitioned(JobTransitioned event) {
		// A funding matters only to a request the members of a Self-mentored Job are answering: asked first, with no
		// lock, so the funding of any other Job costs one read.
		boolean funded = "M1".equals(event.transition()) && this.requests.awaitsMembers(event.jobId());
		boolean milestone = funded || MILESTONE_ENDS.contains(event.transition());
		// J6Start records the fact it decided as "repositories" (AD-50 fact 2).
		boolean noRepositories = "J6".equals(event.transition()) && "false".equals(event.facts().get("repositories"));
		if ((!milestone && !noRepositories && !JOB_ENDS.contains(event.transition()))
				|| !this.processedEvents.markProcessed("job.ChangeRequestListeners.onJobTransitioned", event.eventId())) {
			return;
		}
		if (noRepositories) {
			this.requests.startedWithoutRepositories(event.jobId());
			return;
		}
		String milestoneId = event.facts().get("milestoneId");
		if (milestone && milestoneId == null) {
			return;
		}
		if (funded) {
			this.requests.funded(event.jobId(), UUID.fromString(milestoneId));
			return;
		}
		this.requests.lapse(event.jobId(), milestone ? UUID.fromString(milestoneId) : null);
	}

}
