package vn.vibefix.job.internal;

/** {@code job}'s refusal reasons ({@code reason.job.*} in {@code vi.json}). */
enum JobReason {

	/** Assessment is chosen together with another Job Type (FR-9). */
	ASSESSMENT_ALONE,

	/** Only a Draft is edited here. */
	JOB_NOT_DRAFT,

	/** A follow-up Job continues only a Closed Job (R75, AD-20 "Post a follow-up Job", Story 26.9). */
	JOB_NOT_CLOSED,

	/** The Self-mentored mode is switched off on this platform ({@code features.selfMentoredJobs}, FR-85). */
	SELF_MENTORED_OFF,

	/** J11, J12: the publication or the switch does not name the current version of notice N-34 (FR-85). */
	SELF_MENTORED_NOTICE,

	/** J1 publishes a normal Job's Draft and J11 a Self-mentored Job's: this Draft holds the other mode (FR-85). */
	JOB_MODE_MISMATCH,

	/** J12: the Open Job has an open Application, so it is not switched to self-mentored (FR-85); with {@code count}. */
	OPEN_APPLICATIONS,

	/** The Job's screenshots would pass 200 MB (AD-34). */
	JOB_FILE_QUOTA,

	/** Publishing needs every guided answer, a Job Type, the budget, and a future deadline (FR-9). */
	JOB_INCOMPLETE,

	/** The Job is no longer in a state the transition leaves from (AD-4). */
	STATE_CHANGED,

	/** An open Dispute freezes the Job's Milestones (FR-52). */
	JOB_FROZEN,

	/** J3: the bidder unlinked GitHub, or was locked or erased, since bidding (FR-13, FR-15, SG-52). */
	MENTOR_NOT_AVAILABLE,

	/** J3: the Mentor reached the FR-61 limit on active Jobs (FR-13). */
	MENTOR_AT_JOB_LIMIT,

	/** J5: the Customer cancels the selection before the FR-15 signature period ends. */
	NDA_PERIOD_RUNNING,

	/** The Agreement draft is not complete enough to share; {@code problems} lists why (FR-16). */
	AGREEMENT_INCOMPLETE,

	/** The person shares a person-link signal with the Mentor or the Customer; never says which (AD-19). */
	CONFLICT_OF_INTEREST,

	/**
	 * One role per Job (AD-43): the person already holds another role in this Job, as its Customer, its Mentor,
	 * or a Crew member, so they are neither picked for its Crew nor selected as its Mentor.
	 */
	ROLE_TAKEN,

	/** The person contributed to the Source Repository (FR-75, FR-81). */
	APPLICANT_IS_CONTRIBUTOR,

	/**
	 * The repository being linked has the Job's Mentor or a member of its Crew, picked or active, among its
	 * contributors (FR-13, FR-81, the author's decision of 2026-12-10): the link is refused and nothing changes.
	 */
	TEAM_MEMBER_IS_CONTRIBUTOR,

	/**
	 * Who contributed to the Customer's repository could not be read through their Source App, so the link (with a
	 * team to compare) or J3 (for a bid made before the link) waits (fails closed, A-03); the Customer can check their
	 * Source App and try again.
	 */
	REPOSITORY_CONTRIBUTORS_UNKNOWN,

	/**
	 * Who contributed could not be read through the Customer's Source App, so the pick or the signature waits (fails
	 * closed, A-03).
	 */
	CONTRIBUTORS_UNKNOWN,

	/** The Customer already approved this draft version (FR-17). */
	AGREEMENT_APPROVED,

	/** The Customer asked for changes on this version; the Mentor shares a new one first (FR-16). */
	CHANGES_REQUESTED,

	/** A Code Job's approval needs the Freeze Commitment N-6 (FR-17). */
	FREEZE_COMMITMENT_REQUIRED,

	/** The Mentor confirms only the Customer's approved latest version (FR-17). */
	AGREEMENT_NOT_APPROVED,

	/** A confirmed Agreement changes only through a Change Request (FR-17, AD-29). */
	AGREEMENT_CONFIRMED,

	/** The live draft has edits the Customer has not seen; the Mentor shares them first (AD-29). */
	DRAFT_CHANGED,

	/** J6 and M1 wait for the confirmed Agreement (FR-17). */
	AGREEMENT_NOT_CONFIRMED,

	/**
	 * A Change Request names the first "Mã nguồn" of a Job that started with no repositories (R88, D6, Story 26.3):
	 * repositories are decided before the start, so the Customer posts a follow-up Job.
	 */
	JOB_HAS_NO_REPOSITORIES,

