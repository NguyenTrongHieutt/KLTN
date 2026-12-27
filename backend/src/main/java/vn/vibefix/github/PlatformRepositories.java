package vn.vibefix.github;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;

import org.jspecify.annotations.Nullable;

/**
 * A Job's repositories in the platform organization (AD-11, AD-10, D1, D5): the Intermediary Repository and
 * the Working Repository, two private copies of the Source Repository at one approved commit, which J7 copies on the
 * Customer's own GitHub Actions (Story 23.6b), never in vibefix's sandbox. There is no fork, and GitHub Free takes no
 * ruleset on a private repository, so "only the System writes the Intermediary" is read back from its collaborators
 * and invitations. Every call mints a token for its one step, narrowed as AD-10 lists, and revokes it. Nothing here
 * copies code: a handover's copy runs on the runner's GitHub Actions (AD-46, Story 23.8a), and vibefix only reads the
 * branch back and opens the pull request.
 * @throws GitHubException from every method when GitHub refuses or cannot be reached
 */
public interface PlatformRepositories {

	/** A repository in the platform organization. */
	record PlatformRepository(long id, String name, String fullName) {
	}

	/** The repository named {@code name} in the organization, if it exists. */
	Optional<PlatformRepository> find(String name);

	/**
	 * A new private repository, with Wiki, Issues, Projects, and Discussions off (the creation token). Forking
	 * stays off through the organization's private forking setting, and its Actions stay disabled through the
	 * organization's policy, which lets only the runner run.
	 */
	PlatformRepository create(String name);

	/**
	 * The runner (AD-46), the one repository of the organization whose GitHub Actions may run: empty when none is
	 * configured, which {@link #organizationDifferences()} reports, or when GitHub does not show it.
	 */
	Optional<PlatformRepository> runner();

	/** The one workflow the runner holds, a file name in its {@code .github/workflows/} (AD-45, AD-46). */
	String runnerWorkflow();

	/**
	 * How the organization differs from AD-11's settings: two-factor authentication required, base permission
	 * none, members never forking private repositories, and GitHub Actions on the runner only ("Selected
	 * repositories" listing {@code vibefix.github.runner-repository} alone, the organization's own actions, read
	 * tokens, and no pull request approvals). An unset runner is a difference.
	 */
	List<String> organizationDifferences();

	/**
	 * How the runner differs from AD-46 (deferred-work 634): private, holding only the published copy workflow
	 * in {@code .github/workflows/} of its default branch, as an accepted blob (AD-45, Story 23.4), with no
	 * collaborator and no invitation. Empty when no runner is configured, which {@link #organizationDifferences()}
	 * reports.
	 */
	List<String> runnerDifferences();

	/**
	 * What inviting someone did (AD-11).
	 * @param invitationId the new invitation, or none when GitHub added the person at once (HTTP 204: they
	 * are an organization member, AD-11's {@code MEMBER_DRIFT})
	 * @param expiresAt when GitHub expires the invitation, 7 days after it was sent
	 */
	record Invited(@Nullable Long invitationId, @Nullable Instant expiresAt) {

		public boolean memberDrift() {
			return this.invitationId == null;
		}

	}

	/**
	 * Invites {@code login} with read permission. A pending invitation keeps the permission it was sent
	 * with, so the platform never raises or edits one (Spike S4).
	 */
	Invited invite(PlatformRepository repository, String login);

	/** Whether {@code login} is a collaborator now: their invitation was accepted. */
	boolean collaborator(PlatformRepository repository, String login);

	/**
	 * The numeric GitHub IDs of the repository's collaborators now (AD-10 "Logins by ID"), every page: an
	 * invitee among them accepted, whatever their login has become.
	 */
	Set<Long> collaboratorIds(PlatformRepository repository);

	/**
	 * The current login of the GitHub account with this numeric ID (AD-10 "Logins by ID"), read with the
	 * Platform App just before a call that names the person ({@code GET /user/{id}}).
	 * @return empty when GitHub has no such account any more
	 */
	Optional<String> login(long githubUserId);

	/** Raises an accepted collaborator to write in place, with no new invitation. */
	void raise(PlatformRepository repository, String login);

	/** The collaborator's role as GitHub reads it back ({@code read}, {@code write}, and so on), or {@code none}. */
	String role(PlatformRepository repository, String login);

	/**
	 * The organization's outside collaborators without two-factor authentication, every page: each numeric
	 * GitHub ID with its lower-case login.
	 */
	Map<Long, String> withoutTwoFactor();

	/** Whether {@code login} is a member of the organization. */
	boolean organizationMember(String login);

	/** Removes a direct collaborator, as AD-11 does once a drifted member has left the organization. */
	void removeCollaborator(PlatformRepository repository, String login);

	/** Every branch and tag head ({@code refs/heads/…}, {@code refs/tags/…}) and the object it points at (AD-12). */
	Map<String, String> refs(PlatformRepository repository);

	/**
	 * An open pull request, with the login and the numeric ID of the account that opened it.
	 * @param authorId {@code null} when GitHub named no account ID
	 */
	record PullRequest(int number, String authorLogin, @Nullable Long authorId) {
	}

