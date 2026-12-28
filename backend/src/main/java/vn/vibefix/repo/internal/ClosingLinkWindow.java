package vn.vibefix.repo.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.github.GitHubException;
import vn.vibefix.job.ClosingLinks;
import vn.vibefix.repo.internal.FinalMergeAuthorizations.Authorization;

/**
 * {@link ClosingLinks} for {@code job} (R95, R96, AD-49, Story 26.8 Tier 2): what the closing choice says about a
 * repository linked at the end. The choice must be open with its deadline set and no repository; the accepted code's
 * history must hold no workflow file ({@link WorkflowHistories}); and the link, once {@code product} recorded it,
 * gives the choice its repository and starts the Final Merge's check, as J8 does for a repository linked at the
 * start.
 */
@Component
class ClosingLinkWindow implements ClosingLinks {

	private static final Logger log = LoggerFactory.getLogger(ClosingLinkWindow.class);

	private final FinalMergeAuthorizations authorizations;

	private final FinalMerges merges;

	private final WorkflowHistories histories;

	/** Reads back a merged pull request whose record was lost; looked up on use. */
	private final ObjectProvider<CodeReceipts> receipts;

	ClosingLinkWindow(FinalMergeAuthorizations authorizations, FinalMerges merges, WorkflowHistories histories,
			ObjectProvider<CodeReceipts> receipts) {
		this.receipts = receipts;
		this.authorizations = authorizations;
		this.merges = merges;
		this.histories = histories;
	}

	@Override
	@Transactional(readOnly = true)
	public boolean open(UUID jobId) {
		return this.authorizations.openOf(jobId).filter(Authorization::linkable).isPresent();
	}

	@Override
	public Receivable receivable(UUID jobId) {
		try {
			// A workflow file already on record decides it, whatever GitHub answers about the rest.
			if (this.histories.known(jobId).filter(paths -> !paths.isEmpty()).isPresent()) {
				return Receivable.WORKFLOW_FILES;
			}
			// A merged pull request with no record (Story 26.8 Tier 1) has no history on record either, and the check
			// would find it only after the one link is spent: it is read back first.
			if (!this.receipts.getObject().mergesReadBack(jobId)) {
				return Receivable.UNAVAILABLE;
			}
			Optional<List<String>> paths = this.histories.read(jobId);
			if (paths.isEmpty()) {
				return Receivable.UNAVAILABLE;
			}
			return paths.get().isEmpty() ? Receivable.YES : Receivable.WORKFLOW_FILES;
		}
		catch (GitHubException failed) {
			// The message names the step and GitHub's status, never a token.
			log.warn("The workflow history of Job {} was not read for its link at the closing choice: {}", jobId,
					failed.getMessage());
			return Receivable.UNAVAILABLE;
		}
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Bound bind(UUID jobId, long repositoryId, String repositoryFullName) {
		Bound bound = this.authorizations.bind(jobId, repositoryId, repositoryFullName);
		if (bound == Bound.BOUND) {
			// As J8 does for a repository linked at the start: the code is checked as soon as it has somewhere to go.
			this.merges.prepare(jobId);
		}
		return bound;
	}

}