	/**
	 * Another Job that is no Assessment, of a Product linked to the same GitHub repository, is in Starting, Active or
	 * Closing (AD-49, R76; it replaced {@code PRODUCT_HAS_RUNNING_JOB}).
	 */
	REPOSITORY_HAS_RUNNING_JOB,

	/**
	 * The Job's repository link is fixed: its Agreement is complete, or the Job left the link window (AD-49, R82). The
	 * last time to link is the closing choice, once and while that choice is open with no repository (R95, Story
	 * 26.8).
	 */
	REPOSITORY_LINK_FIXED,

	/**
	 * A repository cannot be linked at the closing choice: the Job's accepted code holds a file under
	 * {@code .github/workflows/} somewhere in its history, which the Final Merge's run may never push (R96, Story
	 * 26.8). The code is received by "Tải mã về máy".
	 */
	WORKFLOW_FILES_CHANGED,

	/**
	 * GitHub did not answer whether the Job's accepted code can be pushed into a repository linked at the closing
	 * choice (Story 26.8): nothing is linked, and the Customer tries again.
	 */
	GITHUB_UNAVAILABLE,

	/** Another Milestone of the Job is Held (FR-41). */
	MILESTONE_HELD,

	/** The Milestone is not the next Planned one, or the Job cannot fund it in its state (FR-41). */
	MILESTONE_NOT_FUNDABLE,

	/**
	 * J7 waits for the Job's repositories: a Code Job's two with verified write, an Assessment Job's one private
	 * read-only copy read back at the confirmed head (FR-18, Epic 7, Story 23.11a).
	 */
	REPOSITORIES_NOT_READY,

	/** Only the Job's Mentor hands a Milestone over (FR-32). */
	MENTOR_ONLY,

	/** In a Self-mentored Job only an active Crew member hands a Milestone over (FR-32, AD-47 exception 1). */
	MEMBER_ONLY,

	/** A Code Job's handover needs its Handover Commit, recorded from Epic 7 on (FR-32, AD-4). */
	HANDOVER_COMMIT_MISSING,

	/** A Code Job's Milestone is accepted only once its Handover Commit is merged (FR-33, AD-5). */
	HANDOVER_NOT_MERGED,

	/** Only the Job's Customer accepts a Milestone or asks for a revision (FR-33). */
	CUSTOMER_ONLY,

	/** The handover decided on is no longer the Milestone's current one (FR-33). */
	HANDOVER_CHANGED,

	/** The Milestone has no Revision Round left (FR-34). */
	REVISION_ROUNDS_USED,

	/** The Milestone used every return of a handover its Job allows (FR-86, {@code HANDOVER_RETURN_LIMIT}). */
	HANDOVER_RETURNS_USED,

	/** A closure proposal is already open on the Job (FR-37). */
	CLOSURE_OPEN,

	/** No closure proposal is open on the Job. */
	NO_CLOSURE_OPEN,

	/** The caller has already confirmed this closure proposal. */
	CLOSURE_ANSWERED,

	/** A Code Job closes once its closing choice is spent or its deadline has passed (FR-38). */
	FINAL_MERGE_PENDING,

	/** A Change Request needs a confirmed Agreement on a Job in Agreement, Starting, or Active (FR-36). */
	NO_CONFIRMED_AGREEMENT,

	/** A Change Request is already open on the Job (FR-36). */
	CHANGE_REQUEST_OPEN,

	/** An Accepted, Cancelled, or Settled Milestone is final (FR-36). */
	MILESTONE_FINAL,

	/** The Customer approves once the Mentor added the time impact (FR-36, UX-DR57). */
	IMPACT_MISSING,

	/** A Submitted Milestone waits for the Customer's decision first (FR-36). */
	MILESTONE_SUBMITTED,

	/** The Change Request is not at that step any more. */
	CHANGE_REQUEST_NOT_AWAITING,

	/**
	 * The Change Request changes the objects of a Milestone that was funded since it was proposed. A funded Milestone
	 * keeps what it was funded for (R94), so the request can never take effect; its proposer withdraws it.
	 */
	MILESTONE_OBJECTS_FIXED,

	/** A cancellation proposal is already open on the Job (FR-40). */
	CANCELLATION_OPEN,

	/** No cancellation proposal is open on the Job (FR-40). */
	NO_CANCELLATION_OPEN,

	/** The other side confirms a cancellation; the proposer may withdraw it (FR-40). */
	CANCELLATION_PROPOSER,

