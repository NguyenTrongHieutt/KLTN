package vn.vibefix.identity;

import java.util.List;
import java.util.UUID;

/**
 * A module's part in an account's GitHub link (FR-80, R14, AD-19, AD-24): what keeps the account from
 * unlinking GitHub. {@code identity} collects every participant bean, so it depends on none of the modules that
 * answer: {@code product} for a live Product, {@code job} for a role in a running Job, {@code matching} for an
 * open bid, and {@code repo} for a Customer's "Xem mã trên GitHub" (Story 26.6).
 */
public interface GitHubLinkParticipant {

	/** What in this module keeps {@code accountId} from unlinking GitHub. */
	List<GitHubLinkBlocker> githubLinkBlockers(UUID accountId);

}
