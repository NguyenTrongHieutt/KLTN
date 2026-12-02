package vn.vibefix.product;

import java.util.UUID;

import org.jspecify.annotations.Nullable;

/**
 * AD-49's link step: a GitHub repository of the Customer's becomes the Source Repository of a Product that has none.
 * {@code job} decides whether the Product's Job is in a link window and holds the Job's lock; {@code product} runs
 * every check of the repository, through the Source App, and records the link with the three statements.
 */
public interface ProductLinks {

	/**
	 * The link step as the posting form submits it.
	 * @param repositoryUrl the repository's GitHub address
	 * @param publicNoticeVersion the version of each statement the Customer acknowledged; every one must be the
	 * current version
	 */
	record Link(String repositoryUrl, @Nullable String publicNoticeVersion, @Nullable String copyPermissionVersion,
			@Nullable String detectionNoticeVersion) {
	}

	/** The repository now linked, by its full name as GitHub answered it. */
	record Linked(UUID productId, String repositoryFullName) {
	}

	/**
	 * Counts one attempt against the "Kiểm tra" limit of the Customer's draft of this repository, before anything
	 * reads GitHub: each attempt to link reads GitHub through the Source App again (Story 23.5c). It is counted
	 * outside any transaction, so a refused attempt still counts.
	 * @throws vn.vibefix.shared.ApiException {@code GUARD_FAILED NOT_GITHUB} for an address that is no GitHub
	 * repository, which counts nothing
	 * @throws vn.vibefix.shared.RateLimitedException {@code CHECK_LIMIT} past the limit
	 */
	void countAttempt(UUID customerId, String repositoryUrl);

	/**
	 * Links the repository to the Customer's live Product, after checking it again through the Source App and with the
	 * published workflow; the draft's Source App binding becomes the Product's, and the Product's Source status is
	 * {@code READY}. Joins the caller's transaction.
	 * @throws vn.vibefix.shared.ApiException {@code NOT_FOUND} for a Product that is not the Customer's;
	 * {@code VALIDATION NOTICE_REQUIRED}; {@code GUARD_FAILED PRODUCT_HAS_REPOSITORY} for a Product that already has
	 * one; any repository check's {@code GUARD_FAILED}
	 */
	Linked link(UUID customerId, UUID productId, Link link);

	/**
	 * After the link has committed: a workflow version already ending within 14 days gets its to-do and notice at once
	 * (R12). A failure is logged and left to the daily job; it never undoes the link.
	 */
	void linked(UUID productId);

}
