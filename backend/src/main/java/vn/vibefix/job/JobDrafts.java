package vn.vibefix.job;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

/**
 * A Draft Job Post made for the Customer from a follow-up (FR-11): the same Draft CUS-6 saves, which
 * only the Customer's J1 publishes (FR-9).
 */
public interface JobDrafts {

	/**
	 * How many Job Drafts the Customer may still make on their Vietnam day (R80), and when the next day begins: read
	 * without a lock, so that a command that makes several can refuse before it makes any.
	 */
	record Allowance(int left, int perDay, Instant renewsAt) {
	}

	/** The Customer's {@link Allowance} now. */
	Allowance allowance(UUID customerId);

	/**
	 * @param assessedJobId the Assessment Job the follow-up comes from, which the Draft records as the Job it continues
	 * from (R75); the Draft gets a Product of its own, with that Job's Product's name, description, AI tools and demo
	 * address and no repository (AD-49)
	 * @param jobTypes Job Type codes
	 * @param counted whether the Draft counts against the Customer's day (R80): one the Customer wrote themself, in a
	 * Self-mentored Assessment, does; one the Mentor proposed does not
	 * @return the Draft's Job ID
	 * @throws vn.vibefix.shared.ApiException as CUS-6's save: {@code NOT_FOUND} for a Job that is not the Customer's or
	 * whose Product is gone, {@code VALIDATION ASSESSMENT_ALONE}, Skill refusals
	 * @throws vn.vibefix.shared.RateLimitedException {@code PRODUCT_LIMIT} when counted past the day's Drafts
	 */
	UUID createDraft(UUID customerId, UUID assessedJobId, String title, @Nullable String problem,
			@Nullable String expected, List<String> jobTypes, List<UUID> skillIds, boolean counted);

	/**
	 * Holds the Job's row {@code FOR KEY SHARE} until the caller's transaction ends, so that every follow-up command
	 * takes the Job's row before its follow-ups' rows, as a Customer's erasure and a Product's deletion do: a Draft's
	 * foreign key names that row (R75), and taking it after the follow-ups could deadlock with them. Joins the caller's
	 * transaction; a Job that does not exist holds nothing.
	 */
	void hold(UUID jobId);

}