	/**
	 * The answer of someone the proposal does not ask (AD-47, R56): a member who joined after it was made, or the
	 * Customer who made it. A member who left finds nothing.
	 */
	NOT_ASKED,

	/** A member answers a proposal once (AD-47, B-04). */
	PROPOSAL_ANSWERED,

	/** J10 cancels a Job without Accepted work; one with Accepted work goes through Closing (FR-40). */
	HAS_ACCEPTED_WORK,

	/** One side cancels alone only after the Agreement or Starting deadline passed (FR-40). */
	DEADLINE_NOT_PASSED,

	/** An External Access identifier the scanning rules read as a secret; it is an account, never a credential (FR-66). */
	IDENTIFIER_LOOKS_LIKE_SECRET,

	/** A Closed or Cancelled Job takes no more External Access identifiers (FR-66). */
	EXTERNAL_ACCESS_CLOSED,

	/** No Change Request waits for a top-up on the Job (FR-36, Story 14.2). */
	NO_TOP_UP,

	/**
	 * The Mentor recruits only from J4 until J8, in Agreement, Starting or Active (AD-41, Story 21.4): the Job is not in
	 * one of them.
	 */
	RECRUITMENT_UNAVAILABLE,

	/**
	 * The open slots are 1 up to the free places under the Crew cap, the cap minus the unreleased rows (R2, AD-41); the
	 * detail member {@code max} says how many.
	 */
	SLOTS_INVALID,

	/**
	 * A Crew Application finds recruitment off, the Job Post hidden, or the Job past Active (FR-81, Story 21.4): the
	 * applicant's copy is {@code reason.matching.RECRUITMENT_CLOSED}.
	 */
	RECRUITMENT_CLOSED,

	/**
	 * A Crew Application finds no free slot: the open slots taken, or the Crew at its cap (FR-81, R2); a pick finds the
	 * Crew at its cap of unreleased rows (5, or 1 with {@code features.largeCrews} off, AD-30). The detail member
	 * {@code n} is the cap.
	 */
	CREW_FULL,

	/**
	 * The Mentor's pick, or a signature, finds the person on another running Crew or locked (AD-23, AD-41, A-16): it
	 * never says which, so a Mentor never learns of a role in another Job. Replaces the Mentor-facing
	 * {@code ON_ANOTHER_CREW}.
	 */
	APPLICANT_UNAVAILABLE,

	/** The person was active on this Job's Crew before: nobody rejoins (R3, AD-41). */
	CREW_REJOIN_REFUSED,

	/**
	 * J6's guard (FR-17, FR-75, R7, Story 21.5): the Job starts only with at least one counted {@code ACTIVE} Crew row,
	 * an unlocked member who signed, for every Job Type; no Milestone 1 Payment Order is made while it fails.
	 */
	NO_SIGNED_CREW,

	/**
	 * A signature finds its pick ended: the Mentor withdrew it, the period passed, or J8 released it because the Job
	 * entered Closing (AD-41, A-04); the row stays released.
	 */
	PICK_ENDED,

	/** A member leaves a Job in Closing (FR-82, AD-41): J8 already ended their access, and nothing changes. */
	LEAVE_CLOSED,

	/**
	 * A split version breaks AD-29's rules (FR-83, X5): the parties are not exactly the split's, the percentages are not
	 * whole or do not sum to 100, the Mentor's is above the cap, or a member of the whole Milestone has 0. The detail
	 * member {@code cap} is the cap, absent when none applies.
	 */
	SPLIT_INVALID,

	/** The Mentor used every edit the rule allows after the first draft (FR-83); the detail member {@code n} is the limit. */
	SPLIT_EDIT_LIMIT,

	/** The draft deadline passed, or the default split was saved, which the Mentor cannot edit (R11, X4). */
	SPLIT_DRAFT_LATE,

	/** A Split Resolution is open: nobody edits or confirms until it ends (AD-40). */
	SPLIT_IN_RESOLUTION,

	/**
	 * The split is final, or past its confirmation due time, where the Deadline finalizes the version it has (A-09): the
	 * detail member {@code pastDue} tells them apart.
	 */
	SPLIT_FINAL,

	/** Only a party other than the Mentor confirms a split (FR-83). */
	PARTY_ONLY,

	/**
	 * A release of a Self-mentored Job's Milestone whose split would have no party: no member who counts when it applies
	 * (or who counted when a Dispute froze the Job) has a part of it, and the Customer is never one (AD-29, AD-31, R72).
	 */
	NO_SPLIT_PARTY

}
