package vn.vibefix.product;

import java.util.UUID;

import org.jspecify.annotations.Nullable;

/**
 * AD-49's link step: a GitHub repository of the Customer's becomes the Source Repository of a Product that has none.
 * {@code job} decides whether the Product's Job is in a link window and locks the Job; {@code product} runs every
 * check of the repository, through the Source App, and records the link with the three statements.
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
	 * Links the repository to the Customer's live Product. In order: the Product is the Customer's and has no
	 * repository, and every statement is of the current version, read without a lock and counting nothing; then the
	 * attempt counts against the "Kiểm tra" limit of the Customer's draft of the repository; then every repository
	 * check runs again through the Source App, with the published workflow, outside any transaction (AD-6: no GitHub
	 * call holds a row lock or a connection). Last, one short transaction runs {@code lockJob} first (AD-4: the Job
	 * row comes first), then locks the Product, checks again that it has no repository, records the link, the
	 * statements and the Source status {@code READY}, and makes the draft's Source App binding the Product's. After
	 * the commit, a workflow version already ending within 14 days gets its to-do and notice at once (R12); a failure
	 * there is logged and left to the daily job.
	 * @param lockJob locks the Product's Job and checks again that the link window is open; it throws to refuse
	 * @throws IllegalStateException when called inside a transaction
	 * @throws vn.vibefix.shared.ApiException {@code NOT_FOUND} for a Product that is not the Customer's;
	 * {@code GUARD_FAILED PRODUCT_HAS_REPOSITORY} for a Product that has one; {@code VALIDATION NOTICE_REQUIRED};
	 * {@code GUARD_FAILED NOT_GITHUB}; any repository check's {@code GUARD_FAILED}; what {@code lockJob} throws
	 * @throws vn.vibefix.shared.RateLimitedException {@code CHECK_LIMIT} past the "Kiểm tra" limit
	 */
	Linked link(UUID customerId, UUID productId, Link link, Runnable lockJob);

}
