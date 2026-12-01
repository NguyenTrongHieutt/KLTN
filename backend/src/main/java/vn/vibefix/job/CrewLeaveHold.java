package vn.vibefix.job;

import java.util.UUID;

/**
 * Something outside {@code job} that keeps the members of a Self-mentored Job from leaving for a while (FR-82, AD-41,
 * R72). {@code job} asks every hold about the current handover of each Milestone that is Submitted now, under the Job
 * row lock, first in the leave's transaction; a module above answers from its own data, as {@code delivery} does for
 * an acceptance whose merge is not resolved. Which Milestones are Submitted is {@code job}'s to know: a hold ends
 * with the Milestone's next transition, whichever it is.
 */
public interface CrewLeaveHold {

	/** Whether no member may leave while {@code handoverId} is the current handover of a Submitted Milestone. */
	boolean holds(UUID handoverId);

}
