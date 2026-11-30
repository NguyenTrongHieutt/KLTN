package vn.vibefix.notification;

/**
 * Who a notification type or to-do key may reach (AD-20, EXPERIENCE.md Notification Inventory).
 * Job-scoped classes need the Job and are confirmed by the module that knows the Job's people
 * ({@link RecipientLookup}); {@link #SPLIT_PARTY} also needs the Milestone whose split it names;
 * {@link #SUBJECT} needs the record the recipient is the subject of, and the sending module vouches
 * for it; {@link #ADMIN} is confirmed by {@code identity}.
 */
public enum Audience {

	/** The Customer of the Job. */
	CUSTOMER(true, false),

	/** The Mentor of the Job. */
	MENTOR(true, false),

	/** A picked Crew member who has not signed yet (AD-41, UX-DR112). */
	CREW_ASSIGNED(true, false),

	/** A Crew member during the Job. */
	CREW_ACTIVE(true, false),

	/** Anyone who was ever an active Crew member: post-Job types. */
	CREW_EVER_ACTIVE(true, false),

	/**
	 * A party other than the Mentor of one Milestone's split (AD-20, UX-DR112, A-11), a member who left included. The
	 * split's Mentor is reached as {@link #MENTOR} with the Milestone named. Never the Customer.
	 */
	SPLIT_PARTY(true, true),

	/**
	 * A member of the Crew side of a Self-mentored Job's Dispute (AD-47 exception 7, B-08), in any Crew state: the side
	 * is fixed and stored when the Dispute opens. It needs the Dispute, given as the request's subject record, and
	 * {@code dispute} confirms it from the stored side ({@link RecipientLookup#holdsOnRecord}).
	 */
	DISPUTE_SIDE(false, false),

	/** A named invitee, requester, applicant, reporter, or account owner. */
	SUBJECT(false, false),

	/** Every Administrator. */
	ADMIN(false, false);

	private final boolean jobScoped;

	private final boolean milestoneScoped;

	Audience(boolean jobScoped, boolean milestoneScoped) {
		this.jobScoped = jobScoped;
		this.milestoneScoped = milestoneScoped;
	}

	public boolean jobScoped() {
		return this.jobScoped;
	}

	/** Whether a recipient of this class needs the Milestone too ({@link #SPLIT_PARTY}). */
	public boolean milestoneScoped() {
		return this.milestoneScoped;
	}

}
