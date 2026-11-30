package vn.vibefix.reputation;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Private feedback about Mentors (FR-78, FR-62, AD-20), for Administrators only (ADM-1, ADM-2, Story
 * 10.1); no Mentor, Customer, or Crew surface ever reads it. The members of a Self-mentored Job give theirs about the
 * Customer who led it: it is read here too, by its own methods, and no method about Mentors counts it (R60).
 */
public interface PrivateFeedback {

	/**
	 * One person's private feedback in one role, as a Mentor or as a Customer who led their own Jobs, by the method
	 * asked: average to one decimal, count, and the comments given.
	 */
	record Summary(UUID mentorId, BigDecimal average, int count, List<String> comments) {
	}

	/** Statistics across Mentors, only when there are enough to keep each author unseen. */
	record Statistics(BigDecimal average, int count, int mentors) {
	}

	/** The Mentor's summary, when anyone gave them feedback. */
	Optional<Summary> summary(UUID mentorId);

	/** Mentors averaging below 3 over at least 3 feedbacks (ADM-1's filter). */
	List<Summary> belowThreshold();

	/** The overall figure, only with at least 5 feedbacks across at least 3 Mentors (FR-62). */
	Optional<Statistics> statistics();

	/**
	 * The private feedback about a person as the Customer who led their own Self-mentored Jobs (R60, AD-47 exception
	 * 8), which no figure about Mentors counts; {@link Summary#mentorId} then names that Customer.
	 */
	Optional<Summary> customerSummary(UUID customerId);

	/** Such Customers averaging below 3 over at least 3 feedbacks: FR-78's thresholds, counted apart. */
	List<Summary> customersBelowThreshold();

	/**
	 * The overall figure of feedback on such Customers, only with at least 5 feedbacks across at least 3 of them;
	 * {@link Statistics#mentors} then counts those Customers.
	 */
	Optional<Statistics> customerStatistics();

}
