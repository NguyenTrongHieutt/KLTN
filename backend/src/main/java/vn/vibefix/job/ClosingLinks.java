package vn.vibefix.job;

import java.util.UUID;

/**
 * AD-49's last link window (R95, Story 26.8 Tier 2): a Job that started with repositories and no linked repository
 * may link one while its closing choice is open, and the Final Merge then pushes the code there. {@code job} owns
 * the link window and may not depend on {@code repo}, which owns the closing choice; so {@code job} asks through this
 * interface, and {@code repo} implements it.
 */
public interface ClosingLinks {

	/** Whether the accepted code can be pushed into a repository linked now. */
	enum Receivable {

		YES,

		/**
		 * The accepted code's history holds a file under {@code .github/workflows/}, which a run's own token may
		 * never push: no repository can receive it this way, and the code is downloaded instead.
		 */
		WORKFLOW_FILES,

		/** GitHub did not say: nothing is linked on what was not read. */
		UNAVAILABLE

	}

	/** What became of the repository given to the closing choice. */
	enum Bound {

		BOUND,

		/** The choice is no longer open with no repository: it was taken, it ended, or it has one already. */
		NOT_OPEN,

		/** Another open closing choice names that repository. */
		TAKEN

	}

	/**
	 * Whether the Job's closing choice is open, has had its deadline set (J8), and names no repository. The caller
	 * checks it before anything is read, and again under the Job's row lock.
	 */
	boolean open(UUID jobId);

	/**
	 * Whether the Job's accepted code can be received by a Final Merge into a repository linked now. It may read
	 * GitHub, so it is never called inside a transaction (AD-6).
	 */
	Receivable receivable(UUID jobId);

	/**
	 * Gives the Job's open closing choice the repository just linked to its Product, in the link's transaction and
	 * under the Job's row lock, and starts the check of the code for the Final Merge. Anything but {@link Bound#BOUND}
	 * changed nothing, and the caller refuses the link.
	 */
	Bound bind(UUID jobId, long repositoryId, String repositoryFullName);

}
