package vn.vibefix.notification.internal;

import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Component;

import vn.vibefix.notification.Audience;
import vn.vibefix.notification.Channel;
import vn.vibefix.notification.EmailClass;
import vn.vibefix.notification.NotificationCatalog;
import vn.vibefix.notification.NotificationType;
import vn.vibefix.notification.TodoType;

/**
 * The application's type registry (AD-27, AD-20), mirroring EXPERIENCE.md's Notification Inventory
 * and To-do Items: each story adds the types and to-do keys its module sends, with their texts in
 * {@code vi.json} and their email templates ({@code NotificationCatalogTest} checks both).
 */
@Component
class NotificationTypes implements NotificationCatalog {

	/**
	 * Link GitHub (UX-DR89, UX-DR112). Retired by Story 26.1 (R78): nothing opens it any more, and V202612061000 closed
	 * the open ones; the type stays for the closed rows until the purge removes them, and a link still closes one.
	 */
	static final TodoType IDENTITY_LINK_GITHUB = new TodoType("identity.link_github", Set.of(Audience.SUBJECT), 1,
			Set.of());

	/** An unverified Student; opened at sign-up as a Student or when verification expires (FR-5). */
	/** The Customer's Job has open Applications to choose from (FR-15, UX-DR15). */
	static final TodoType MATCHING_CHOOSE_ASSIGNEE = new TodoType("matching.choose_assignee", Set.of(Audience.CUSTOMER),
			1, Set.of("n"));

	/** The selected Mentor signs the NDA within the FR-15 period (UX-DR15). */
	static final TodoType MATCHING_SIGN_NDA = new TodoType("matching.sign_nda", Set.of(Audience.MENTOR), 2, Set.of("job"));

	/** Re-confirm a renamed or transferred Source Repository (FR-20): the Customer. */
	static final TodoType REPO_RECONFIRM_SOURCE = new TodoType("repo.reconfirm_source", Set.of(Audience.CUSTOMER), 2,
			Set.of("job"));

	/**
	 * J7's self-confirmation (R4, UX-DR118, Story 23.6b): once the Source App and {@code vibefix.yml} check passed, and
	 * again when the head moved after a confirmation, the Customer confirms the default branch's head is clean (N-32),
	 * by the FR-40 Starting stall; it closes on the confirmation, a block, or the Job leaving Starting.
	 */
	static final TodoType REPO_CONFIRM_SOURCE_CLEAN = new TodoType("repo.confirm_source_clean", Set.of(Audience.CUSTOMER),
			2, Set.of("job"));

	/**
	 * After registration, a check finds the Source App uninstalled or no longer on exactly the Source Repository (R2,
	 * R7, Story 23.5c): the Product's owner, until a check finds it ready. The CUSTOMER audience in a Job is Story 23.6's.
	 */
	static final TodoType PRODUCT_INSTALL_SOURCE_APP = new TodoType("product.install_source_app", Set.of(Audience.SUBJECT),
			2, Set.of("repo"));

	/**
	 * After registration, a check finds {@code vibefix.yml} missing or different, or the version the Customer added
	 * nears its end date, which is then its deadline (R3, R12, Story 23.5c): the Product's owner, until "Kiểm tra"
	 * matches a published version.
	 */
	static final TodoType PRODUCT_ADD_WORKFLOW = new TodoType("product.add_workflow", Set.of(Audience.SUBJECT), 2,
			Set.of("repo"));

	/** FR-66: one per External Access item when the Job ends; ticked when the Customer removed it. */
	static final TodoType REPO_REVOCATION_ITEM = new TodoType("repo.revocation_item", Set.of(Audience.CUSTOMER), 3,
			Set.of("system"));

	/** FR-66, R15, Story 21.6: one per confirmed External Access item when a member leaves; ticked when the Customer removed it. */
	static final TodoType REPO_REVOCATION_ITEM_MEMBER = new TodoType("repo.revocation_item_member", Set.of(Audience.CUSTOMER),
			3, Set.of("system", "login"));

