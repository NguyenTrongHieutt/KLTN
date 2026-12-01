package vn.vibefix.dispute.internal;

/** Why {@code dispute} refused a command, as the {@code reason} of its Problem Details. */
enum DisputeReason {

	/** A Dispute is already open on the Job (FR-52). */
	DISPUTE_ALREADY_OPEN,

	/** Only the Customer or the Job's Mentor opens a Dispute (FR-52). */
	MENTOR_ONLY,

	/** A Dispute is opened on a Job in Agreement, Starting, Active, or Closing (FR-52). */
	JOB_NOT_DISPUTABLE,

	/** A member of a Self-mentored Job opens a Dispute only while a Milestone is Held (AD-47 exception 7). */
	NO_HELD_MILESTONE,

	/**
	 * In a Self-mentored Job only the Customer or a member of the Crew side opens a Dispute: a member who counts and
	 * would be a split party of a Held Milestone, or any member who counts when none would be (AD-47 exception 7, R72).
	 */
	ACTIVE_MEMBER_ONLY,

	/** Only the Administrator who took the Dispute decides it (FR-54, AD-20). */
	NOT_ASSIGNED,

	/** The release and refund amounts sum to the releasable amount (FR-54). */
	AMOUNTS_MISMATCH,

	/** "Tiếp tục" needs a Planned Milestone left (FR-54). */
	NOTHING_TO_CONTINUE,

	/** The Dispute has a decision already; decisions are final (FR-54). */
	ALREADY_DECIDED,

	/** Only a failed execution is retried (AD-31). */
	NOT_FAILED,

	/** The Crew member already has a Team Issue on the Job that has not ended (FR-79, AD-40). */
	TEAM_ISSUE_OPEN,

	/** One Team Issue per Rating, ended or not (FR-79, AD-40). */
	TEAM_ISSUE_ALREADY_RAISED,

	/** A Rating is contested within 14 days of becoming visible (FR-79). */
	TEAM_ISSUE_WINDOW_CLOSED,

	/** The Mentor answers a Team Issue once and cannot revise it (AD-40). */
	ALREADY_ANSWERED,

	/** The answer comes before the answer period's due time (AD-40). */
	ANSWER_PERIOD_ENDED,

	/** "Chấp nhận" and "Nhờ quản trị viên xem xét" are chosen in the escalation period, before its due time (AD-40). */
	ESCALATION_PERIOD_NOT_OPEN,

	/** "Chấp nhận" needs the Mentor's answer (AD-40). */
	NO_ANSWER,

	/** Only the side that did not open the Dispute sends a statement; either side of a System one (FR-52). */
	NOT_THE_OTHER_SIDE,

	/** Each side sends one statement (FR-52). */
	STATEMENT_ALREADY_SENT,

	/** The decision waits for the statement or the end of its period (FR-52). */
	STATEMENT_PERIOD_OPEN,

	/**
	 * The drafter adds a statement; only the parties who do not draft ask for a Split Resolution (FR-84, AD-40): the
	 * Mentor, and the Customer of a Self-mentored Job, cannot.
	 */
	PARTY_ONLY,

	/**
	 * A decision that releases money on a Self-mentored Job's Milestone whose split would have no party, because no
	 * member who counted at the freeze has a part of it: the decision can only refund (FR-54, AD-29, AD-31, R72).
	 */
	NO_SPLIT_PARTY,

	/** A party raises one Split Resolution per Milestone (FR-84, AD-40). */
	SPLIT_RESOLUTION_USED,

	/** A Split Resolution is open on the Milestone: the other parties add a statement to it (FR-84, AD-40). */
	SPLIT_IN_RESOLUTION,

	/** The split is final, or past its due time and being finalized (FR-84, AD-29, A-09). */
	SPLIT_FINAL,

	/** Each party other than the raiser adds one statement (FR-84, AD-40). */
	SPLIT_STATEMENT_USED,

	/** The Split Resolution was withdrawn or decided (FR-84, AD-40). */
	SPLIT_RESOLUTION_ENDED,

	/** The Administrator shares a person-link signal with an account in the case; never says which (AD-19, A-17). */
	CONFLICT_OF_INTEREST

}
