package vn.vibefix.identity;

import java.util.Objects;
import java.util.UUID;

/**
 * Something that keeps an account from unlinking GitHub (FR-80, R14, R78, AD-19): a live Product with a linked
 * repository, an open bid or Crew Application, a Mentor or Crew role in a Job that is not Closed or Cancelled, a
 * Milestone or split a former Crew member is a party of (Stories 20.4, 22.1), or a Customer's "Xem mã trên GitHub" that
 * is on while the Job's repositories exist (R84, Story 26.6). Being a Job's Customer keeps nothing by itself (Story
 * 26.1). Unlinking waits until no participant reports one. A re-link must return the same numeric ID in
 * every case, blocker or not.
 * @param module the module reporting it
 * @param reason the module's code: {@code LIVE_PRODUCT}, {@code JOB_ROLE}, {@code MILESTONE_PENDING},
 * {@code SPLIT_PENDING}, {@code OPEN_BID}, {@code OPEN_CREW_APPLICATION} or {@code INTERMEDIARY_READ}
 * @param subjectId the Product or the Job it concerns
 * @param name what ACC-2 calls it: the Product's name or the Job's title
 */
public record GitHubLinkBlocker(String module, String reason, UUID subjectId, String name) {

	public GitHubLinkBlocker {
		Objects.requireNonNull(module, "module");
		Objects.requireNonNull(reason, "reason");
		Objects.requireNonNull(subjectId, "subjectId");
		Objects.requireNonNull(name, "name");
	}

}
