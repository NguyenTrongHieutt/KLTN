package vn.vibefix.matching.internal;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import vn.vibefix.identity.AccountLocked;
import vn.vibefix.job.CrewEmptied;
import vn.vibefix.job.CrewMemberAdded;
import vn.vibefix.job.CrewRecruitment.ClosedBy;
import vn.vibefix.job.CrewRecruitmentClosed;
import vn.vibefix.job.CrewRecruitmentOpened;
import vn.vibefix.job.JobPostHidden;
import vn.vibefix.job.JobRepositoryLinkChanged;
import vn.vibefix.job.JobTransitioned;
import vn.vibefix.matching.internal.Applications.EndReason;
import vn.vibefix.shared.ProcessedEvents;

/**
 * What other modules' facts end (AD-5, AD-9, replay-safe through {@link ProcessedEvents}): J2 closes a
 * Job's open Applications and J3 puts the others on hold (§4.0), both lapse its open invitations
 * (FR-14), and a locked account's not-yet-selected Applications, those on hold included, are withdrawn (FR-13,
 * AD-19): every lock runs it, and an account with no bid changes nothing (Stories 20.3 and 20.4). For the Crew
 * (Story 21.4): J4, or J11 or J12 for a Self-mentored Job, opens the Mentor's {@code matching.open_crew_recruitment}
 * to-do, and turning recruitment on, J8 or J10 closes it; J12, the switch of an Open Job to self-mentored, first lapses
 * the Job's invitations, telling the invited, and withdraws a bid that raced it (FR-85, B-18);
 * {@code CrewRecruitmentClosed} lapses the Job's pending Crew Applications; a lock withdraws the account's pending ones,
 * telling each Mentor, and its picks; and a hidden Job Post tells its applicants. For the picks (Story 21.5): J8's and
 * J10's {@code CrewRecruitmentClosed} end the picks {@code job} released, telling each person; a member joining a Crew
 * ({@code CrewMemberAdded}) lapses their pending applications to other Jobs (A-16), closes the open-recruitment to-do
 * and moves the review to-do's tier; and a lock that empties the Crew ({@code CrewEmptied}) asks the Mentor again to
 * recruit while the Job is in Agreement, confirmed or not (R7).
 */
@Component
class MatchingListeners {

	private final Applications applications;

	private final Invitations invitations;

	private final CrewApplications crewApplications;

	private final ProcessedEvents processedEvents;

	private final CrewCommitments commitments;

	MatchingListeners(Applications applications, Invitations invitations, CrewApplications crewApplications,
			ProcessedEvents processedEvents, CrewCommitments commitments) {
		this.commitments = commitments;
		this.applications = applications;
		this.invitations = invitations;
		this.crewApplications = crewApplications;
		this.processedEvents = processedEvents;
	}

	@ApplicationModuleListener
	void onJobTransitioned(JobTransitioned event) {
		boolean handled = List.of("J2", "J3", "J4", "J5", "J8", "J10", "J11", "J12").contains(event.transition());
		if (!handled
				|| !this.processedEvents.markProcessed("matching.MatchingListeners.onJobTransitioned", event.eventId())) {
			return;
		}
		if ("J2".equals(event.transition()) || "J3".equals(event.transition())) {
			this.invitations.lapseForJob(event.jobId());
		}
		if ("J3".equals(event.transition())) {
			this.applications.applySelection(event.jobId(), UUID.fromString(event.facts().get("applicationId")),
					UUID.fromString(event.facts().get("mentorId")), Instant.parse(event.facts().get("ndaDueAt")));
			return;
		}
		if ("J4".equals(event.transition())) {
			this.applications.closeHeld(event.jobId());
			String due = event.facts().get("agreementDueAt");
			String mentor = event.facts().get("mentorId");
			if (mentor != null && !"null".equals(mentor)) {
				this.crewApplications.openRecruitmentTodo(event.jobId(), UUID.fromString(mentor),
						due == null ? null : Instant.parse(due));
			}
			return;
		}
		if ("J12".equals(event.transition())) {
			// FR-85, AD-36, B-18: the switch of an Open Job. Its invitations to bid lapse and the invited are told why;
			// a bid that committed while the switch ran is withdrawn and its bidder told. Then as J11.
			this.invitations.lapseForSwitch(event.jobId());
			this.applications.withdrawForSelfMentored(event.jobId());
		}
		if ("J11".equals(event.transition()) || "J12".equals(event.transition())) {
			// FR-85, AD-4: a Self-mentored Job enters Agreement with no bid to close; its Customer, who is its Mentor,
			// gets the recruitment to-do J4 gives a Mentor.
			String due = event.facts().get("agreementDueAt");
			this.crewApplications.openRecruitmentTodo(event.jobId(), UUID.fromString(event.facts().get("mentorId")),
					due == null ? null : Instant.parse(due));
			return;
		}
		if ("J8".equals(event.transition()) || "J10".equals(event.transition())) {
			// Closing or cancelled: no Crew is recruited any more, so J4's to-do closes (UX-DR112).
			this.crewApplications.closeRecruitmentTodo(event.jobId());
			return;
		}
		if ("J5".equals(event.transition())) {
			this.applications.reopen(event.jobId(), UUID.fromString(event.facts().get("applicationId")),
					"DECLINED".equals(event.facts().get("reason")) ? EndReason.DECLINED : EndReason.NOT_SIGNED);
			return;
		}
		this.applications.closeForJob(event.jobId(),
				"LAPSED".equals(event.facts().get("reason")) ? EndReason.JOB_LAPSED : EndReason.JOB_WITHDRAWN);
	}