	/** The Platform App's bot login, {@code {slug}[bot]}, lower-case: the System's actor on GitHub. */
	String botLogin();

	List<PullRequest> openPullRequests(PlatformRepository repository);

	/** Closes a pull request: one the System did not open (FR-19, SG-16), or its own after a handover failed. */
	void closePullRequest(PlatformRepository repository, int number);

	/**
	 * Opens the System's pull request from {@code head} to {@code base} in the same repository, or answers
	 * the one already opened from {@code head}, open or closed, so a retry opens none twice (AD-11).
	 * @return its number
	 */
	int openPullRequest(PlatformRepository repository, String head, String base, String title, String body);

	/**
	 * Merges the pull request exactly at {@code sha} with a merge commit (FR-33, AD-11); GitHub refuses it
	 * with 409 when its head branch no longer holds {@code sha}. A pull request already merged changes nothing.
	 */
	void mergePullRequest(PlatformRepository repository, int number, String sha, String title);

	/** Whether the pull request is merged, read back from GitHub. */
	boolean pullRequestMerged(PlatformRepository repository, int number);

	/**
	 * A pull request as GitHub shows it now.
	 * @param state {@code open} or {@code closed}; a merged one is {@code closed} too
	 */
	record PullRequestState(int number, String state, boolean merged, String title) {
	}

	PullRequestState pullRequest(PlatformRepository repository, int number);

	/**
	 * A merged pull request's merge as GitHub shows it on the pull request itself.
	 * @param mergeCommitSha the commit the merge left on the base branch, which is that branch's head right after it;
	 * {@code null} when GitHub's answer names none
	 * @param mergedAt when GitHub merged it; {@code null} when GitHub's answer names no time
	 */
	record MergedPullRequest(@Nullable String mergeCommitSha, @Nullable Instant mergedAt) {
	}

	/** The pull request's merge, in the one read that says whether it is merged; empty while it is not. */
	Optional<MergedPullRequest> mergedPullRequest(PlatformRepository repository, int number);

	/**
	 * The address of the repository's archive at one commit, as a ZIP (R97, Story 26.8; Spike S7 part C): GitHub
	 * answers the archive request with a redirect, and its address is returned, not followed. The address opens with
	 * no credential for a few minutes, also after the token that asked for it is gone, so it is handed to the person
	 * it is for and to nobody else: never logged, audited or stored. Nothing is downloaded here.
	 * @param sha the commit whose tree the archive holds
	 * @throws GitHubException when GitHub names no address
	 */
	java.net.URI archiveAddress(PlatformRepository repository, String sha);

	/** The body of every comment on the pull request's conversation, oldest first, every page. */
	List<String> pullRequestComments(PlatformRepository repository, int number);

	/** Adds a comment to the pull request's conversation. */
	void commentOnPullRequest(PlatformRepository repository, int number, String body);

	/** Renames and closes the pull request in one PATCH (R26); its head branch stays. */
	void renameAndClosePullRequest(PlatformRepository repository, int number, String title);

	/**
	 * One commit of a compared range (AD-33).
	 * @param message the first line of its message, at most 300 characters
	 * @param authorId the author's GitHub numeric ID; {@code null} when GitHub resolved no account
	 */
	record ComparedCommit(String sha, String message, @Nullable Long authorId, @Nullable String authorLogin) {
	}

	/**
	 * What {@code base...head} holds (FR-32, AD-18).
	 * @param commits oldest first, at most 250
	 * @param files every path a commit added, changed, removed, or renamed (both names), at most 300; a handover
	 * reads its full list from the copy run's report instead (FR-32, Story 23.8a), and this one is a hint
	 * @param truncated whether GitHub cut either list
	 * @param filesCut whether GitHub cut the list of files: it listed {@link #COMPARED_FILES} entries, its most. A
	 * renamed file is one entry and two paths, so the number of paths does not say it
	 */
	record Comparison(List<ComparedCommit> commits, List<String> files, boolean truncated, boolean filesCut) {

		public Comparison {
			commits = List.copyOf(commits);
			files = List.copyOf(files);
		}

	}

	/** How many changed files GitHub lists at most for a comparison, and for one commit. */
	int COMPARED_FILES = 300;

	/** The commits and changed paths from {@code baseSha} to {@code headSha} of the repository. */
	Comparison compare(PlatformRepository repository, String baseSha, String headSha);

	/**
	 * Every file directly under {@code .github/workflows/} at {@code ref}, with its blob SHA, so the Final Merge's
	 * pre-check can compare the Intermediary's tree with the Source Repository's without reading a byte of content
	 * (FR-37, AD-11, Story 23.9a).
	 * @param ref a branch's name, or a 40-hex commit
	 * @return each file's path to its blob SHA, by path; empty when the folder is not there
	 */
	SortedMap<String, String> workflowFiles(PlatformRepository repository, String ref);

