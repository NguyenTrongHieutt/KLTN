package vn.vibefix.job;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

/**
 * What {@code delivery} needs from {@code job} to hand a Milestone over (FR-32, AD-4, AD-23): the Job as
 * the handover form loads it, and M2 applied on that version with the handover as its evidence.
 */
public interface MilestoneHandovers {

	/**
	 * A started Job: Active, Closing or Closed.
	 * @param state the Job's state name
	 * @param assessment an Assessment Job, whose handover is its Assessment Report (FR-10)
	 * @param previewRequired a Job Type changes the running Product, so the handover needs a preview (FR-32)
	 * @param selfMentored a Self-mentored Job, read from the mode column: an active Crew member hands over, and the
	 * Customer may return a handover (FR-32, FR-86, AD-47)
	 */
	record HandoverJob(UUID jobId, UUID productId, UUID customerId, @Nullable UUID mentorId, String title, String state,
			long version, boolean assessment, boolean previewRequired, boolean selfMentored) {
	}

	/**
	 * What M2 recorded.
	 * @param version the Job's version after it
	 * @param checkBy when the Customer should have checked by: the handover plus the Auto-acceptance days
	 * @param firstReminderAt the handover plus the first reminder's days (FR-35)
	 * @param secondReminderAt the handover plus the second reminder's days
	 * @param daysLate how many days after the Milestone's due date in force the handover came, 0 when on time or when
	 * the Milestone has no due date (FR-87, AD-48)
	 */
	record Submitted(UUID transitionId, int number, long version, Instant checkBy, Instant firstReminderAt,
			Instant secondReminderAt, int daysLate) {
	}

	Optional<HandoverJob> job(UUID jobId);

	/**
	 * M2 by the Mentor on the Job version the form loaded, with {@code handoverId} as its evidence. In a Self-mentored
	 * Job {@code mentorId} is the active Crew member who hands over (AD-47 exception 1).
	 * @throws vn.vibefix.shared.ApiException {@code STALE STATE_CHANGED} for another version or a
	 * Milestone not Funded or Revision Requested; {@code FORBIDDEN MENTOR_ONLY}, or {@code MEMBER_ONLY} in a
	 * Self-mentored Job; {@code CONFLICT JOB_FROZEN}; {@code GUARD_FAILED HANDOVER_COMMIT_MISSING} for a Code Job
	 */
	Submitted submit(UUID jobId, UUID milestoneId, UUID mentorId, long expectedVersion, UUID handoverId);

	/**
	 * M2 with a Code Job's Handover Commit as its evidence (FR-32, AD-11): the SHA the copy run put on
	 * {@code handover/{handoverId}}; {@code null} for an Assessment Job.
	 * @param sentAt when the Mentor sent the handover, which for a Code Job is before its copy ran; the days late count
	 * from it, so the time the copy takes is never the team's lateness (FR-87), and in a Self-mentored Job it is the
	 * latest time a member may have become active to be a split party of this handover's release (AD-29, the money
	 * check's M-09). {@code null}, or a time after now, is now
	 */
	Submitted submit(UUID jobId, UUID milestoneId, UUID mentorId, long expectedVersion, UUID handoverId,
			@Nullable String handoverCommit, @Nullable Instant sentAt);

	/**
	 * M3 by the System (FR-33, AD-11): the acceptance merge answered 409 because the handover branch no
	 * longer holds the Handover Commit, so the handover is void, in the caller's transaction. A handover that
	 * is not the Milestone's current one, a Job that left Active, or a busy or frozen Job changes nothing, and
	 * the caller decides what follows: {@code delivery} rolls its resolution back, waits while the Job is frozen,
	 * and merges again (AD-28).
	 * @return whether M3 applied
	 */
	boolean voidHandover(UUID jobId, UUID milestoneId, UUID handoverId);

	/** What M4 or M5 recorded. */
	record Decided(UUID transitionId, int number, long version) {
	}

	/** A Milestone's Revision Rounds and how many are used (FR-34). */
	record Rounds(int total, int used) {

		public int left() {
			return Math.max(0, this.total - this.used);
		}

	}

	Optional<Rounds> rounds(UUID milestoneId);

