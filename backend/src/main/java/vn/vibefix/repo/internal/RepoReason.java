package vn.vibefix.repo.internal;

/** Why {@code repo} refused a command, as the {@code reason} of its Problem Details. */
enum RepoReason {

	/** Data deletion is confirmed once the Job is Closing, Closed, or Cancelled (FR-66). */
	JOB_NOT_ENDED,

	/** Only the Mentor and the Crew confirm data deletion (FR-66). */
	NOT_A_DUTY,

	/** "Thử lại" starts a new Setup only after a block (Story 7.2). */
	SETUP_NOT_BLOCKED,

	/** The Setup waits for the Customer's self-confirmation of the head before anything is copied (R4, Story 23.6b). */
	SELF_CONFIRMATION_MISSING,

	/** A self-confirmation is recorded only while the Setup waits for one, its head read (Story 23.6b). */
	SETUP_NOT_CONFIRMING,

	/** A self-confirmation names N-32's current version (Story 23.6b). */
	NOTICE_REQUIRED,

	/** GitHub could not be read now, so nothing was recorded; try again (Story 23.6b). */
	GITHUB_UNAVAILABLE,

	/** A Setup runs only while a Code Job is Starting (AD-11). */
	JOB_NOT_STARTING,

	/** A Dispute freezes the Job, so no new Setup starts (AD-28). */
	JOB_FROZEN,

	/** No renamed or transferred Source Repository waits for re-confirmation (FR-20). */
	NOTHING_TO_RECONFIRM,

	/** No Source App installation reaches the re-confirmed repository, or it lacks AD-10's permissions (Story 23.5). */
	SOURCE_APP_MISSING,

	/** The Source App's selection is not exactly the registered repository and live Products' (AD-10, Story 23.5). */
	SOURCE_APP_WRONG_REPOSITORY,

	/** The re-confirmed repository has no published {@code vibefix.yml} on its default branch (AD-45). */
	WORKFLOW_MISSING,

	/** The re-confirmed repository's {@code vibefix.yml} is no published version (AD-45). */
	WORKFLOW_MISMATCH,

	/**
	 * The Source's {@code vibefix.yml} is an accepted version published before the one-repository copy, whose input
	 * check refuses an empty {@code working}, so an Assessment Job's read-only copy cannot run; the Customer adds the
	 * published file again (R6, AD-45, Story 23.11a). A Code Job never sees it: its copy has two targets. The Setup
	 * blocks with {@link JobSetups.Block#WORKFLOW_TOO_OLD}, which carries this name.
	 */
	WORKFLOW_TOO_OLD,

	/** The Customer no longer administers the re-confirmed repository (FR-20, AD-13). */
	NO_ADMIN_PERMISSION,

	/**
	 * The Job has no open closing choice, and no accepted work left to download either, so there is nothing to
	 * confirm receiving (FR-37, FR-38, D10, Story 23.10a).
	 */
	NO_CLOSING_CHOICE_OPEN,

	/** The Customer has already confirmed they have the code (FR-38, Story 23.10a). */
	CODE_RECEIPT_RECORDED,

	/**
	 * "Tải mã về máy" has nothing to hand over (R97, R98, Story 26.8): the Job is not Closing or ended, it holds no
	 * accepted code, or its repositories were deleted.
	 */
	NO_CODE_TO_DOWNLOAD,

	/** GitHub named no address for the archive now, so there is nothing to hand to the browser; try again (R97). */
	DOWNLOAD_UNAVAILABLE,

	/**
	 * The Job asked for its download address too often (Story 26.8): {@code 429} with {@code Retry-After} until the
	 * window of the first of them ends. Each request spends calls of the Platform App's shared budget on GitHub.
	 */
	DOWNLOAD_LIMIT,

	/** The Final Merge branch was read back, so the code is already in the Customer's project (FR-37). */
	FINAL_MERGE_DONE,

	/** The Final Merge is not checked and waiting for the Customer's confirmation (FR-37). */
	FINAL_MERGE_NOT_READY,

	/** The Customer already set the Final Merge run going (FR-38). */
	FINAL_MERGE_CONFIRMED,

	/**
	 * The accepted code changes a file under {@code .github/workflows/}, which a run's own token can never push, so
	 * the Final Merge cannot run (FR-37, AD-11, R1, deferred-work 626).
	 */
	WORKFLOW_FILES_CHANGED,

	/**
	 * "Xem mã trên GitHub" cannot change now (R84, Story 26.6): the Job has no Setup, no platform repositories, left
	 * Starting before they were made, or they are deleted.
	 */
	READ_SWITCH_UNAVAILABLE,

	/**
	 * "Xem mã trên GitHub" was turned on three times for this Job in the last 24 hours (the author's decision of
	 * 2026-12-10): {@code 429} with {@code Retry-After} until the oldest of the three is 24 hours old.
	 */
	READ_SWITCH_LIMIT

}