	/**
	 * The paths under {@code .github/workflows/} that the newest commit reachable from {@code sha} which changed
	 * anything there changed (FR-37, AD-11, Story 26.8). It tells whether a history that is pushed whole, into a
	 * repository it has nothing in common with, holds a workflow file, which a run's own token may never push: the
	 * tree at {@code sha} does not say, since a file added and removed again is gone from it and still in the history.
	 * <p>
	 * It is GitHub's own listing of the commits of a path. As git does by default, that listing follows one parent
	 * alone at a merge whose files there equal that parent's, so a file added and removed again inside a branch that
	 * was merged is never listed from the tip. When the tip lists nothing, every parent of every merge commit
	 * reachable from {@code sha} is therefore asked the same question: each stretch of commits between two merges is
	 * then listed from its own newest commit, with no merge above it to turn the walk away. That costs two requests a
	 * merge commit, once for a history with no workflow file.
	 * @param sha a 40-hex commit
	 * @param asked the commits whose listing already named nothing, which this read skips and adds to. One set serves
	 * the reads of one repository's handovers in turn: a later handover's history holds the earlier ones, so each
	 * merge's parents are asked once
	 * @return the paths, by path; empty when no commit reachable from {@code sha} changed a path there; the folder
	 * alone when GitHub names the commit and none of its files
	 * @throws GitHubException when GitHub cannot be reached, does not know the commit, answers with no list, or the
	 * history is too long to walk: "no workflow file" is never concluded from an answer that does not say it
	 */
	List<String> workflowHistory(PlatformRepository repository, String sha, Set<String> asked);

	/** The repository's direct collaborators, lower-case login to role ({@code read}, {@code write}, and so on). */
	Map<String, String> directCollaborators(PlatformRepository repository);

	/** The lower-case logins with a pending invitation. */
	Set<String> pendingInvitees(PlatformRepository repository);

	/**
	 * The repository's settings read back against AD-11's: private, with Wiki, Issues, Projects, Discussions,
	 * and forking off, and GitHub Actions disabled ({@code GET /repos/{r}/actions/permissions} answers
	 * {@code enabled: false}; nothing sets it, the organization's policy disables it).
	 */
	List<String> settingsDifferences(PlatformRepository repository);

	/** How the organization's people differ: owners other than {@code operatorLogin}, and any member who is no owner. */
	List<String> organizationPeopleDifferences(@Nullable String operatorLogin);

	/** How the Platform App's installation differs from AD-10's: All repositories, not suspended. */
	List<String> installationDifferences();

	/**
	 * The lower-case logins behind the repository's recent events (SM-2, SG-22), each with the types of the events they
	 * caused, as GitHub names them ({@code PushEvent}, {@code MemberEvent}, and so on).
	 */
	Map<String, Set<String>> recentActors(PlatformRepository repository);

	/**
	 * The commit SHA {@code branch} of a private platform repository points at now
	 * ({@code GET /repos/{fullName}/git/ref/heads/{branch}}), such as the Working Repository's default branch that a
	 * handover reads, or both repositories read back after J7's copy, with a token narrowed to it holding
	 * {@code contents} read.
	 */
	String branchHead(PlatformRepository repository, String branch);

	/**
	 * The first commit of a platform repository that copies no Source Repository (R87, Story 26.7).
	 * @param branch the repository's default branch, which holds the commit
	 * @param sha the commit
	 */
	record Seed(String branch, String sha) {
	}

	/**
	 * Starts an empty repository of the organization from the platform's own commit (R87, Spike S7 part A):
	 * {@code README.md} holding {@code readme}, on the default branch, made by the contents endpoint with an author and
	 * a committer of the platform's own, so that GitHub does not sign it. A repository whose default branch already has
	 * a head is left as it is and that head is answered, so a step tried again writes nothing twice.
	 */
	Seed seed(PlatformRepository repository, String readme, String message);

	/**
	 * Makes {@code target} start from the very commit {@code source} starts from (R87, Spike S7 part A). GitHub stamps
	 * its own dates on a commit the contents endpoint makes, so two repositories seeded alike hold two commits; this
	 * reads {@code seed} in {@code source}, creates it again in {@code target} with the Git database endpoints (the same
	 * tree, message, author, committer and dates, no parent), and moves {@code target}'s branch to it by force. A branch
	 * already at {@code seed} changes nothing.
	 * <p>
	 * The one forced move the platform makes, and only over its own first commit: {@code target}'s branch must hold a
	 * root commit with the seed's tree, in a repository nobody was invited to yet.
	 * @return the head of {@code target}'s branch, which is {@code seed}'s commit
	 * @throws GitHubException with status 0 when {@code target}'s branch holds anything else, or when GitHub made
	 * another commit than {@code seed}'s (it signed it, say): nothing is moved then
	 */
	String shareSeed(PlatformRepository source, Seed seed, PlatformRepository target);

	/** Removes {@code login}'s pending invitation, if any (FR-21). */
	void removeInvitation(PlatformRepository repository, String login);

	/** Deletes the repository; a repository already gone changes nothing (FR-21). */
	void delete(PlatformRepository repository);

}
