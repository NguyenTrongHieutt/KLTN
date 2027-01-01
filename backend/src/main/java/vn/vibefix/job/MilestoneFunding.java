package vn.vibefix.job;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import vn.vibefix.shared.ApiException;

/**
 * What {@code payment} needs from {@code job} to fund a Milestone (FR-41, AD-4, AD-14): the Job and its
 * Milestones, why one cannot be funded now, and M1 with its cascade, applied without throwing.
 */
public interface MilestoneFunding {

	/** One Milestone as funding sees it. */
	record FundingMilestone(UUID milestoneId, int number, String title, long priceVnd, String state) {
	}

	/**
	 * A Job whose Agreement is confirmed.
	 * @param state the Job's state name
	 * @param frozen an open Dispute freezes it (FR-52)
	 */
	record FundingJob(UUID jobId, UUID productId, UUID customerId, @Nullable UUID mentorId, String title, String state,
			long version, boolean frozen, int agreementVersionNo, List<FundingMilestone> milestones) {
	}

	/** What M1 recorded: the transition and the Milestone's number. */
	record Funded(UUID transitionId, int number) {
	}

	/** The Customer's Job once its Agreement is confirmed; anyone else's, or before, is empty. */
	Optional<FundingJob> forCustomer(UUID customerId, UUID jobId);

	/** The Job once its Agreement is confirmed. */
	Optional<FundingJob> byId(UUID jobId);

	/**
	 * Locks the Job row for the caller's transaction (AD-4: the Job row comes first in the lock order), so that what the
	 * caller then reads of the Job stands until it commits. A Payment Order is made under it: a Change Request that
	 * takes effect or ends at that moment then comes wholly before the order or wholly after it, never in between its
	 * reads. An unknown Job locks nothing.
	 */
	void lockForOrder(UUID jobId);

	/**
	 * The Mentor's Jobs with a confirmed Agreement, newest first (MEN-7's held money). A Self-mentored Job is left out:
	 * its Mentor is its Customer, whose own payment is not money held for them (AD-47 exception 10).
	 */
	List<FundingJob> ofMentor(UUID mentorId);

	/**
	 * Why the Milestone cannot be funded now, read without taking a lock (an order is made under the caller's
	 * {@link #lockForOrder}; a screen reads it with none): M1's guards and the freeze, and for
	 * Milestone 1 before J6 the Agreement and Crew guards of J6 (FR-17, FR-75).
	 * @return the refusal, or {@code null} when funding it now would apply
	 */
	@Nullable ApiException refusal(UUID jobId, UUID milestoneId);

	/**
	 * M1 with its cascade (J6 first for Milestone 1, and J7 after it only for a Job with no repositories: since Story
	 * 23.11a every other Job reaches J7 only once {@code repo}'s Setup vouches for its repositories), checked in full
	 * before the first write; a refusal writes nothing and leaves the caller's transaction usable.
	 * @param paymentOrderId the order whose verified payment this applies, recorded on the event
	 * @param paidVnd the verified payment in whole VND. M1 applies only when it is the Milestone's price as it stands
	 * under the Job lock: an order is made for the price of its day, and a Change Request may have moved the price
	 * since (FR-36, AD-14), so money for the old price funds nothing
	 * @return what M1 recorded, or empty when a guard, the freeze, a state, or the amount refused it
	 */
	Optional<Funded> tryFund(UUID jobId, UUID milestoneId, UUID paymentOrderId, long paidVnd);

	/** The difference a Change Request waits for on a Held Milestone before it takes effect (FR-36). */
	record TopUp(UUID changeRequestId, UUID milestoneId, int number, long amountVnd) {
	}

	/** The Job's Change Request waiting for its top-up, if any. */
	Optional<TopUp> topUpOf(UUID jobId);

	/**
	 * Why a top-up cannot be paid now, read without taking a lock (an order is made under the caller's
	 * {@link #lockForOrder}): no request waits, the freeze (FR-52), or what would keep
	 * its payment from applying the request (AD-14), such as a busy Job or a Milestone handed over and not yet decided.
	 * @return the refusal, or {@code null}
	 */
	@Nullable ApiException topUpRefusal(UUID jobId);

	/**
	 * Applies the waiting Change Request after its top-up's verified payment, in the caller's transaction;
	 * a refusal is answered, never thrown, and leaves the transaction usable. It writes nothing, except that a request
	 * which can never take effect lapses (R94: it changes the objects of a Milestone funded since it was proposed).
	 * @return the top-up applied, or empty when the request no longer waits or cannot apply now
	 */
	Optional<TopUp> tryTopUp(UUID jobId, UUID changeRequestId, UUID paymentOrderId);

}