	/**
	 * A Milestone's returns of a handover (FR-86): the Job's copied {@code HANDOVER_RETURN_LIMIT} and how many the
	 * Milestone used.
	 */
	record Returns(int limit, int used) {

		public int left() {
			return Math.max(0, this.limit - this.used);
		}

	}

	/**
	 * The returns of a Milestone of a Self-mentored Job whose limit is above 0 (FR-86, R50).
	 * @return empty in a normal Job, where no handover is returned, and for a limit of 0, which offers none
	 */
	Optional<Returns> returns(UUID milestoneId);

	/**
	 * M3 by the Customer of a Self-mentored Job, who returns the Milestone's current handover (FR-86, AD-4, AD-28), on
	 * the loaded version: the Milestone goes back to where it was handed over from, no Revision Round is used, the
	 * return is counted, the rework due date is set (FR-87), and the active members are told with the reason.
	 * @param reason the Customer's reason as written, which the members read
	 * @throws vn.vibefix.shared.ApiException {@code NOT_FOUND} in a normal Job; {@code FORBIDDEN CUSTOMER_ONLY};
	 * {@code STALE} ({@code STATE_CHANGED} or {@code HANDOVER_CHANGED}); {@code GUARD_FAILED HANDOVER_RETURNS_USED};
	 * {@code CONFLICT JOB_FROZEN}; {@code JOB_BUSY} while an operation holds the busy marker, never stored as pending
	 */
	Decided returnHandover(UUID jobId, UUID milestoneId, UUID customerId, long expectedVersion, UUID handoverId,
			String reason);

	/**
	 * The due date in force the Milestone would have if its handover were sent back now (FR-87, AD-48): the later of
	 * its due date and today plus the Job's {@code REWORK_DAYS}. The revision dialog shows it.
	 * @return empty for a Milestone with no due date
	 */
	Optional<LocalDate> reworkDueOn(UUID milestoneId);

	/**
	 * M5 by the Customer on the loaded version, for the Milestone's current handover; {@code payment}
	 * writes the release in the same transaction (AD-5).
	 * @throws vn.vibefix.shared.ApiException {@code STALE} ({@code STATE_CHANGED} or {@code
	 * HANDOVER_CHANGED}); {@code FORBIDDEN CUSTOMER_ONLY}; {@code CONFLICT JOB_FROZEN}
	 */
	Decided accept(UUID jobId, UUID milestoneId, UUID customerId, long expectedVersion, UUID handoverId);

	/**
	 * Whether the Milestone is Submitted on this handover, so that a decision on it can still apply. A Dispute's
	 * settlement (M8) takes a Milestone out of Submitted, leaves its handover as it was, and may let the Job go on (a
	 * cancellation, M7, ends the Job as well). {@code delivery} asks under the Job row lock before it requests a Code
	 * Job's acceptance merge, and again before the merge itself, which is not taken back (FR-33, AD-5).
	 */
	boolean awaitsDecision(UUID milestoneId, UUID handoverId);

	/**
	 * M5 by Auto-acceptance (FR-35) for the Milestone's current handover, applied by the System.
	 * @return what M5 recorded, or empty when the Milestone moved on, the handover is not its current
	 * one, or the Job is frozen; nothing is written then
	 */
	Optional<Decided> autoAccept(UUID jobId, UUID milestoneId, UUID handoverId);

	/**
	 * M5 for a Code Job once {@code delivery} merged its Handover Commit (FR-33, AD-5), in the resolving
	 * transaction on the Job's current version: by the Customer who pressed "Nghiệm thu giai đoạn", or by
	 * Auto-acceptance when {@code customerId} is {@code null}.
	 * @return what M5 recorded, or empty when a check refused it; nothing is written then
	 */
	Optional<Decided> acceptMerged(UUID jobId, UUID milestoneId, @Nullable UUID customerId, UUID handoverId);

	/**
	 * M4 by the Customer on the loaded version, naming {@code criteria} criteria.
	 * @throws vn.vibefix.shared.ApiException as {@link #accept}, and {@code GUARD_FAILED
	 * REVISION_ROUNDS_USED}
	 */
	Decided requestRevision(UUID jobId, UUID milestoneId, UUID customerId, long expectedVersion, UUID handoverId,
			int criteria);

}
