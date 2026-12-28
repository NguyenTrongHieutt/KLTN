package vn.vibefix.product;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

/**
 * AD-49's link step: a GitHub repository of the Customer's becomes the Source Repository of their Product, in place of
 * the one it had, if any; and its opposite. {@code job} decides whether the Product's Job is in a link window and
 * locks the Job; {@code product} runs every check of the repository, through the Source App, and records the link with
 * the three statements.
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

	/**
	 * The repository now linked, by its full name as GitHub answered it.
	 * @param changed whether the Product's repository changed: another repository ID than before, or one where there
	 * was none; a repeated link of the same repository changes nothing else
	 */
	record Linked(UUID productId, String repositoryFullName, boolean changed) {
	}

	/**
	 * What {@code job} runs in the link's short transaction.
	 * @param lock runs first: locks the Product's Job (AD-4: the Job row comes first) and checks again that the link
	 * window is open; it throws to refuse. It is given the new repository's contributors, as GitHub numeric IDs, when
	 * {@code contributors} asked for them and GitHub answered, and nothing otherwise (FR-13, FR-81)
	 * @param changed runs last, only when the link changed ({@link Linked#changed()})
	 * @param contributors whether the link reads the new repository's contributors for {@code lock}, outside any
	 * transaction (A-03): {@code job} asks once the Job may have a team to compare them with
	 * @param precheck runs outside any transaction, after the attempt is counted against the "Kiểm tra" limit and
	 * before any repository check: what {@code job} must know before a repository is worth checking, and may read
	 * GitHub for (the link at the closing choice, Story 26.8); it throws to refuse
	 */
	record Window(Consumer<Optional<Set<Long>>> lock, Runnable changed, boolean contributors, Runnable precheck) {

		/** A window with nothing to check before the repository is. */
		public Window(Consumer<Optional<Set<Long>>> lock, Runnable changed, boolean contributors) {
			this(lock, changed, contributors, () -> {
			});
		}

	}

	/**
	 * Links the repository to the Customer's live Product, replacing the link it had (R82). In order: the Product is
	 * the Customer's, and every statement is of the current version, read without a lock and counting nothing; then
	 * the attempt counts against the "Kiểm tra" limit of the Customer's draft of the repository; then
	 * {@code window.precheck} runs; then every repository check runs again through the Source App, with the published
	 * workflow, outside any transaction (AD-6: no GitHub call holds a row lock or a connection). Then one short transaction runs {@code window.lock}, takes the
	 * repository's advisory lock, locks the Product, checks again that no live Product of another account holds the
	 * repository (R76), records the link, the statements and the Source status {@code READY}, ends the Product's
	 * former Source App binding and makes the draft's binding the Product's, and runs {@code window.changed} when the
	 * repository changed. After the commit the repository's languages are read for the Job Post (R85), and a workflow
	 * version already ending within 14 days gets its to-do and notice at once (R12); a failure of either is logged and
	 * left (the daily job follows the end date anyway).
	 * @throws IllegalStateException when called inside a transaction
	 * @throws vn.vibefix.shared.ApiException {@code NOT_FOUND} for a Product that is not the Customer's;
	 * {@code VALIDATION NOTICE_REQUIRED}; {@code GUARD_FAILED NOT_GITHUB}; any repository check's {@code GUARD_FAILED},
	 * {@code REPO_ALREADY_LINKED} among them; what {@code window.precheck}, {@code window.lock} or
	 * {@code window.changed} throws, and what {@code window.changed} throws takes the recorded link back
	 * @throws vn.vibefix.shared.RateLimitedException {@code CHECK_LIMIT} past the "Kiểm tra" limit
	 */
	Linked link(UUID customerId, UUID productId, Link link, Window window);

	/**
	 * Removes the Customer's Product's link in the caller's transaction, which locked the Product's Job first (AD-4):
	 * the Product's Source App binding ends, the repository's values, the statements, the Source status and the
	 * languages are cleared, the Product's Source App and workflow to-dos close, and the removal is audited. vibefix
	 * never uninstalls the Customer's Source App.
	 * @return whether a repository was linked; with none nothing changes
	 * @throws vn.vibefix.shared.ApiException {@code NOT_FOUND} for a Product that is not the Customer's
	 */
	boolean unlink(UUID customerId, UUID productId);

}