	/** FR-60, FR-14: a hidden Job Post's invitations lapse and its applicants are told. */
	@ApplicationModuleListener
	void onJobPostHidden(JobPostHidden event) {
		if (!this.processedEvents.markProcessed("matching.MatchingListeners.onJobPostHidden", event.eventId())) {
			return;
		}
		this.invitations.lapseForJob(event.jobId());
		this.applications.postHidden(event.jobId());
		this.crewApplications.postHidden(event.jobId());
	}

	/** AD-49, R82: the Job's repository link changed; its open applicants are told and their Applications stay open. */
	@ApplicationModuleListener
	void onRepositoryLinkChanged(JobRepositoryLinkChanged event) {
		if (!this.processedEvents.markProcessed("matching.MatchingListeners.onRepositoryLinkChanged", event.eventId())) {
			return;
		}
		this.applications.repositoryLinkChanged(event.jobId(), event.eventId(), event.agreement());
		this.crewApplications.repositoryLinkChanged(event.jobId(), event.eventId());
	}

	@ApplicationModuleListener
	void onAccountLocked(AccountLocked event) {
		if (!this.processedEvents.markProcessed("matching.MatchingListeners.onAccountLocked", event.eventId())) {
			return;
		}
		this.applications.withdrawOpenBids(event.accountId());
		this.crewApplications.withdrawForAccount(event.accountId());
	}

	/** AD-7, AD-41, A-04: the Mentor, J8 or J10 closed recruitment; the Job's pending Crew Applications lapse at once. */
	@ApplicationModuleListener
	void onCrewRecruitmentClosed(CrewRecruitmentClosed event) {
		if (!this.processedEvents.markProcessed("matching.MatchingListeners.onCrewRecruitmentClosed", event.eventId())) {
			return;
		}
		this.crewApplications.lapseForJob(event.jobId(), event.closedBy(), event.closedAt());
		if (event.closedBy() == ClosedBy.CLOSING || event.closedBy() == ClosedBy.CANCELLED) {
			// A-04: J8 and J10 released every pick not yet signed in the same transaction.
			this.commitments.endPicksForJob(event.jobId());
		}
	}

	/** A-16, UX-DR112: a person signed and joined a Crew. */
	@ApplicationModuleListener
	void onCrewMemberAdded(CrewMemberAdded event) {
		if (!this.processedEvents.markProcessed("matching.MatchingListeners.onCrewMemberAdded", event.eventId())) {
			return;
		}
		this.commitments.joined(event.jobId(), event.studentId());
	}

	/** R7: a lock emptied the Crew. */
	@ApplicationModuleListener
	void onCrewEmptied(CrewEmptied event) {
		if (!this.processedEvents.markProcessed("matching.MatchingListeners.onCrewEmptied", event.eventId())) {
			return;
		}
		this.commitments.crewEmptied(event);
	}

	/** UX-DR112: recruitment turned on, so J4's "Mở tuyển thành viên nhóm" to-do closes. */
	@ApplicationModuleListener
	void onCrewRecruitmentOpened(CrewRecruitmentOpened event) {
		if (!this.processedEvents.markProcessed("matching.MatchingListeners.onCrewRecruitmentOpened", event.eventId())) {
			return;
		}
		this.crewApplications.closeRecruitmentTodo(event.jobId());
	}

}
