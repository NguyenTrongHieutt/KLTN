package vn.vibefix.identity;

import java.util.UUID;

/**
 * The GitHub gate of the commands that create work and of "Tìm việc" (FR-80, AD-19): checking a repository and
 * linking it to a Job (AD-49), publishing a Self-mentored Job, bidding, signing the Mentor's NDA, the Crew member's
 * NDA and commitment, and every read of "Tìm việc" (X1): MEN-2's Job Posts, capacity, and Recommendations, and
 * MEN-3's Job Post with its screenshots, Customer Rating, and invitation. Being invited to bid needs the same
 * link, which the Mentor directory reads as a Mentor's availability by the same rule. The link is read
 * from the database on every call, never from the session, so an unlink applies to the next request. The SPA
 * shows the GitHub gate (UX-DR95), and this refusal makes sure it is never the only guard. Every other user
 * command asks {@link ActiveAccount}. An Administrator holds no role in any Job (FR-2), so it is refused.
 */
public interface GitHubGate {

	/**
	 * No account role is checked before it (Story 20.3), and no Mentor needs an approval (Story 19.7).
	 * @throws vn.vibefix.shared.ApiException {@code FORBIDDEN} for an Administrator; {@code FORBIDDEN} with
	 * {@code ACCOUNT_LOCKED} for a locked, erased, or unknown account, else with {@code GITHUB_NOT_LINKED} while
	 * no GitHub account is linked
	 */
	void requireGitHubLinked(UUID accountId);

	/**
	 * As {@link #requireGitHubLinked}, and the account's row stays share-locked until the caller's transaction ends
	 * (Story 26.6). Unlinking locks that row for update before it reads what keeps the link, so a command that is about to
	 * keep the link, such as turning "Xem mã trên GitHub" on, and an unlink run one after the other: the unlink then sees
	 * the command's blocker, or the command sees the link gone. Call it inside the caller's transaction.
	 * @throws vn.vibefix.shared.ApiException as {@link #requireGitHubLinked}
	 */
	void requireGitHubLinkedHeld(UUID accountId);

}