	/** FR-52, Story 15.1: the other side's statement, until it is sent or its period ends. */
	static final TodoType DISPUTE_SUBMIT_STATEMENT = new TodoType("dispute.submit_statement",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.DISPUTE_SIDE), 2, Set.of());

	/** FR-83: the Mentor drafts the split of a release with Crew parties, until it is sent or the default applies. */
	static final TodoType JOB_DRAFT_SPLIT = new TodoType("job.draft_split", Set.of(Audience.MENTOR), 1, Set.of("n", "job"));

	/** FR-83: each party who has not confirmed, leavers included, until the split is final. */
	static final TodoType JOB_CONFIRM_SPLIT = new TodoType("job.confirm_split", Set.of(Audience.SPLIT_PARTY), 1,
			Set.of("n", "job"));

	/** FR-36, Story 14.2: a raised Held price waits for the Customer's top-up. */
	static final TodoType PAYMENT_FUND_TOP_UP = new TodoType("payment.fund_top_up", Set.of(Audience.CUSTOMER), 2,
			Set.of("amount"));

	/** FR-79, AD-40: the raiser accepts the answer or asks an Administrator, until the escalation period ends. */
	static final TodoType DISPUTE_DECIDE_TEAM_ISSUE_ANSWER = new TodoType("dispute.decide_team_issue_answer",
			Set.of(Audience.CREW_EVER_ACTIVE), 2, Set.of());

	/** FR-79, AD-40: a Team Issue waits for the Mentor's answer until the answer period ends. */
	static final TodoType DISPUTE_ANSWER_TEAM_ISSUE = new TodoType("dispute.answer_team_issue", Set.of(Audience.MENTOR), 1,
			Set.of("name"));

	/**
	 * The closing choice (FR-37, FR-38, D10, UX-DR118, Story 23.10a): from J8 the Customer picks how to receive the
	 * code -- the Final Merge, or "Tôi đã tự tải / clone từ GitHub" -- by the deadline J8 sets, which the to-do
	 * carries. Tier 1, because that deadline decides by itself. It replaces {@code repo.authorize_final_merge}:
	 * nothing is authorized any more, so the text names the Job instead of "công việc".
	 */
	static final TodoType REPO_RECEIVE_CODE = new TodoType("repo.receive_code", Set.of(Audience.CUSTOMER), 1,
			Set.of("job"));

	/**
	 * Fetch the code before the repositories go (FR-21, D10, UX-DR118, Story 23.10b): opened when a Job ends with
	 * its handover work still only in the Intermediary Repository -- the closing choice's deadline passed, or the Job
	 * was Cancelled at J10 -- and carrying the deletion date, which is also its deadline. Tier 1, because that
	 * deadline decides by itself: after it there is nothing left to fetch. It closes on the code receipt.
	 */
	static final TodoType REPO_DOWNLOAD_BEFORE_DELETION = new TodoType("repo.download_before_deletion",
			Set.of(Audience.CUSTOMER), 1, Set.of("job", "date"));

	/** Accept the Working Repository's invitation on GitHub (AD-11), due at its expiry. */
	static final TodoType REPO_ACCEPT_GITHUB_INVITATION = new TodoType("repo.accept_github_invitation",
			Set.of(Audience.MENTOR, Audience.CREW_ACTIVE), 2, Set.of("job"));

	/**
	 * The Customer's read invitation to the Intermediary Repository (R5, UX-DR118, Story 23.7): due at its expiry, never
	 * blocking; it closes on acceptance or when the grant ends. EXPERIENCE.md gives the Customer another tier and text
	 * than {@code repo.accept_github_invitation}, so it is a key of its own.
	 */
	static final TodoType REPO_ACCEPT_INTERMEDIARY_INVITATION = new TodoType("repo.accept_intermediary_invitation",
			Set.of(Audience.CUSTOMER), 3, Set.of("job"));

	/** J4 started the Agreement draft (FR-16): the Mentor, due at the Agreement deadline. */
	static final TodoType JOB_DRAFT_AGREEMENT = new TodoType("job.draft_agreement", Set.of(Audience.MENTOR), 2,
			Set.of("job"));

	/** The Mentor shared a draft (FR-16): the Customer reviews it, due at the Agreement deadline. */
	static final TodoType JOB_REVIEW_AGREEMENT = new TodoType("job.review_agreement", Set.of(Audience.CUSTOMER), 1,
			Set.of("job"));

	/** The Customer asked for changes (FR-16): until the Mentor shares a new draft. */
	static final TodoType JOB_REVISE_AGREEMENT = new TodoType("job.revise_agreement", Set.of(Audience.MENTOR), 2, Set.of("job"));

	/** The Customer approved the draft (FR-17): until the Mentor confirms it. */
	static final TodoType JOB_CONFIRM_AGREEMENT_MENTOR = new TodoType("job.confirm_agreement_mentor", Set.of(Audience.MENTOR), 2,
			Set.of("job"));

	/**
	 * The Agreement confirmed with at least one signed Crew member (Milestone 1; R7) or the previous Milestone accepted:
	 * the Customer pays (FR-41).
	 */
	static final TodoType PAYMENT_FUND_MILESTONE = new TodoType("payment.fund_milestone", Set.of(Audience.CUSTOMER), 2,
			Set.of("n", "amount"));

	/**
	 * The picked person signs the NDA and the commitment on MEN-3 (FR-81, UX-DR112, Story 21.5), due at the end of the
	 * 3-day signature period, until they sign or decline, the pick is withdrawn or ends, or the period passes.
	 */
	static final TodoType MATCHING_SIGN_COMMITMENT = new TodoType("matching.sign_commitment", Set.of(Audience.CREW_ASSIGNED),
			1, Set.of("job"));

	/**
	 * J4 (UX-DR112, Story 21.4): the Mentor opens Crew recruitment on JOB-9, due at the Agreement deadline, until it is
	 * on or a member has signed; it replaces the retired Team-based picker's to-do. A lock that empties the Crew
	 * before the Agreement is confirmed opens it again (R7, Story 21.5).
	 */
	static final TodoType MATCHING_OPEN_CREW_RECRUITMENT = new TodoType("matching.open_crew_recruitment",
			Set.of(Audience.MENTOR), 2, Set.of("job"));

	/** Crew Applications wait for the Mentor (UX-DR112, Story 21.4): tier 2 while no member has signed, else 3. */
	static final TodoType MATCHING_REVIEW_CREW_APPLICATIONS = new TodoType("matching.review_crew_applications",
			Set.of(Audience.MENTOR), 2, Set.of("n", "job"));

	/** A Customer invited this Mentor to apply (FR-14): until they apply or the Job leaves Open. */
	static final TodoType MATCHING_ANSWER_INVITATION_TO_APPLY = new TodoType("matching.answer_invitation_to_apply",
			Set.of(Audience.SUBJECT), 3, Set.of("job"));

	/** The school email code (FR-5): email only, to the address being verified, ahead of reminders (AD-34). */
	static final NotificationType SCHOOL_EMAIL_CODE = new NotificationType("identity.school_email_code",
			Set.of(Audience.SUBJECT), Channel.EMAIL_ONLY, EmailClass.ONE_TIME_CODE, "mail", Set.of("code"));

	/** 14 days before a Student's verification expires (FR-5, UX-DR16): a reminder, with the last valid day. */
	static final NotificationType VERIFICATION_EXPIRING = new NotificationType("identity.verification_expiring",
			Set.of(Audience.SUBJECT), Channel.IN_APP_AND_EMAIL, EmailClass.REMINDER, "info", Set.of("date"));

	/** A Student's verification expired on 30 September (FR-5): they renew to be picked for Crews again. */
	static final NotificationType VERIFICATION_EXPIRED = new NotificationType("identity.verification_expired",
			Set.of(Audience.SUBJECT), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of());

	/** 5 failed Administrator sign-ins locked an Administrator's email (AD-34): every other Administrator. */
	static final NotificationType ADMIN_SIGN_IN_LOCKED = new NotificationType("identity.admin_sign_in_locked",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("email"));

	/** An Administrator account was created (FR-2, SG-10): every Administrator, on ADM-1 and by email. */
	static final NotificationType ADMINISTRATOR_CREATED = new NotificationType("identity.administrator_created",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("email"));

	/** The new Administrator's enrolment link (FR-2): email only, to the new account's address. */
	static final NotificationType ADMINISTRATOR_ENROLMENT = new NotificationType("identity.administrator_enrolment",
			Set.of(Audience.SUBJECT), Channel.EMAIL_ONLY, EmailClass.TRANSACTIONAL, "mail", Set.of("by"));

	/** An Administrator locked the account with a reason (FR-59): email only, since its sessions are gone. */
	static final NotificationType ACCOUNT_LOCKED = new NotificationType("identity.account_locked",
			Set.of(Audience.SUBJECT), Channel.EMAIL_ONLY, EmailClass.TRANSACTIONAL, "alert", Set.of("reason"));

	/** A platform repository's event by someone neither the System nor granted there (FR-19, AD-12): every Administrator. */
	static final NotificationType GITHUB_UNEXPECTED_ACTOR = new NotificationType("github.unexpected_actor",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("login", "repository"));

	/** The operator account was used on GitHub (FR-19, SM-2): every Administrator. */
	static final NotificationType GITHUB_OPERATOR_ACCOUNT_USED = new NotificationType("github.operator_account_used",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("login", "repository"));

	/** The sweep found the platform organization unlike what vibefix expects (AD-12): every Administrator, daily. */
	static final NotificationType GITHUB_PLATFORM_DRIFT = new NotificationType("github.platform_drift", Set.of(Audience.ADMIN),
			Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("differences"));

	/**
	 * The Actions token exchange refused a verified ID token with its reason (AD-44, UX-DR118, Story 23.4): every
	 * Administrator, once per correlation and reason, with the correlation's ID for the Audit Log.
	 */
	static final NotificationType GITHUB_EXCHANGE_REFUSED = new NotificationType("github.exchange_refused",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("operation", "reason", "correlation"));

	/**
	 * A restart left an exchanged token unrevoked; GitHub expires it within the hour (AD-44, Story 23.4): every
	 * Administrator, once per correlation, with its ID for the Audit Log.
	 */
	static final NotificationType GITHUB_EXCHANGE_REVOKE_UNKNOWN = new NotificationType("github.exchange_revoke_unknown",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("operation", "correlation"));

	/**
	 * A handover copy run on the runner failed, timed out, was refused a token, or reported no readable path list
	 * (AD-46, FR-64, R30, Story 23.8b): every Administrator, once per copy, with the run's page on GitHub, which
	 * nobody else is ever given, or its correlation when GitHub showed no run.
	 */
	static final NotificationType GITHUB_RUNNER_RUN_FAILED = new NotificationType("github.runner_run_failed",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("job", "n", "run", "reason"));

	/**
	 * The runner's GitHub Actions minutes this month passed their alert share (AD-46, D1, R30, Story 23.8b): every
	 * Administrator, once a month.
	 */
	static final NotificationType GITHUB_RUNNER_MINUTES_80 = new NotificationType("github.runner_minutes_80",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("used", "budget"));

	/** The Source Repository changed during the Job (FR-20): the Customer and the Mentor, once per change. */
	static final NotificationType REPO_DRIFT_DETECTED = new NotificationType("repo.drift_detected",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("job"));

	/**
	 * A check finds the Source App missing or not on exactly the Source Repository, or {@code vibefix.yml} missing or
	 * different, or the version the Customer added nears its end date (R12, UX-DR118, Story 23.5c): the Product's
	 * owner, once per change of status or per (Product, version), with what failed. Sent by {@code product} under
	 * EXPERIENCE.md's key; the CUSTOMER audience in a Job is Story 23.6's.
	 */
	static final NotificationType REPO_WORKFLOW_CHECK_FAILED = new NotificationType("repo.workflow_check_failed",
			Set.of(Audience.SUBJECT), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("repo", "problem"));

	/** An Open Job Post's selection period lapsed and it returned to Draft (FR-9): the Customer. */
	static final NotificationType JOB_POST_LAPSED = new NotificationType("job.job_post_lapsed",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/** The first Application to the Customer's Job Post (FR-13). */
	static final NotificationType MATCHING_APPLICATION_RECEIVED = new NotificationType("matching.application_received",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "users", Set.of("job"));

	/** A locked Mentor's Application was withdrawn by the System (FR-13, AD-19). */
	static final NotificationType MATCHING_APPLICATION_AUTO_WITHDRAWN = new NotificationType(
			"matching.application_auto_withdrawn", Set.of(Audience.CUSTOMER), Channel.IN_APP, EmailClass.TRANSACTIONAL,
			"alert", Set.of("mentor", "job"));

	/** The bidder withdrew their bid (FR-13, Story 21.2): the Job's Customer, in-app. */
	static final NotificationType MATCHING_APPLICATION_WITHDRAWN = new NotificationType("matching.application_withdrawn",
			Set.of(Audience.CUSTOMER), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info", Set.of("mentor", "job"));

	/** An Application refused for a shared person-link signal (FR-13, AD-19): every Administrator. */
	static final NotificationType MATCHING_CONFLICT_OF_INTEREST_REFUSED = new NotificationType(
			"matching.conflict_of_interest_refused", Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "alert", Set.of());

	/** A Crew Application arrived (FR-81, Story 21.4): the Job's Mentor. */
	static final NotificationType MATCHING_CREW_APPLICATION_RECEIVED = new NotificationType(
			"matching.crew_application_received", Set.of(Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL,
			"users", Set.of("name", "job"));

	/** The Mentor did not pick this applicant ("Không chọn", FR-81): no reason given. */
	static final NotificationType MATCHING_CREW_APPLICATION_DECLINED = new NotificationType(
			"matching.crew_application_declined", Set.of(Audience.SUBJECT), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info",
			Set.of("job"));

	/**
	 * A Crew Application lapsed (R6, A-04): its days ran out, or recruitment closed (the Mentor, J8 or J10); the title
	 * names which ({@code cause}, worded by the SPA).
	 */
	static final NotificationType MATCHING_CREW_APPLICATION_LAPSED = new NotificationType("matching.crew_application_lapsed",
			Set.of(Audience.SUBJECT), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info", Set.of("job", "cause"));

	/** A locked applicant's pending Crew Application was withdrawn by the System (AD-19): the Mentor, never why. */
	static final NotificationType MATCHING_CREW_APPLICATION_AUTO_WITHDRAWN = new NotificationType(
			"matching.crew_application_auto_withdrawn", Set.of(Audience.MENTOR), Channel.IN_APP, EmailClass.TRANSACTIONAL,
			"alert", Set.of("name", "job"));

	/** The Mentor picked this applicant (FR-81, Story 21.5): they sign the commitment by {@code date}. */
	static final NotificationType MATCHING_CREW_APPLICATION_PICKED = new NotificationType(
			"matching.crew_application_picked", Set.of(Audience.CREW_ASSIGNED), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "users", Set.of("mentor", "job", "date"));

	/** The Mentor withdrew the pick before it was signed (R4, Story 21.5): the person, who is free again. */
	static final NotificationType MATCHING_CREW_PICK_WITHDRAWN = new NotificationType("matching.crew_pick_withdrawn",
			Set.of(Audience.SUBJECT), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/** J8 or J10 ended a pick not yet signed (AD-41, A-04, Story 21.5): the person. */
	static final NotificationType MATCHING_CREW_PICK_ENDED = new NotificationType("matching.crew_pick_ended",
			Set.of(Audience.SUBJECT), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/** The picked person declined ("Từ chối", R4, Story 21.5): the Mentor picks someone else. */
	static final NotificationType MATCHING_COMMITMENT_DECLINED = new NotificationType("matching.commitment_declined",
			Set.of(Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("name", "job"));

	/** The 3-day signature period passed without a signature (AD-7, R4, Story 21.5): the Mentor and the person. */
	static final NotificationType MATCHING_COMMITMENT_LAPSED = new NotificationType("matching.commitment_lapsed",
			Set.of(Audience.MENTOR, Audience.SUBJECT), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("name", "job"));

	/** J3 chose this Mentor (FR-15). */
	static final NotificationType JOB_ASSIGNEE_SELECTED = new NotificationType("job.assignee_selected",
			Set.of(Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "check", Set.of("job"));

	/** J3 chose another Mentor: this Application waits (FR-15). */
	static final NotificationType MATCHING_APPLICATIONS_ON_HOLD = new NotificationType("matching.applications_on_hold",
			Set.of(Audience.SUBJECT), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/** J5 by the selected Mentor's decline (FR-15): the Customer. */
	static final NotificationType JOB_SELECTION_DECLINED = new NotificationType("job.selection_declined",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("mentor"));

	/** J4: the Applications on hold close (FR-15). */
	static final NotificationType MATCHING_APPLICATIONS_CLOSED = new NotificationType("matching.applications_closed",
			Set.of(Audience.SUBJECT), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/** J5: the Applications on hold are considered again (FR-15). */
	static final NotificationType MATCHING_APPLICATIONS_REOPENED = new NotificationType("matching.applications_reopened",
			Set.of(Audience.SUBJECT), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/** The FR-15 signature period passed without a signature: the Customer may choose again. */
	static final NotificationType MATCHING_NDA_OVERDUE = new NotificationType("matching.nda_overdue",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("job"));

	/** A Customer invited this Mentor to apply to their Job Post (FR-14, UX-DR16). */
	static final NotificationType MATCHING_INVITED_TO_APPLY = new NotificationType("matching.invited_to_apply",
			Set.of(Audience.SUBJECT), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "mail", Set.of("job"));

	/** J12: the Customer switched the Job to self-mentored, so this open Invitation to Apply lapsed (FR-85, UX-DR121). */
	static final NotificationType JOB_SWITCHED_TO_SELF_MENTORED = new NotificationType("job.switched_to_self_mentored",
			Set.of(Audience.SUBJECT), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/** J12: a bid that raced the switch to self-mentored was withdrawn (FR-85, B-18): its bidder. */
	static final NotificationType MATCHING_APPLICATION_JOB_SELF_MENTORED = new NotificationType(
			"matching.application_job_self_mentored", Set.of(Audience.SUBJECT), Channel.IN_APP, EmailClass.TRANSACTIONAL,
			"info", Set.of("job"));

	/** The Mentor shared an Agreement draft (FR-16): the Customer. */
	static final NotificationType JOB_AGREEMENT_DRAFT_READY = new NotificationType("job.agreement_draft_ready",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/** The Customer asked for changes on the shared draft (FR-16). */
	static final NotificationType JOB_AGREEMENT_CHANGES_REQUESTED = new NotificationType("job.agreement_changes_requested",
			Set.of(Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/** The Customer approved; the Mentor confirms, with no Crew to wait for (FR-17, Story 21.5). */
	static final NotificationType JOB_AGREEMENT_AWAITING_CONFIRMATION = new NotificationType(
			"job.agreement_awaiting_confirmation", Set.of(Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL,
			"check", Set.of("job"));

	/** The Agreement version 1 took effect (FR-17): it lists the Crew's GitHub usernames. */
	static final NotificationType JOB_AGREEMENT_CONFIRMED = new NotificationType("job.agreement_confirmed",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL,
			"check", Set.of("job", "crew"));

	/** A Milestone waits for the Customer's payment (FR-41): with the Agreement confirmed and a member signed, Milestone 1 (R7). */
	static final NotificationType JOB_MILESTONE_AWAITING_FUNDING = new NotificationType("job.milestone_awaiting_funding",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("job", "n", "amount"));

	/** An External Operation failed after its last attempt (AD-6): every Administrator, from ADM-7. */
	static final NotificationType OPERATIONS_OPERATION_FAILED = new NotificationType("operations.operation_failed",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of());

	/** An email operation failed: in-app only, so one failing SMTP server cannot loop on its own alert. */
	static final NotificationType OPERATIONS_EMAIL_OPERATION_FAILED = new NotificationType(
			"operations.email_operation_failed", Set.of(Audience.ADMIN), Channel.IN_APP, EmailClass.TRANSACTIONAL, "alert",
			Set.of());

	/** Event publications stalled after their last attempt (AD-9): every Administrator, from ADM-7. */
	static final NotificationType OPERATIONS_EVENT_PUBLICATION_STALLED = new NotificationType(
			"operations.event_publication_stalled", Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "alert", Set.of("n"));

	/** A busy marker held past its operation's budget plus an hour (AD-28): every Administrator, once per marker. */
	static final NotificationType OPERATIONS_BUSY_MARKER_STUCK = new NotificationType("operations.busy_marker_stuck",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("job", "operation"));

	/**
	 * Two days before the closing-choice deadline, while the Customer has picked neither way of receiving the code
	 * (AD-7, FR-37, FR-38, D10, Story 23.10a): the Customer. EXPERIENCE.md's Notification Inventory has no key for
	 * this reminder, which AD-7 and the PRD both ask for, so it follows the retired Merge App reminder's shape under
	 * the choice's own name.
	 */
	static final NotificationType REPO_RECEIVE_CODE_REMINDER = new NotificationType("repo.receive_code_reminder",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("job", "date"));

	/**
	 * The Final Merge run pushed {@code vibefix/final-…} and vibefix read it back (FR-37, FR-48, R1, Story 23.9a): the
	 * Customer and the Mentor. The Customer merges that branch themselves on GitHub.
	 */
	static final NotificationType REPO_FINAL_BRANCH_READY = new NotificationType("repo.final_branch_ready",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "check",
			Set.of("job", "branch"));

	/**
	 * The same for a repository linked at the closing choice (R96, Story 26.8 Tier 2): the branch has no history in
	 * common with the repository, so GitHub offers no pull request from it. The notice names the repository and sends
	 * nobody to a compare page.
	 */
	static final NotificationType REPO_FINAL_BRANCH_COPIED = new NotificationType("repo.final_branch_copied",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "check",
			Set.of("job", "branch", "repo"));

	/**
	 * The Final Merge of a Job that ended before Story 23.9a, when vibefix still merged into the Source Repository
	 * itself (FR-37): nothing sends it any more, and the type stays so the rows already in the inbox still read.
	 */
	static final NotificationType REPO_FINAL_MERGE_COMPLETED = new NotificationType("repo.final_merge_completed",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "check",
			Set.of("job"));

	/** J8 or J10 on a Job with External Access (FR-66): the Customer. */
	static final NotificationType REPO_REVOCATION_CHECKLIST_PENDING = new NotificationType(
			"repo.revocation_checklist_pending", Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL,
			"alert", Set.of("job"));

	/** Day 1 and day 7 while items stay unticked (FR-66): the Customer. */
	static final NotificationType REPO_REVOCATION_CHECKLIST_REMINDER = new NotificationType(
			"repo.revocation_checklist_reminder", Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.REMINDER,
			"info", Set.of("job", "n"));

	/**
	 * The closing choice's deadline passed with neither path taken (FR-38, D10, UX-DR118, Story 23.10b): the Job
	 * ended and nothing says the Customer has the code, so they are told, with the date their Intermediary
	 * Repository is deleted. The Customer alone; the Mentor reads one line on JOB-1 and nothing by email.
	 */
	static final NotificationType REPO_CODE_RECEIPT_UNCONFIRMED = new NotificationType("repo.code_receipt_unconfirmed",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("job", "date"));

	/**
	 * The days before the repositories are deleted, while no code receipt is recorded and no Final Merge branch was
	 * read back (FR-21, SG-26, D10, UX-DR118, Story 23.10b): the Customer, once per lead time.
	 */
	static final NotificationType REPO_DOWNLOAD_REMINDER = new NotificationType("repo.download_reminder",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.REMINDER, "info", Set.of("job", "date"));

	/** A GitHub App's registration or webhook differs from AD-10 (SG-18): every Administrator, once a day per App. */
	static final NotificationType GITHUB_APP_CONFIGURATION_DRIFT = new NotificationType("github.app_configuration_drift",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("app", "differences"));

	/** J7 of a Code Job (FR-18): every grant was read back as write. */
	static final NotificationType JOB_JOB_STARTED = new NotificationType("job.job_started",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL,
			"check", Set.of("job"));

	/** An invitation to the Working Repository was sent or renewed (AD-11): the Mentor or a Crew member. */
	static final NotificationType REPO_GITHUB_INVITATION_SENT = new NotificationType("repo.github_invitation_sent",
			Set.of(Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info",
			Set.of("job"));

	/**
	 * The Customer's read invitation to the Intermediary Repository was sent or renewed (R5, UX-DR118, Story 23.7): the
	 * team's title, and a body saying the invitation gives read access, is not required, and that reviewing on vibefix
	 * works without it; the email links GitHub's security settings.
	 */
	static final NotificationType REPO_INTERMEDIARY_INVITATION_SENT = new NotificationType("repo.intermediary_invitation_sent",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/**
	 * The read wording of {@link #REPO_GITHUB_INVITATION_SENT} (R6, Story 23.11b): the Mentor's or a Crew member's
	 * invitation to an Assessment Job's one private copy, which gives read for good on a Job that is already running --
	 * so the text names that copy, and nothing in it says that write and the start follow the acceptance.
	 */
	static final NotificationType REPO_READ_INVITATION_SENT = new NotificationType("repo.read_invitation_sent",
			Set.of(Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info",
			Set.of("job"));

	/** An accepted collaborator without GitHub two-factor authentication (FR-18): that person. */
	static final NotificationType REPO_TWO_FACTOR_REQUIRED = new NotificationType("repo.two_factor_required",
			Set.of(Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("job"));

	/**
	 * The read wording of {@link #REPO_TWO_FACTOR_REQUIRED} (R6, Story 23.11b): the same person, on a grant that only
	 * ever reads -- an Assessment Job's one private copy -- so the text is about reading that copy and never promises
	 * write. The Customer's read is audited only, as before (R5).
	 */
	static final NotificationType REPO_TWO_FACTOR_REQUIRED_READ = new NotificationType("repo.two_factor_required_read",
			Set.of(Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("job"));

	/** An invitation answered 204: the person is an organization member (AD-11): every Administrator. */
	static final NotificationType REPO_MEMBER_DRIFT = new NotificationType("repo.member_drift", Set.of(Audience.ADMIN),
			Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("login", "job"));

	/** A Crew change member's invitation was renewed 3 times (FR-75): the Mentor, and every Administrator. */
	static final NotificationType REPO_INVITATION_RENEWALS_EXHAUSTED = new NotificationType(
			"repo.invitation_renewals_exhausted", Set.of(Audience.MENTOR, Audience.ADMIN), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "alert", Set.of("login", "job"));

	/** A grant read back as revoked (FR-21): the Mentor or the Crew member, removed ones included. */
	static final NotificationType REPO_ACCESS_REVOKED = new NotificationType("repo.access_revoked",
			Set.of(Audience.MENTOR, Audience.CREW_EVER_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info",
			Set.of("job"));

	/** A revocation still retrying 15 minutes after its trigger (FR-21): every Administrator. */
	static final NotificationType OPERATIONS_REVOCATION_DELAYED = new NotificationType("operations.revocation_delayed",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("login", "job"));

	/**
	 * J7 waits for the Customer's self-confirmation of the head (R4, UX-DR118, Story 23.6b): once the Source App and
	 * {@code vibefix.yml} check passed, and again for a new head when the head moved after a confirmation. The body names
	 * the head's short SHA and says vibefix scans no code.
	 */
	static final NotificationType REPO_SELF_CONFIRMATION_DUE = new NotificationType("repo.self_confirmation_due",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("job", "sha"));

	/**
	 * A Code Job's Setup stopped on something the Customer can fix, or its copy run on the Customer's GitHub Actions
	 * could not finish (FR-18, Story 23.6b): the Customer, and the Mentor to know.
	 */
	static final NotificationType REPO_JOB_START_BLOCKED = new NotificationType("repo.job_start_blocked",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("job", "reason"));

	/** Today's email budget crossed its alert share (AD-34): every Administrator, once a day. */
	static final NotificationType NOTIFICATION_EMAIL_BUDGET_80 = new NotificationType("notification.email_budget_80",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("sent", "budget"));

	/** The IPN recorded a payment (FR-41): the receipt, with N-13's line in its email. */
	static final NotificationType PAYMENT_PAYMENT_RECEIVED = new NotificationType("payment.payment_received",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "check", Set.of("job", "amount", "n"));

	/** The IPN reported a failure, or the order expired (AD-14). */
	static final NotificationType PAYMENT_PAYMENT_FAILED = new NotificationType("payment.payment_failed",
			Set.of(Audience.CUSTOMER), Channel.IN_APP, EmailClass.TRANSACTIONAL, "alert", Set.of("job", "n"));

	/** Money that could not apply is being refunded through VNPay (FR-43, AD-15): the Customer's one notice. */
	static final NotificationType PAYMENT_REFUND_REQUESTED = new NotificationType("payment.refund_requested",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("amount", "job"));

	/** The same, recorded on vibefix only by the fallback gateway ("Hoàn tiền mô phỏng"). */
	static final NotificationType PAYMENT_SIMULATED_REFUND_REQUESTED = new NotificationType(
			"payment.simulated_refund_requested", Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL,
			"info", Set.of("amount", "job"));

	/** The gateway confirmed the refund after a first answer that did not (FR-43). */
	static final NotificationType PAYMENT_REFUND_CONFIRMED = new NotificationType("payment.refund_confirmed",
			Set.of(Audience.CUSTOMER), Channel.IN_APP, EmailClass.TRANSACTIONAL, "check", Set.of("amount", "job"));

	/** An IPN named no known order (AD-14): every Administrator. */
	static final NotificationType PAYMENT_UNKNOWN_PAYMENT = new NotificationType("payment.unknown_payment",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of());

	/** M1 (FR-41): the Mentor and the active Crew may start, with N-13's line in the email. */
	static final NotificationType JOB_MILESTONE_FUNDED = new NotificationType("job.milestone_funded",
			Set.of(Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "check",
			Set.of("job", "n"));

	/** J6 for a Code Job: the repositories are being prepared (FR-18). */
	static final NotificationType JOB_JOB_STARTING = new NotificationType("job.job_starting",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info",
			Set.of("job"));

	/** A picked person signed and joined the Crew (FR-81, AD-41, Story 21.5): the Mentor and the active members. */
	static final NotificationType JOB_CREW_MEMBER_JOINED = new NotificationType("job.crew_member_joined",
			Set.of(Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP, EmailClass.TRANSACTIONAL, "users",
			Set.of("name", "job"));

	/**
	 * The same, told to the Customer by GitHub username only (R15, Story 21.5): never a name or a profile. {@code who}
	 * is "@login", and for the Customer of a Self-mentored Job "name (@login)" (AD-47 exception 12 c, Story 25.4).
	 */
	static final NotificationType JOB_CREW_LOGIN_ADDED = new NotificationType("job.crew_login_added",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "users", Set.of("who", "job"));

	/**
	 * An active Crew member left the Crew; a lock counts as leaving and reads the same, never why (FR-82, FR-59,
	 * Story 20.4): the Mentor and the other active members.
	 */
	static final NotificationType JOB_CREW_MEMBER_LEFT = new NotificationType("job.crew_member_left",
			Set.of(Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info",
			Set.of("name", "job"));

	/**
	 * The same, told to the Customer by GitHub username only (R15, UX-DR108, Story 20.4); {@code who} reads as in
	 * {@link #JOB_CREW_LOGIN_ADDED}.
	 */
	static final NotificationType JOB_CREW_LOGIN_REMOVED = new NotificationType("job.crew_login_removed",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("who", "job"));

	/**
	 * A picked person who had not signed is locked, so the pick is released as {@code DECLINED} (FR-59, A-05,
	 * Story 20.4): the Mentor only, never why; the Customer never learns of picks.
	 */
	static final NotificationType JOB_CREW_PICK_RELEASED = new NotificationType("job.crew_pick_released",
			Set.of(Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("name", "job"));

	/** No active Crew member is left after Starting (Q7, FR-82, Story 20.4): the Customer, told the Mentor carries on. */
	static final NotificationType JOB_CREW_EMPTY = new NotificationType("job.crew_empty", Set.of(Audience.CUSTOMER),
			Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("job", "mentor"));

	/** A Crew addition refused for a shared person-link signal (AD-19): every Administrator. */
	static final NotificationType JOB_CONFLICT_OF_INTEREST_REFUSED = new NotificationType("job.conflict_of_interest_refused",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of());

	/** Two participants of a running Job newly share a person-link signal (AD-19): every Administrator. */
	static final NotificationType JOB_PERSON_LINK_ALERT = new NotificationType("job.person_link_alert", Set.of(Audience.ADMIN),
			Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("job", "first", "second"));

	/** J4 opened the Job Chat (FR-46): the Customer and the Mentor, in-app only. */
	static final NotificationType CHAT_CHAT_OPENED = new NotificationType("chat.chat_opened",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/**
	 * M2 (FR-32): the Customer may check the handed-over Milestone, by the Auto-acceptance date. {@code who} names who
	 * handed over: "Người hướng dẫn {name}", or in a Self-mentored Job "Thành viên {name}" (UX-DR126, Story 25.5).
	 */
	static final NotificationType JOB_MILESTONE_SUBMITTED = new NotificationType("job.milestone_submitted",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "check",
			Set.of("who", "n", "date"));

	/**
	 * M5 (FR-33, FR-35): the Customer and the Mentor learn the Milestone is accepted, or accepted automatically; in a
	 * Self-mentored Job the Customer and the active Crew members, who handed over (AD-47 exception 12 b).
	 */
	static final NotificationType JOB_MILESTONE_ACCEPTED = new NotificationType("job.milestone_accepted",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "check", Set.of("n", "job", "how"));

	/** FR-35: the Customer is reminded, twice, when the System accepts a handover they have not decided. */
	static final NotificationType DELIVERY_ACCEPTANCE_REMINDER = new NotificationType("delivery.acceptance_reminder",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.REMINDER, "info", Set.of("n", "m", "date"));

	/**
	 * M3 (FR-33, D9): the acceptance merge answered 409 because the handover branch changed, so the handover is
	 * void; the Customer and the Mentor, and in a Self-mentored Job the Customer and the active Crew members (R66).
	 */
	static final NotificationType JOB_HANDOVER_VOIDED = new NotificationType("job.handover_voided",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "alert", Set.of("n"));

	/**
	 * M3 by a return (FR-86, UX-DR130, Story 25.5): the Customer of a Self-mentored Job returned the handover; the
	 * active Crew members read the reason as the Customer wrote it. No Revision Round is used.
	 */
	static final NotificationType JOB_HANDOVER_RETURNED = new NotificationType("job.handover_returned",
			Set.of(Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("n", "reason"));

	/** An acceptance merge, manual or Auto-acceptance, answered 409 and M3 applied (FR-33, R25, R30): every Administrator. */
	static final NotificationType REPO_ACCEPTANCE_HEAD_MOVED = new NotificationType("repo.acceptance_head_moved",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("n", "job"));

	/**
	 * M4 (FR-33, FR-34): the Mentor learns what to fix and how many Revision Rounds are left; in a Self-mentored Job
	 * the active Crew members do (AD-47 exception 12 b).
	 */
	static final NotificationType JOB_REVISION_REQUESTED = new NotificationType("job.revision_requested",
			Set.of(Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("n", "count", "rounds"));

	/**
	 * A final split paid out (FR-42): each payee learns their part, with N-13's line in the email. The Milestone is
	 * always named, so a member who was never a party of it cannot receive a part's amount (review 2026-10-27 A-11).
	 */
	static final NotificationType PAYMENT_FUNDS_RELEASED = new NotificationType("payment.funds_released",
			Set.of(Audience.MENTOR, Audience.SPLIT_PARTY), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "check",
			Set.of("amount", "job", "n"));

	/** FR-37, FR-67: closure is proposed, by a person to the other side or by the System to both. */
	static final NotificationType JOB_CLOSURE_PROPOSED = new NotificationType("job.closure_proposed",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "briefcase",
			Set.of("job", "proposer"));

	/** FR-39: the proposal was declined; the Job stays Active. */
	static final NotificationType JOB_CLOSURE_DECLINED = new NotificationType("job.closure_declined",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("job"));

	/** FR-39: a person's closure proposal went unanswered; its proposer may open a Dispute. */
	static final NotificationType JOB_CLOSURE_UNANSWERED = new NotificationType("job.closure_unanswered",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.REMINDER, "info",
			Set.of("job"));

	/** FR-48: a held Milestone is due in 2 days. */
	static final NotificationType JOB_MILESTONE_DUE_SOON = new NotificationType("job.milestone_due_soon",
			Set.of(Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.REMINDER, "info",
			Set.of("job", "n", "date"));

	/** The next Milestone is still unfunded 14 days after the previous acceptance (FR-41): both sides. */
	static final NotificationType JOB_MILESTONE_UNFUNDED_REMINDER = new NotificationType("job.milestone_unfunded_reminder",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.REMINDER, "info",
			Set.of("job", "n", "days"));

	/** FR-48: a held Milestone passed its due date unhanded; a flag that moves no money. */
	static final NotificationType JOB_MILESTONE_OVERDUE = new NotificationType("job.milestone_overdue",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "alert", Set.of("job", "n", "date"));

	/**
	 * FR-87 (Story 25.1): a revision request or a voided handover gave the Milestone a later due date for the rework; the
	 * three sides.
	 */
	static final NotificationType JOB_MILESTONE_REWORK_DUE = new NotificationType("job.milestone_rework_due",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "info", Set.of("job", "n", "date"));

	/** FR-87 (Story 25.1): a Milestone funded later than its planned start is due later by the same days; the three sides. */
	static final NotificationType JOB_MILESTONE_DUE_MOVED = new NotificationType("job.milestone_due_moved",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "info", Set.of("job", "n", "date", "days"));

	/**
	 * FR-75, FR-81 (Story 25.1b): a newer Agreement version became readable to a picked applicant or an active member who
	 * read an earlier one. In-app only (EXPERIENCE.md's notification matrix).
	 */
	static final NotificationType JOB_AGREEMENT_DRAFT_CHANGED = new NotificationType("job.agreement_draft_changed",
			Set.of(Audience.CREW_ASSIGNED, Audience.CREW_ACTIVE), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info",
			Set.of("job"));

	/** FR-83: a release with Crew parties asks the Mentor for the split's draft. */
	static final NotificationType JOB_SPLIT_DRAFT_DUE = new NotificationType("job.split_draft_due", Set.of(Audience.MENTOR),
			Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("n", "job", "date"));

	/**
	 * FR-83: the parties of that release hear the money waits for the drafter's split; {who} is "người hướng dẫn", or
	 * "khách hàng" in a Self-mentored Job (UX-DR131).
	 */
	static final NotificationType JOB_SPLIT_PENDING = new NotificationType("job.split_pending", Set.of(Audience.SPLIT_PARTY),
			Channel.IN_APP, EmailClass.TRANSACTIONAL, "info", Set.of("n", "job", "date", "who"));

	/** FR-83, SG-26: a day before the draft deadline. */
	static final NotificationType JOB_SPLIT_DRAFT_REMINDER = new NotificationType("job.split_draft_reminder",
			Set.of(Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.REMINDER, "info", Set.of("n", "date"));

	/**
	 * FR-83: the first draft reached the parties; {drafter} begins the sentence: "Người hướng dẫn", or "Khách hàng" in a
	 * Self-mentored Job (UX-DR131).
	 */
	static final NotificationType JOB_SPLIT_PROPOSED = new NotificationType("job.split_proposed", Set.of(Audience.SPLIT_PARTY),
			Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("n", "job", "date", "drafter"));

	/** R11, X4: no draft by the deadline, so the default split went out for confirmation. */
	static final NotificationType JOB_SPLIT_DEFAULTED = new NotificationType("job.split_defaulted",
			Set.of(Audience.MENTOR, Audience.SPLIT_PARTY), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("n", "job", "date"));

	/**
	 * FR-83: the drafter edited a sent draft, and the confirmations start over. Its texts name nobody, so they are true
	 * of a Mentor's edit and of the Customer's in a Self-mentored Job.
	 */
	static final NotificationType JOB_SPLIT_EDITED = new NotificationType("job.split_edited", Set.of(Audience.SPLIT_PARTY),
			Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("n", "job", "date"));

	/** FR-83, SG-26: a day before the confirmation deadline, to each party who has not confirmed. */
	static final NotificationType JOB_SPLIT_CONFIRMATION_REMINDER = new NotificationType("job.split_confirmation_reminder",
			Set.of(Audience.SPLIT_PARTY), Channel.IN_APP_AND_EMAIL, EmailClass.REMINDER, "info", Set.of("n"));

	/** FR-83: a party confirmed the latest version. */
	static final NotificationType JOB_SPLIT_PARTY_CONFIRMED = new NotificationType("job.split_party_confirmed",
			Set.of(Audience.MENTOR), Channel.IN_APP, EmailClass.TRANSACTIONAL, "check", Set.of("name", "n"));

	/** FR-83: the split is final, and the text names how. */
	static final NotificationType JOB_SPLIT_FINAL = new NotificationType("job.split_final",
			Set.of(Audience.MENTOR, Audience.SPLIT_PARTY), Channel.IN_APP, EmailClass.TRANSACTIONAL, "check", Set.of("n", "job", "how"));

	/** FR-59, UX-DR83: a party to a running Job was locked; each audience hears only what UX-DR83 allows. */
	static final NotificationType JOB_PARTY_LOCKED = new NotificationType("job.party_locked",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE, Audience.ADMIN), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "alert", Set.of("name", "job"));

	/** FR-60: an Administrator hid the author's content, with the reason. */
	static final NotificationType ADMIN_CONTENT_HIDDEN = new NotificationType("admin.content_hidden",
			Set.of(Audience.SUBJECT), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("kind", "title", "reason"));

	/**
	 * AD-49, R82: the repository link of a Job the person applied to changed before its Agreement was complete: each
	 * bidder with an open Application and each Crew applicant with a pending Crew Application.
	 */
	static final NotificationType JOB_REPOSITORY_LINK_CHANGED = new NotificationType("job.repository_link_changed",
			Set.of(Audience.SUBJECT), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/** AD-49, R82: the Customer changed the repository link the Agreement names; the Mentor shares it again. */
	static final NotificationType JOB_AGREEMENT_REPOSITORY_CHANGED = new NotificationType(
			"job.agreement_repository_changed", Set.of(Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL,
			"info", Set.of("job"));

	/** FR-60, FR-14: a Job Post the Mentor applied to was hidden. */
	static final NotificationType JOB_JOB_POST_HIDDEN = new NotificationType("job.job_post_hidden",
			Set.of(Audience.SUBJECT), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/** J8: the Job is closing. */
	static final NotificationType JOB_JOB_CLOSING = new NotificationType("job.job_closing",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "briefcase", Set.of("job"));

	/** J9 to Closed: the Job is done. */
	static final NotificationType JOB_JOB_CLOSED = new NotificationType("job.job_closed",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "check", Set.of("job"));

	/** J8 or J10 (FR-66): the Mentor and every Crew member ever active are asked to confirm data deletion. */
	static final NotificationType REPO_DATA_DELETION_CONFIRMATION_PENDING = new NotificationType(
			"repo.data_deletion_confirmation_pending", Set.of(Audience.MENTOR, Audience.CREW_EVER_ACTIVE),
			Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("job"));

	/** The data-deletion confirmation waits (FR-66): until both items are confirmed; it never blocks closure. */
	static final TodoType REPO_CONFIRM_DATA_DELETION = new TodoType("repo.confirm_data_deletion",
			Set.of(Audience.MENTOR, Audience.CREW_EVER_ACTIVE), 3, Set.of("job"));

	/** J9 (FR-49): the Customer and the Mentor are asked to rate each other before the window ends. */
	static final NotificationType REPUTATION_RATING_WINDOW_OPENED = new NotificationType(
			"reputation.rating_window_opened", Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "info", Set.of("party", "date"));

	/** J9 (FR-78): each Crew member who was ever active may give private feedback about the Mentor. */
	static final NotificationType REPUTATION_PRIVATE_FEEDBACK_INVITED = new NotificationType(
			"reputation.private_feedback_invited", Set.of(Audience.CREW_EVER_ACTIVE), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "info", Set.of("date"));

	/** FR-49: the Ratings are shown, when both rated or at the window's end. */
	static final NotificationType REPUTATION_RATINGS_PUBLISHED = new NotificationType("reputation.ratings_published",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_EVER_ACTIVE), Channel.IN_APP, EmailClass.TRANSACTIONAL,
			"check", Set.of("job"));

	/** FR-50: the Mentor drafted the Portfolio summary; the Customer approves, edits, or declines it. */
	static final NotificationType REPUTATION_PORTFOLIO_SUMMARY_AWAITING_APPROVAL = new NotificationType(
			"reputation.portfolio_summary_awaiting_approval", Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "briefcase", Set.of("job", "date"));

	/** FR-50, FR-66: the person's Portfolio Entry is public after their data-deletion confirmation. */
	static final NotificationType REPUTATION_PORTFOLIO_ENTRY_PUBLISHED = new NotificationType(
			"reputation.portfolio_entry_published", Set.of(Audience.MENTOR, Audience.CREW_EVER_ACTIVE), Channel.IN_APP,
			EmailClass.TRANSACTIONAL, "check", Set.of("job"));

	/** The Portfolio summary waits for the Mentor's draft (FR-50): until drafted or the window ends. */
	static final TodoType REPUTATION_DRAFT_PORTFOLIO_SUMMARY = new TodoType("reputation.draft_portfolio_summary",
			Set.of(Audience.MENTOR), 3, Set.of("job"));

	/** The drafted summary waits for the Customer (FR-50): until decided or the window ends. */
	static final TodoType REPUTATION_APPROVE_PORTFOLIO_SUMMARY = new TodoType("reputation.approve_portfolio_summary",
			Set.of(Audience.CUSTOMER), 3, Set.of("job"));

	/** FR-11: the Mentor sent follow-up Jobs drafted from the Assessment Report. */
	static final NotificationType DELIVERY_FOLLOW_UP_DRAFTS_READY = new NotificationType("delivery.follow_up_drafts_ready",
			Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "briefcase", Set.of("job", "n"));

	/** An accepted Assessment Report waits for follow-up drafts (FR-11): until the Mentor submits them. */
	static final TodoType DELIVERY_DRAFT_FOLLOW_UPS = new TodoType("delivery.draft_follow_ups", Set.of(Audience.MENTOR), 3,
			Set.of("job"));

	/** Submitted follow-ups wait for the Customer (FR-11): until each is opened or discarded. */
	static final TodoType DELIVERY_APPROVE_FOLLOW_UPS = new TodoType("delivery.approve_follow_ups",
			Set.of(Audience.CUSTOMER), 3, Set.of("job"));

	/** FR-36: a due-date Change Request reaches the other side. */
	static final NotificationType JOB_CHANGE_REQUEST_PROPOSED = new NotificationType("job.change_request_proposed",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "alert", Set.of("job"));

	/** FR-36: the Mentor added the time impact; the Customer may decide. */
	static final NotificationType JOB_CHANGE_REQUEST_IMPACT_ADDED = new NotificationType(
			"job.change_request_impact_added", Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL,
			"info", Set.of("job"));

	/** FR-36: both sides agreed; the new due dates and Agreement version are in force. */
	static final NotificationType JOB_CHANGE_REQUEST_APPLIED = new NotificationType("job.change_request_applied",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "check", Set.of("job"));

	/** FR-36: the request lapsed with the Milestone's acceptance or the Job's end. */
	static final NotificationType JOB_CHANGE_REQUEST_LAPSED = new NotificationType("job.change_request_lapsed",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info",
			Set.of("job"));

	/** FR-40: the other side is asked to confirm a cancellation, with the full refund of held money. */
	static final NotificationType JOB_CANCELLATION_PROPOSED = new NotificationType("job.cancellation_proposed",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("job", "date"));

	/**
	 * FR-40, AD-47 exception 6, UX-DR130: the Customer of a Self-mentored Job proposes a cancellation with a Held
	 * Milestone, and each member who is active then is asked to agree. It takes {@code job.cancellation_proposed}'s
	 * place for them.
	 */
	static final NotificationType JOB_CANCELLATION_AWAITING_MEMBERS = new NotificationType("job.cancellation_awaiting_members",
			Set.of(Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("job", "date"));

	/** AD-47 exception 6: a member refused the Customer's cancellation of a Self-mentored Job; a Dispute is the way on. */
	static final NotificationType JOB_CANCELLATION_REFUSED = new NotificationType("job.cancellation_refused",
			Set.of(Audience.CUSTOMER), Channel.IN_APP, EmailClass.TRANSACTIONAL, "alert", Set.of("job"));

	/** FR-40: the copied days passed without an answer; a Dispute is the way on. */
	static final NotificationType JOB_CANCELLATION_UNANSWERED = new NotificationType("job.cancellation_unanswered",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.REMINDER, "info",
			Set.of("job"));

	/** J10, or J9 to Cancelled: the Job is cancelled. */
	static final NotificationType JOB_JOB_CANCELLED = new NotificationType("job.job_cancelled",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "briefcase", Set.of("job"));

	/** FR-40: the Agreement was not confirmed within 14 days; either side may cancel alone. */
	static final NotificationType JOB_AGREEMENT_DEADLINE_PASSED = new NotificationType("job.agreement_deadline_passed",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("job"));

	/** FR-40: the Job did not reach Active within 7 days of Starting; either side may cancel alone. */
	static final NotificationType JOB_STARTING_DEADLINE_PASSED = new NotificationType("job.starting_deadline_passed",
			Set.of(Audience.CUSTOMER, Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("job"));

	/** FR-52: a Dispute froze the Job; the other side and every Administrator learn it. */
	static final NotificationType DISPUTE_DISPUTE_OPENED = new NotificationType("dispute.dispute_opened",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.DISPUTE_SIDE, Audience.ADMIN), Channel.IN_APP_AND_EMAIL,
			EmailClass.TRANSACTIONAL, "alert", Set.of("job"));

	/** AD-31: a decision's execution failed at a step; the Job stays frozen until a retry succeeds. */
	static final NotificationType DISPUTE_EXECUTION_FAILED = new NotificationType("dispute.execution_failed",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("step"));

	/** FR-84, AD-40: a party asked an Administrator to decide a split; the Mentor, the other parties and Administrators learn it. */
	static final NotificationType DISPUTE_SPLIT_RESOLUTION_REQUESTED = new NotificationType("dispute.split_resolution_requested",
			Set.of(Audience.MENTOR, Audience.SPLIT_PARTY, Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL,
			"alert", Set.of("name", "n", "job"));

	/** FR-84, A-08: the raiser withdrew; {next} says whether a new round started or the split became final. */
	static final NotificationType DISPUTE_SPLIT_RESOLUTION_WITHDRAWN = new NotificationType("dispute.split_resolution_withdrawn",
			Set.of(Audience.MENTOR, Audience.SPLIT_PARTY, Audience.ADMIN), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info",
			Set.of("n", "next"));

	/** FR-84, AD-40: an Administrator decided the split; the Mentor and each party learn it, never the Customer. */
	static final NotificationType DISPUTE_SPLIT_RESOLUTION_DECIDED = new NotificationType("dispute.split_resolution_decided",
			Set.of(Audience.MENTOR, Audience.SPLIT_PARTY), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "check",
			Set.of("n", "job"));

	/** FR-84, AD-7: a Split Resolution stayed undecided for the Job's copied days. */
	static final NotificationType DISPUTE_SPLIT_RESOLUTION_UNDECIDED = new NotificationType("dispute.split_resolution_undecided",
			Set.of(Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("n", "job", "days"));

	/** FR-79, AD-40: a Crew member raised a Team Issue; only the Mentor learns it. */
	static final NotificationType DISPUTE_TEAM_ISSUE_RAISED = new NotificationType("dispute.team_issue_raised",
			Set.of(Audience.MENTOR), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert", Set.of("name", "job", "date"));

	/** FR-52, Story 15.1: the other side sent its statement; Administrators may decide. */
	static final NotificationType DISPUTE_STATEMENT_SUBMITTED = new NotificationType("dispute.statement_submitted",
			Set.of(Audience.ADMIN), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/** FR-73, Story 16.4: the suggester's Skill was added to the catalog. */
	static final NotificationType ADMIN_SKILL_SUGGESTION_APPROVED = new NotificationType("admin.skill_suggestion_approved",
			Set.of(Audience.SUBJECT), Channel.IN_APP, EmailClass.TRANSACTIONAL, "check", Set.of("name"));

	/** FR-73, Story 16.4: the suggester's Skill was not added, with the reason. */
	static final NotificationType ADMIN_SKILL_SUGGESTION_DECLINED = new NotificationType("admin.skill_suggestion_declined",
			Set.of(Audience.SUBJECT), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info", Set.of("name", "reason"));

	/** NFR-11, Story 16.2: a person requested their account's deletion; an Administrator confirms it on ADM-2. */
	static final NotificationType IDENTITY_DELETION_REQUESTED = new NotificationType("identity.deletion_requested",
			Set.of(Audience.ADMIN), Channel.IN_APP, EmailClass.TRANSACTIONAL, "alert", Set.of("name"));

	/** FR-69, Story 16.1: an Administrator decided the reporter's Abuse Report, with the outcome they wrote. */
	static final NotificationType ADMIN_ABUSE_REPORT_RESOLVED = new NotificationType("admin.abuse_report_resolved",
			Set.of(Audience.SUBJECT), Channel.IN_APP, EmailClass.TRANSACTIONAL, "info", Set.of("outcome"));

	/** FR-36, Story 14.2: both sides agreed to a raised Held price; it takes effect once the Customer pays the difference. */
	static final NotificationType JOB_CHANGE_REQUEST_AWAITING_TOP_UP = new NotificationType(
			"job.change_request_awaiting_top_up", Set.of(Audience.CUSTOMER), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL,
			"alert", Set.of("job", "amount"));

	/** FR-79, AD-40: the Mentor answered the raiser's Team Issue; nothing moved yet. */
	static final NotificationType DISPUTE_TEAM_ISSUE_ANSWERED = new NotificationType("dispute.team_issue_answered",
			Set.of(Audience.CREW_EVER_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "info", Set.of("job"));

	/** FR-79, AD-40: the raiser asked an Administrator to look; the Mentor and every Administrator learn it. */
	static final NotificationType DISPUTE_TEAM_ISSUE_ESCALATED = new NotificationType("dispute.team_issue_escalated",
			Set.of(Audience.MENTOR, Audience.ADMIN), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "alert",
			Set.of("job"));

	/** FR-79, AD-40: the Team Issue ended in one of its four ways. */
	static final NotificationType DISPUTE_TEAM_ISSUE_DECIDED = new NotificationType("dispute.team_issue_decided",
			Set.of(Audience.MENTOR, Audience.CREW_EVER_ACTIVE), Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "check",
			Set.of("job"));

	/**
	 * FR-54: the decision was carried out; the Job unfroze. A normal Job tells both sides and everyone who was ever on
	 * the Crew; a Self-mentored Job tells the Customer and the Dispute's Crew side.
	 */
	static final NotificationType DISPUTE_DISPUTE_DECIDED = new NotificationType("dispute.dispute_decided",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_EVER_ACTIVE, Audience.DISPUTE_SIDE),
			Channel.IN_APP_AND_EMAIL, EmailClass.TRANSACTIONAL, "check", Set.of("job"));

	/** A cancellation proposal waits for the other side (FR-40): until confirmed or withdrawn. */
	static final TodoType JOB_ANSWER_CANCELLATION = new TodoType("job.answer_cancellation",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), 2, Set.of("job", "date"));

	/** The Customer's Change Request waits for the Mentor's time impact (FR-36). */
	static final TodoType JOB_ADD_CHANGE_IMPACT = new TodoType("job.add_change_impact", Set.of(Audience.MENTOR), 2,
			Set.of("job"));

	/**
	 * A Change Request waits for this side's answer: the Customer's approval, then the Mentor's confirmation; in a
	 * Self-mentored Job, each member asked (AD-47 exception 3).
	 */
	static final TodoType JOB_ANSWER_CHANGE_REQUEST = new TodoType("job.answer_change_request",
			Set.of(Audience.CUSTOMER, Audience.MENTOR, Audience.CREW_ACTIVE), 2, Set.of("job"));

	/** N-8 per External Access item of the confirmed Agreement (FR-66): until the Customer ticks "Đã cấp quyền". */
	static final TodoType JOB_GRANT_EXTERNAL_ACCESS = new TodoType("job.grant_external_access", Set.of(Audience.CUSTOMER), 3,
			Set.of("system"));

	/** FR-66, R15, Story 21.6: one per confirmed item for a member who signs later, until "Đã cấp quyền" or they leave. */
	static final TodoType JOB_GRANT_EXTERNAL_ACCESS_MEMBER = new TodoType("job.grant_external_access_member",
			Set.of(Audience.CUSTOMER), 3, Set.of("system", "login"));

	/** The Rating Window is open (FR-49): until the person rated everyone they rate, or the window ends. */
	static final TodoType REPUTATION_RATE = new TodoType("reputation.rate", Set.of(Audience.CUSTOMER, Audience.MENTOR), 3,
			Set.of("party"));

	/** Private feedback may be given (FR-78): until it is, or the window ends. */
	static final TodoType REPUTATION_GIVE_PRIVATE_FEEDBACK = new TodoType("reputation.give_private_feedback",
			Set.of(Audience.CREW_EVER_ACTIVE), 3, Set.of());

	/** A closure proposal waits for an answer: tier 1 for the System's (FR-67), 2 for a person's (FR-37). */
	static final TodoType JOB_ANSWER_CLOSURE = new TodoType("job.answer_closure", Set.of(Audience.CUSTOMER, Audience.MENTOR), 1,
			Set.of("job", "date"));

	/**
	 * A Funded or Revision Requested Milestone waits for the Mentor's handover (FR-32): until M2. In a Self-mentored
	 * Job it waits for a member's, so each active Crew member has it (AD-47 exception 1, Story 25.5).
	 */
	static final TodoType DELIVERY_HAND_OVER = new TodoType("delivery.hand_over",
			Set.of(Audience.MENTOR, Audience.CREW_ACTIVE), 2, Set.of("n"));

	/** A handed-over Milestone waits for the Customer's decision (FR-33): it decides itself if ignored. */
	static final TodoType DELIVERY_REVIEW_HANDOVER = new TodoType("delivery.review_handover", Set.of(Audience.CUSTOMER), 1,
			Set.of("n", "date"));

	@Override
	public List<NotificationType> notificationTypes() {
		return List.of(SCHOOL_EMAIL_CODE, VERIFICATION_EXPIRING, VERIFICATION_EXPIRED, ADMIN_SIGN_IN_LOCKED,
				OPERATIONS_OPERATION_FAILED, OPERATIONS_EMAIL_OPERATION_FAILED, OPERATIONS_EVENT_PUBLICATION_STALLED,
				OPERATIONS_BUSY_MARKER_STUCK,
				NOTIFICATION_EMAIL_BUDGET_80, GITHUB_APP_CONFIGURATION_DRIFT, REPO_SELF_CONFIRMATION_DUE, REPO_JOB_START_BLOCKED,
				JOB_JOB_STARTED,
				REPO_GITHUB_INVITATION_SENT, REPO_INTERMEDIARY_INVITATION_SENT, REPO_READ_INVITATION_SENT,
				REPO_TWO_FACTOR_REQUIRED, REPO_TWO_FACTOR_REQUIRED_READ, REPO_MEMBER_DRIFT,
				REPO_INVITATION_RENEWALS_EXHAUSTED,
				REPO_DRIFT_DETECTED, REPO_WORKFLOW_CHECK_FAILED, REPO_RECEIVE_CODE_REMINDER, REPO_FINAL_BRANCH_READY,
				REPO_FINAL_BRANCH_COPIED,
				REPO_FINAL_MERGE_COMPLETED,
				REPO_CODE_RECEIPT_UNCONFIRMED, REPO_DOWNLOAD_REMINDER,
				REPO_REVOCATION_CHECKLIST_PENDING, REPO_REVOCATION_CHECKLIST_REMINDER, GITHUB_UNEXPECTED_ACTOR, GITHUB_OPERATOR_ACCOUNT_USED, GITHUB_PLATFORM_DRIFT,
				GITHUB_EXCHANGE_REFUSED, GITHUB_EXCHANGE_REVOKE_UNKNOWN, GITHUB_RUNNER_RUN_FAILED, GITHUB_RUNNER_MINUTES_80,
				REPO_ACCESS_REVOKED, OPERATIONS_REVOCATION_DELAYED, JOB_HANDOVER_VOIDED, JOB_HANDOVER_RETURNED,
				REPO_ACCEPTANCE_HEAD_MOVED,
				ADMINISTRATOR_CREATED, ADMINISTRATOR_ENROLMENT, ACCOUNT_LOCKED,
				JOB_POST_LAPSED, MATCHING_APPLICATION_RECEIVED, MATCHING_APPLICATION_AUTO_WITHDRAWN, MATCHING_APPLICATION_WITHDRAWN,
				MATCHING_CONFLICT_OF_INTEREST_REFUSED, JOB_ASSIGNEE_SELECTED, MATCHING_APPLICATIONS_ON_HOLD,
				JOB_SELECTION_DECLINED, MATCHING_APPLICATIONS_CLOSED, MATCHING_APPLICATIONS_REOPENED, MATCHING_NDA_OVERDUE,
				MATCHING_INVITED_TO_APPLY, JOB_SWITCHED_TO_SELF_MENTORED, MATCHING_APPLICATION_JOB_SELF_MENTORED,
				MATCHING_CREW_APPLICATION_RECEIVED, MATCHING_CREW_APPLICATION_DECLINED,
				MATCHING_CREW_APPLICATION_LAPSED, MATCHING_CREW_APPLICATION_AUTO_WITHDRAWN, MATCHING_CREW_APPLICATION_PICKED,
				MATCHING_CREW_PICK_WITHDRAWN, MATCHING_CREW_PICK_ENDED, MATCHING_COMMITMENT_DECLINED, MATCHING_COMMITMENT_LAPSED,
				CHAT_CHAT_OPENED, JOB_AGREEMENT_DRAFT_READY, JOB_CREW_MEMBER_JOINED, JOB_CREW_LOGIN_ADDED, JOB_CREW_MEMBER_LEFT,
				JOB_CREW_LOGIN_REMOVED, JOB_CREW_PICK_RELEASED, JOB_CREW_EMPTY,
				JOB_CONFLICT_OF_INTEREST_REFUSED, JOB_PERSON_LINK_ALERT, JOB_AGREEMENT_CHANGES_REQUESTED,
				JOB_AGREEMENT_AWAITING_CONFIRMATION, JOB_AGREEMENT_CONFIRMED, JOB_MILESTONE_AWAITING_FUNDING,
				PAYMENT_PAYMENT_RECEIVED, PAYMENT_PAYMENT_FAILED, PAYMENT_UNKNOWN_PAYMENT, JOB_MILESTONE_FUNDED, JOB_MILESTONE_SUBMITTED,
				JOB_MILESTONE_ACCEPTED, JOB_REVISION_REQUESTED, PAYMENT_FUNDS_RELEASED, DELIVERY_ACCEPTANCE_REMINDER,
				JOB_CLOSURE_PROPOSED, JOB_CLOSURE_DECLINED, JOB_CLOSURE_UNANSWERED, JOB_JOB_CLOSING, JOB_JOB_CLOSED, ADMIN_CONTENT_HIDDEN, JOB_JOB_POST_HIDDEN, JOB_REPOSITORY_LINK_CHANGED, JOB_AGREEMENT_REPOSITORY_CHANGED, JOB_PARTY_LOCKED, JOB_MILESTONE_DUE_SOON, JOB_MILESTONE_OVERDUE, JOB_MILESTONE_REWORK_DUE, JOB_MILESTONE_DUE_MOVED, JOB_AGREEMENT_DRAFT_CHANGED, JOB_MILESTONE_UNFUNDED_REMINDER,
				REPO_DATA_DELETION_CONFIRMATION_PENDING, REPUTATION_RATING_WINDOW_OPENED,
				REPUTATION_PRIVATE_FEEDBACK_INVITED, REPUTATION_RATINGS_PUBLISHED,
				REPUTATION_PORTFOLIO_SUMMARY_AWAITING_APPROVAL, REPUTATION_PORTFOLIO_ENTRY_PUBLISHED,
				DELIVERY_FOLLOW_UP_DRAFTS_READY, JOB_CHANGE_REQUEST_PROPOSED, JOB_CHANGE_REQUEST_IMPACT_ADDED,
				JOB_CHANGE_REQUEST_APPLIED, JOB_CHANGE_REQUEST_LAPSED, JOB_CANCELLATION_PROPOSED,
				JOB_CANCELLATION_UNANSWERED, JOB_JOB_CANCELLED, JOB_AGREEMENT_DEADLINE_PASSED, JOB_STARTING_DEADLINE_PASSED,
				DISPUTE_DISPUTE_OPENED, DISPUTE_EXECUTION_FAILED, DISPUTE_DISPUTE_DECIDED, DISPUTE_SPLIT_RESOLUTION_REQUESTED,
				DISPUTE_SPLIT_RESOLUTION_WITHDRAWN, DISPUTE_SPLIT_RESOLUTION_DECIDED, DISPUTE_SPLIT_RESOLUTION_UNDECIDED,
				DISPUTE_TEAM_ISSUE_RAISED,
				DISPUTE_TEAM_ISSUE_ANSWERED, DISPUTE_TEAM_ISSUE_ESCALATED, DISPUTE_TEAM_ISSUE_DECIDED,
				JOB_CHANGE_REQUEST_AWAITING_TOP_UP, DISPUTE_STATEMENT_SUBMITTED, ADMIN_ABUSE_REPORT_RESOLVED, IDENTITY_DELETION_REQUESTED,
				ADMIN_SKILL_SUGGESTION_APPROVED, ADMIN_SKILL_SUGGESTION_DECLINED,
				JOB_JOB_STARTING, JOB_CANCELLATION_AWAITING_MEMBERS, JOB_CANCELLATION_REFUSED, JOB_SPLIT_DRAFT_DUE,
				JOB_SPLIT_PENDING, JOB_SPLIT_DRAFT_REMINDER,
				JOB_SPLIT_PROPOSED, JOB_SPLIT_DEFAULTED, JOB_SPLIT_EDITED, JOB_SPLIT_CONFIRMATION_REMINDER,
				JOB_SPLIT_PARTY_CONFIRMED, JOB_SPLIT_FINAL,
				PAYMENT_REFUND_REQUESTED, PAYMENT_SIMULATED_REFUND_REQUESTED, PAYMENT_REFUND_CONFIRMED);
	}

	@Override
	public List<TodoType> todoTypes() {
		return List.of(IDENTITY_LINK_GITHUB, PRODUCT_INSTALL_SOURCE_APP, PRODUCT_ADD_WORKFLOW,
				REPO_CONFIRM_SOURCE_CLEAN, REPO_ACCEPT_GITHUB_INVITATION, REPO_ACCEPT_INTERMEDIARY_INVITATION,
				REPO_RECONFIRM_SOURCE, REPO_RECEIVE_CODE, REPO_DOWNLOAD_BEFORE_DELETION,
				REPO_REVOCATION_ITEM, REPO_REVOCATION_ITEM_MEMBER,
				MATCHING_CHOOSE_ASSIGNEE, MATCHING_SIGN_NDA, MATCHING_ANSWER_INVITATION_TO_APPLY,
				MATCHING_OPEN_CREW_RECRUITMENT, MATCHING_REVIEW_CREW_APPLICATIONS, MATCHING_SIGN_COMMITMENT, JOB_DRAFT_SPLIT,
				JOB_CONFIRM_SPLIT, JOB_DRAFT_AGREEMENT,
				JOB_REVIEW_AGREEMENT, JOB_REVISE_AGREEMENT, JOB_CONFIRM_AGREEMENT_MENTOR,
				PAYMENT_FUND_MILESTONE, DELIVERY_HAND_OVER,
				DELIVERY_REVIEW_HANDOVER, JOB_ANSWER_CLOSURE, REPO_CONFIRM_DATA_DELETION, REPUTATION_RATE,
				REPUTATION_GIVE_PRIVATE_FEEDBACK, REPUTATION_DRAFT_PORTFOLIO_SUMMARY, REPUTATION_APPROVE_PORTFOLIO_SUMMARY,
				DELIVERY_DRAFT_FOLLOW_UPS, DELIVERY_APPROVE_FOLLOW_UPS, JOB_ADD_CHANGE_IMPACT, JOB_ANSWER_CHANGE_REQUEST,
				JOB_ANSWER_CANCELLATION, JOB_GRANT_EXTERNAL_ACCESS, JOB_GRANT_EXTERNAL_ACCESS_MEMBER, DISPUTE_ANSWER_TEAM_ISSUE,
				DISPUTE_DECIDE_TEAM_ISSUE_ANSWER, PAYMENT_FUND_TOP_UP, DISPUTE_SUBMIT_STATEMENT);
	}

}
