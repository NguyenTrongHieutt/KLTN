package vn.vibefix.job.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestPeople;
import vn.vibefix.timers.internal.DeadlinePoller;

/**
 * FR-37, FR-67, AD-4, AD-7, AD-41, UX-DR55: the last acceptance proposes closure to both sides with an
 * auto-confirm Deadline; both confirming, or the Deadline, closes an Assessment Job in one cascade (J8,
 * M6, J9) that releases every Crew row as JOB_ENDED; a person's proposal waits for the other side, who
 * may decline; a Held Milestone blocks a proposal; a Crew member may not answer.
 */
class ClosureIT extends IntegrationTest {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private DeadlinePoller poller;

	private UUID lan;

	private UUID hung;

	private UUID vy;

	private UUID job;

	private UUID first;

	private UUID second;

	private UUID criterion;

	@Test
	void theLastAcceptanceProposesClosureAndBothConfirmationsCloseTheAssessmentJob() throws Exception {
		world("FUNDED", false);
		accept(handOver());
		assertThat(count("SELECT count(*) FROM job.closure_proposal WHERE kind = 'AUTOMATIC' AND status = 'OPEN'")).isOne();
		assertThat(notifications("job.closure_proposed")).isEqualTo(2);
		assertThat(this.jdbc.sql("""
				SELECT DISTINCT params ->> 'proposer' FROM notification.notification WHERE type = 'job.closure_proposed'
				""").query(String.class).list()).as("the proposal names its proposer as the closure screen does")
			.containsExactly("Hệ thống");
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_closure' AND tier = 1 AND closed_at IS NULL
				""").query(Long.class).single()).isEqualTo(2);
		assertThat(count("SELECT count(*) FROM timers.deadline WHERE kind = 'job.closure_auto_confirm' AND status = 'PENDING'"))
			.isOne();
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/closure").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.proposal.kind").value("AUTOMATIC"))
			.andExpect(jsonPath("$.proposal.proposer").value("SYSTEM"))
			.andExpect(jsonPath("$.proposal.answerable").value(true))
			.andExpect(jsonPath("$.canPropose").value(false))
			.andExpect(jsonPath("$.steps.length()").value(2))
			.andExpect(jsonPath("$.steps[?(@.party == 'CUSTOMER')].done").value(false));
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/closure").with(as(this.vy, Role.STUDENT)))
			.andExpect(jsonPath("$.audience").value("CREW"))
			.andExpect(jsonPath("$.proposal.answerable").value(false));

		command(this.vy, Role.STUDENT, "confirm", 7).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.reason").value("MENTOR_ONLY"));
		command(this.lan, Role.CUSTOMER, "confirm", 6).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("STALE"));
		command(this.lan, Role.CUSTOMER, "confirm", 7).andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("ACTIVE"))
			.andExpect(jsonPath("$.proposal.customerConfirmed").value(true));
		command(this.lan, Role.CUSTOMER, "confirm", 7).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("CLOSURE_ANSWERED"));
		command(this.hung, Role.MENTOR, "confirm", 7).andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("CLOSED"))
			.andExpect(jsonPath("$.proposal.status").value("CONFIRMED"))
			.andExpect(jsonPath("$.steps[?(@.party == 'MENTOR')].done").value(true));

		assertThat(text("SELECT state || ':' || (closing_at IS NOT NULL) || ':' || (closed_at IS NOT NULL) FROM job.job WHERE id = '"
				+ this.job + "'")).isEqualTo("CLOSED:true:true");
		assertThat(count("SELECT version FROM job.job WHERE id = '" + this.job + "'")).isEqualTo(8);
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM job.crew_row WHERE job_id = :job AND status <> 'RELEASED'
				""").param("job", this.job).query(Long.class).single()).isZero();
		assertThat(text("SELECT released_reason || ':' || (window_end IS NOT NULL) FROM job.crew_row WHERE job_id = '" + this.job
				+ "'")).isEqualTo("JOB_ENDED:true");
		// AD-41: the released member keeps JOB-1 for the post-Job duties, read-only, with nothing from after their time.
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/closure").with(as(this.vy, Role.STUDENT)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("CREW"))
			.andExpect(jsonPath("$.state").value("CLOSED"));
		command(this.vy, Role.STUDENT, "decline", 8).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.reason").value("MENTOR_ONLY"));
		// The Mentor still reads Vy on the roster, so the former member's empty Crew is their audience's, not the Job's.
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/progress").with(as(this.hung, Role.MENTOR)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("MENTOR"))
			.andExpect(jsonPath("$.crew[?(@.name == 'Trần Thảo Vy')].state").value("RELEASED"));
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/progress").with(as(this.vy, Role.STUDENT)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("FORMER"))
			.andExpect(jsonPath("$.state").value("CLOSED"))
			.andExpect(jsonPath("$.milestones.length()").value(0))
			.andExpect(jsonPath("$.crew.length()").value(0));
		assertThat(notifications("job.job_closing")).isEqualTo(3);
		assertThat(notifications("job.job_closed")).isEqualTo(3);
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_closure' AND closed_at IS NULL"))
			.isZero();
		await().atMost(Duration.ofSeconds(10)).until(() -> count("""
				SELECT count(*) FROM reputation.rating_window WHERE job_id = '%s' AND ends_at = opened_at + interval '14 days'
				""".formatted(this.job)) == 1);
	}

	@Test
	void nobodyAnsweringForSevenDaysClosesTheJob() throws Exception {
		world("FUNDED", false);
		accept(handOver());
		this.clock.advance(Duration.ofDays(7));
		this.poller.runDue();
		assertThat(text("SELECT state FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("CLOSED");
		assertThat(text("SELECT status FROM job.closure_proposal")).isEqualTo("CONFIRMED");
		assertThat(count("SELECT count(*) FROM audit.audit_entry WHERE action = 'job.transition_j8'")).isOne();
	}

	/**
	 * FR-67: the System proposes closure because nothing is left to do. On day 3 both sides agree a Change Request that
	 * adds a Milestone: the proposal no longer holds and the System withdraws it. Nobody is asked to answer it any more,
	 * and when its seven days end the Job is not closed and the Milestone both sides just agreed to is not cancelled.
	 */
	@Test
	void aChangeRequestThatAddsAMilestoneWithdrawsTheSystemsProposal() throws Exception {
		world("FUNDED", false);
		accept(handOver());
		this.clock.advance(Duration.ofDays(3));
		this.mvc.perform(post("/api/v1/boards/" + this.job + "/change-requests").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"description":"Thêm báo cáo tuần","impact":"Thêm 300.000 VND và 5 ngày","items":[],"version":%d,
					 "addedMilestones":[{"title":"Báo cáo tuần","priceVnd":300000,"dueOn":"2026-12-15","revisionRounds":1,
					   "criteria":[{"statement":"Có báo cáo số bàn","checkSteps":"1. Mở báo cáo."}]}]}
					""".formatted(version()))).andExpect(status().isCreated());
		String request = text("SELECT id::text FROM job.change_request WHERE job_id = '" + this.job + "'");
		answer(this.lan, Role.CUSTOMER, request, "approve").andExpect(status().isOk());
		answer(this.hung, Role.MENTOR, request, "confirm").andExpect(status().isOk());

		assertThat(text("SELECT status || ':' || (declined_by IS NULL) FROM job.closure_proposal")).isEqualTo("DECLINED:true");
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_closure' AND closed_at IS NULL"))
			.isZero();
		assertThat(count("SELECT count(*) FROM audit.audit_entry WHERE action = 'job.closure_withdrawn'")).isOne();
		assertThat(notifications("job.closure_declined")).as("nobody declined anything").isZero();
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/closure").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("ACTIVE"))
			.andExpect(jsonPath("$.proposal").doesNotExist())
			.andExpect(jsonPath("$.disputable").value(false));

		this.clock.advance(Duration.ofDays(4));
		this.poller.runDue();

		assertThat(text("SELECT state FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("ACTIVE");
		assertThat(text("SELECT state FROM job.milestone WHERE job_id = '" + this.job + "' AND title = 'Báo cáo tuần'"))
			.isEqualTo("PLANNED");
		assertThat(text("SELECT status FROM timers.deadline WHERE kind = 'job.closure_auto_confirm'")).isEqualTo("OBSOLETE");
	}

	/**
	 * FR-67: the Milestone a request added, which withdrew the System's proposal, is removed again by a second request
	 * before anyone paid for it. Nothing is left to do and no acceptance will follow, so the System proposes closure
	 * again, with a new date, and closes the Job at it.
	 */
	@Test
	void removingWhatWasLeftToDoBringsTheSystemsProposalBack() throws Exception {
		world("FUNDED", false);
		accept(handOver());
		this.clock.advance(Duration.ofDays(3));
		agreed("""
				"addedMilestones":[{"title":"Báo cáo tuần","priceVnd":300000,"dueOn":"2026-12-15","revisionRounds":1,
				   "criteria":[{"statement":"Có báo cáo số bàn","checkSteps":"1. Mở báo cáo."}]}]""");
		assertThat(count("SELECT count(*) FROM job.closure_proposal WHERE status = 'OPEN'")).isZero();
		String added = text("SELECT id::text FROM job.milestone WHERE job_id = '" + this.job + "' AND title = 'Báo cáo tuần'");

		this.clock.advance(Duration.ofDays(1));
		agreed("\"milestones\":[{\"milestoneId\":\"" + added + "\",\"remove\":true}]");

		assertThat(this.jdbc.sql("SELECT kind || ':' || status FROM job.closure_proposal ORDER BY created_at").query(String.class)
			.list()).containsExactly("AUTOMATIC:DECLINED", "AUTOMATIC:OPEN");
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_closure' AND closed_at IS NULL"))
			.isEqualTo(2);
		assertThat(count("""
				SELECT count(*) FROM timers.deadline d JOIN job.closure_proposal p ON p.id = d.subject_id
				WHERE d.kind = 'job.closure_auto_confirm' AND d.status = 'PENDING' AND p.status = 'OPEN'
				""")).as("the new proposal has its own date").isOne();

		this.clock.advance(Duration.ofDays(3));
		this.poller.runDue();
		assertThat(text("SELECT state FROM job.job WHERE id = '" + this.job + "'")).as("the withdrawn proposal's date changes nothing")
			.isEqualTo("ACTIVE");
		this.clock.advance(Duration.ofDays(4));
		this.poller.runDue();
		assertThat(text("SELECT state FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("CLOSED");
	}

	/**
	 * A cancellation is being answered when a request removes what was left to do. The System does not open its closure
	 * beside it: whichever of the two ended the Job would leave the other open, with to-dos nobody can clear. Once the
	 * cancellation is withdrawn nothing else would propose closure, so the System proposes it then.
	 */
	@Test
	void aClosureHeldBackByAnOpenCancellationIsProposedOnceItIsWithdrawn() throws Exception {
		removedBesideAnOpenCancellation();
		assertThat(closures()).containsExactly("AUTOMATIC:DECLINED");
		assertThat(text("SELECT status FROM job.cancellation_proposal WHERE job_id = '" + this.job + "'")).isEqualTo("OPEN");
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_closure' AND closed_at IS NULL"))
			.isZero();

		this.clock.advance(Duration.ofHours(1));
		cancellation(this.lan, Role.CUSTOMER, "/withdraw", "{}").andExpect(status().is2xxSuccessful());

		assertThat(closures()).containsExactly("AUTOMATIC:DECLINED", "AUTOMATIC:OPEN");
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_closure' AND closed_at IS NULL"))
			.isEqualTo(2);
		assertThat(count("""
				SELECT count(*) FROM timers.deadline d JOIN job.closure_proposal p ON p.id = d.subject_id
				WHERE d.kind = 'job.closure_auto_confirm' AND d.status = 'PENDING' AND p.status = 'OPEN'
				""")).isOne();
	}

	/**
	 * The proposal that came once the cancellation was withdrawn is declined by a side. A later cancellation that is
	 * withdrawn does not bring it back: closure was proposed since the removal, and a side said no on purpose.
	 */
	@Test
	void aClosureDeclinedOnPurposeStaysDeclinedWhenALaterCancellationIsWithdrawn() throws Exception {
		removedBesideAnOpenCancellation();
		this.clock.advance(Duration.ofHours(1));
		cancellation(this.lan, Role.CUSTOMER, "/withdraw", "{}").andExpect(status().is2xxSuccessful());
		command(this.hung, Role.MENTOR, "decline", version()).andExpect(status().isOk());

		this.clock.advance(Duration.ofHours(1));
		proposeCancellation();
		this.clock.advance(Duration.ofHours(1));
		cancellation(this.lan, Role.CUSTOMER, "/withdraw", "{}").andExpect(status().is2xxSuccessful());

		assertThat(closures()).containsExactly("AUTOMATIC:DECLINED", "AUTOMATIC:DECLINED");
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_closure' AND closed_at IS NULL"))
			.isZero();
	}

	/**
	 * A Dispute freezes the Job while the cancellation still waits, and its proposer then withdraws it. The System
	 * proposes no closure during the Dispute: with nothing left to do its decision ends the Job, and a proposal opened
	 * now would be left open on the ended Job.
	 */
	@Test
	void noClosureIsProposedWhileADisputeFreezesTheJob() throws Exception {
		removedBesideAnOpenCancellation();
		this.clock.advance(Duration.ofHours(1));
		this.jdbc.sql("UPDATE job.job SET frozen_at = :at WHERE id = :job")
			.param("at", Timestamp.from(this.clock.instant())).param("job", this.job).update();

		cancellation(this.lan, Role.CUSTOMER, "/withdraw", "{}").andExpect(status().is2xxSuccessful());

		assertThat(closures()).containsExactly("AUTOMATIC:DECLINED");
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_closure' AND closed_at IS NULL"))
			.isZero();
	}

	/**
	 * A side proposed closure by hand, a request then removed what was left to do, and the other side declined the
	 * closure. That refusal came after the removal, on purpose: a cancellation proposed and withdrawn afterwards does not
	 * bring closure back over it.
	 */
	@Test
	void aClosureDeclinedAfterTheRemovalIsNotBroughtBackByALaterCancellation() throws Exception {
		world("FUNDED", true);
		accept(handOver());
		this.clock.advance(Duration.ofHours(1));
		command(this.lan, Role.CUSTOMER, "", version()).andExpect(status().is2xxSuccessful());
		this.clock.advance(Duration.ofHours(1));
		agreed("\"milestones\":[{\"milestoneId\":\"" + this.second + "\",\"remove\":true}]");
		this.clock.advance(Duration.ofHours(1));
		command(this.hung, Role.MENTOR, "decline", version()).andExpect(status().isOk());
		this.clock.advance(Duration.ofHours(1));
		proposeCancellation();
		this.clock.advance(Duration.ofHours(1));

		cancellation(this.lan, Role.CUSTOMER, "/withdraw", "{}").andExpect(status().is2xxSuccessful());

		assertThat(closures()).containsExactly("PROPOSED:DECLINED");
	}

	/**
	 * The removal came while the cancellation waited, but so did a side's own closure proposal, which the other side
	 * declined after the removal. That refusal was on purpose: withdrawing the cancellation does not propose closure again.
	 */
	@Test
	void aClosureDeclinedWhileTheCancellationWaitedIsNotProposedAgainWhenItIsWithdrawn() throws Exception {
		world("FUNDED", true);
		accept(handOver());
		this.clock.advance(Duration.ofHours(1));
		proposeCancellation();
		this.clock.advance(Duration.ofHours(1));
		command(this.lan, Role.CUSTOMER, "", version()).andExpect(status().is2xxSuccessful());
		this.clock.advance(Duration.ofHours(1));
		agreed("\"milestones\":[{\"milestoneId\":\"" + this.second + "\",\"remove\":true}]");
		this.clock.advance(Duration.ofHours(1));
		command(this.hung, Role.MENTOR, "decline", version()).andExpect(status().isOk());
		this.clock.advance(Duration.ofHours(1));

		cancellation(this.lan, Role.CUSTOMER, "/withdraw", "{}").andExpect(status().is2xxSuccessful());

		assertThat(closures()).containsExactly("PROPOSED:DECLINED");
	}

	/**
	 * A side declined the System's proposal, and a later request changes the Agreement without removing anything: the
	 * System does not propose closure again over that side's refusal.
	 */
	@Test
	void aRequestThatRemovesNothingDoesNotProposeClosureAgain() throws Exception {
		world("FUNDED", false);
		accept(handOver());
		command(this.lan, Role.CUSTOMER, "decline", 7).andExpect(status().isOk());

		agreed("\"scope\":\"Đánh giá và viết hướng dẫn\"");

		assertThat(this.jdbc.sql("SELECT kind || ':' || status FROM job.closure_proposal").query(String.class).list())
			.containsExactly("AUTOMATIC:DECLINED");
	}

	/**
	 * A proposal of the System's that was left open beside a Milestone still to be done, as an earlier version of the
	 * rule above left it: at its date the System withdraws it. The Job is not closed and the Milestone not cancelled.
	 */
	@Test
	void theSystemsProposalLeftOpenBesideWorkStillToDoIsWithdrawnAtItsDate() throws Exception {
		world("FUNDED", false);
		accept(handOver());
		this.jdbc.sql("""
				INSERT INTO job.milestone (id, job_id, position, title, price_vnd, revision_rounds, created_at)
				VALUES (:id, :job, 1, 'Kế hoạch', 500000, 1, now())
				""").param("id", this.second).param("job", this.job).update();

		this.clock.advance(Duration.ofDays(7));
		this.poller.runDue();

		assertThat(text("SELECT state FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("ACTIVE");
		assertThat(text("SELECT state FROM job.milestone WHERE id = '" + this.second + "'")).isEqualTo("PLANNED");
		assertThat(text("SELECT status || ':' || (declined_by IS NULL) FROM job.closure_proposal")).isEqualTo("DECLINED:true");
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_closure' AND closed_at IS NULL"))
			.isZero();
	}

	/**
	 * AD-28: the System's proposal comes due while an operation holds the Job busy. Its date comes again at the next
	 * poll until the Job is free, and then the closure applies; it is not dropped, which left the proposal open with no
	 * timer for good.
	 */
	@Test
	void aBusyJobDelaysTheAutomaticClosureUntilItIsFree() throws Exception {
		world("FUNDED", false);
		accept(handOver());
		this.jdbc.sql("""
				UPDATE job.job SET busy_operation_key = 'test:busy', busy_purpose = 'ACCEPTANCE', busy_subject = 'test',
				    busy_since = now() WHERE id = :id
				""").param("id", this.job).update();
		this.clock.advance(Duration.ofDays(7));
		this.poller.runDue();
		assertThat(text("SELECT state FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("ACTIVE");
		assertThat(text("SELECT status FROM timers.deadline WHERE kind = 'job.closure_auto_confirm'")).isEqualTo("PENDING");

		this.jdbc.sql("""
				UPDATE job.job SET busy_operation_key = NULL, busy_purpose = NULL, busy_subject = NULL, busy_since = NULL
				WHERE id = :id
				""").param("id", this.job).update();
		this.clock.advance(Duration.ofMinutes(1));
		this.poller.runDue();

		assertThat(text("SELECT state FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("CLOSED");
		assertThat(text("SELECT status FROM job.closure_proposal")).isEqualTo("CONFIRMED");
	}

	/**
	 * FR-37: a person's proposal stands when a Change Request adds a Milestone. Closing with Milestones still Planned is
	 * theirs to ask, and the other side answers it knowing the Agreement in force.
	 */
	@Test
	void aPersonsProposalStandsWhenAChangeRequestAddsAMilestone() throws Exception {
		world("ACCEPTED", false);
		command(this.lan, Role.CUSTOMER, "", 5).andExpect(status().isCreated());
		this.mvc.perform(post("/api/v1/boards/" + this.job + "/change-requests").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"description":"Thêm báo cáo tuần","impact":"Thêm 300.000 VND và 5 ngày","items":[],"version":%d,
					 "addedMilestones":[{"title":"Báo cáo tuần","priceVnd":300000,"dueOn":"2026-12-15","revisionRounds":1,
					   "criteria":[{"statement":"Có báo cáo số bàn","checkSteps":"1. Mở báo cáo."}]}]}
					""".formatted(version()))).andExpect(status().isCreated());
		String request = text("SELECT id::text FROM job.change_request WHERE job_id = '" + this.job + "'");
		answer(this.lan, Role.CUSTOMER, request, "approve").andExpect(status().isOk());
		answer(this.hung, Role.MENTOR, request, "confirm").andExpect(status().isOk());

		assertThat(text("SELECT kind || ':' || status FROM job.closure_proposal")).isEqualTo("PROPOSED:OPEN");
		assertThat(count("SELECT count(*) FROM audit.audit_entry WHERE action = 'job.closure_withdrawn'")).isZero();
	}

	@Test
	void aPersonsProposalWaitsForTheOtherSideWhoMayDeclineThenCloseWithTheRestCancelled() throws Exception {
		world("ACCEPTED", true);
		command(this.vy, Role.STUDENT, "", 5).andExpect(status().isForbidden());
		command(this.lan, Role.CUSTOMER, "", 5).andExpect(status().isCreated())
			.andExpect(jsonPath("$.proposal.kind").value("PROPOSED"))
			.andExpect(jsonPath("$.proposal.proposer").value("CUSTOMER"))
			.andExpect(jsonPath("$.proposal.answerable").value(false));
		assertThat(this.jdbc.sql("""
				SELECT tier FROM notification.todo WHERE todo_key = 'job.answer_closure' AND account_id = :hung AND closed_at IS NULL
				""").param("hung", this.hung).query(Integer.class).single()).isEqualTo(2);
		command(this.lan, Role.CUSTOMER, "", 5).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("CLOSURE_OPEN"));
		command(this.hung, Role.MENTOR, "decline", 5).andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("ACTIVE"))
			.andExpect(jsonPath("$.canPropose").value(true));
		assertThat(this.jdbc.sql("SELECT count(*) FROM notification.notification WHERE type = 'job.closure_declined' AND account_id = :lan")
			.param("lan", this.lan).query(Long.class).single()).isOne();

		command(this.hung, Role.MENTOR, "", 5).andExpect(status().isCreated());
		command(this.lan, Role.CUSTOMER, "confirm", 5).andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("CLOSED"));
		assertThat(text("SELECT state || ':' || (cancelled_at IS NOT NULL) FROM job.milestone WHERE id = '" + this.second + "'"))
			.isEqualTo("CANCELLED:true");
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE job_id = '" + this.job + "'")).isZero();
	}

	@Test
	void aHeldMilestoneBlocksAProposal() throws Exception {
		world("FUNDED", false);
		command(this.lan, Role.CUSTOMER, "", 5).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("MILESTONE_HELD"));
		UUID stranger = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/closure").with(as(stranger, Role.CUSTOMER)))
			.andExpect(status().isNotFound());
	}

	/**
	 * An Active Assessment Job whose Milestone 1 is {@code firstState} at 1,500,000 with Vy on the Crew, its seeded Story
	 * approved and the Assessment Report written; with
	 * {@code planned}, a Planned Milestone 2.
	 */
	private void world(String firstState, boolean planned) throws Exception {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.hung = TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng",
				List.of(TestPeople.REACT), "React");
		this.vy = TestPeople.student(this.jdbc, "Trần Thảo Vy", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		UUID product = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Báo cáo đặt bàn', 'Đặt bàn.', ARRAY['LOVABLE'], :github, 'lan/so-dat-ban', 'User', 'main',
				    '1.0', '1.0', '1.0', now(), now())
				""").param("id", product).param("owner", this.lan)
			.param("github", ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE)).update();
		this.job = UUID.randomUUID();
		this.first = UUID.randomUUID();
		this.second = UUID.randomUUID();
		this.criterion = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, mentor_account_id,
				    selected_application_id, selected_at, version, created_at, updated_at)
				VALUES (:id, :product, :owner, 'ACTIVE', 'Đánh giá sổ đặt bàn', 'Lỗi', 'Đúng', 'Khách', ARRAY['ASSESSMENT'],
				    'UNDER_2M', DATE '2026-12-01', '{"AUTOMATIC_CLOSURE_DAYS":7,"CLOSURE_CONFIRMATION_DAYS":5}'::jsonb,
				    14, :now, :now, :mentor, :application, :now, 5, :now, :now)
				""").param("id", this.job).param("product", product).param("owner", this.lan).param("mentor", this.hung)
			.param("application", UUID.randomUUID()).param("now", now).update();
		String extra = planned ? ",{\"id\":\"%s\",\"title\":\"Kế hoạch\",\"priceVnd\":500000,\"revisionRounds\":1,\"criteria\":[]}"
			.formatted(this.second) : "";
		String content = """
				{"scope":"Đánh giá","priceVnd":1500000,"codeJob":false,"assessment":true,"skills":[],"externalAccess":[],
				 "milestones":[{"id":"%s","title":"Báo cáo","priceVnd":1500000,"dueOn":"2026-11-20","revisionRounds":2,
				   "criteria":[{"id":"%s","statement":"Báo cáo nêu đủ chín mục","checkSteps":"Mở báo cáo, đếm mục"}]}%s]}
				""".formatted(this.first, this.criterion, extra);
		this.jdbc.sql("""
				INSERT INTO job.agreement_version (job_id, version_no, status, content, author_account_id, created_at)
				VALUES (:job, 1, 'SHARED', CAST(:content AS JSONB), :mentor, :now)
				""").param("job", this.job).param("content", content).param("mentor", this.hung).param("now", now).update();
		this.jdbc.sql("""
				INSERT INTO job.confirmed_agreement (job_id, version_no, draft_version_no, content, crew_usernames,
				    freeze_committed, customer_account_id, approved_at, mentor_account_id, confirmed_at)
				VALUES (:job, 1, 1, CAST(:content AS JSONB), '{}', false, :owner, :now, :mentor, :now)
				""").param("job", this.job).param("content", content).param("owner", this.lan).param("mentor", this.hung)
			.param("now", now).update();
		this.jdbc.sql("UPDATE job.job SET agreement_version_no = 1 WHERE id = :id").param("id", this.job).update();
		UUID row = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :student, 'ACTIVE', :signed, :signed, now())
				""").param("id", row).param("job", this.job).param("student", this.vy)
			.param("signed", Timestamp.from(this.clock.instant().minus(Duration.ofMinutes(5)))).update();
		boolean accepted = "ACCEPTED".equals(firstState);
		this.jdbc.sql("""
				INSERT INTO job.milestone (id, job_id, position, title, price_vnd, revision_rounds, created_at, state, funded_at,
				    accepted_at)
				VALUES (:id, :job, 0, 'Báo cáo', 1500000, 2, now(), :state, now(), :accepted)
				""").param("id", this.first).param("job", this.job).param("state", firstState)
			.param("accepted", accepted ? now : null).update();
		if (planned) {
			this.jdbc.sql("""
					INSERT INTO job.milestone (id, job_id, position, title, price_vnd, revision_rounds, created_at)
					VALUES (:id, :job, 1, 'Kế hoạch', 500000, 1, now())
					""").param("id", this.second).param("job", this.job).update();
		}
		if (accepted) {
			return;
		}
		this.jdbc.sql("""
				INSERT INTO payment.ledger_account (milestone_id, job_id, product_id, created_at) VALUES (:id, :job, :product, now())
				""").param("id", this.first).param("job", this.job).param("product", product).update();
		this.jdbc.sql("""
				INSERT INTO payment.ledger_entry (id, operation_key, entry_type, bucket, job_id, product_id, milestone_id, amount_vnd,
				    vnp_transaction_no, created_at)
				VALUES (:id, :key, 'FUND', 'MILESTONE', :job, :product, :milestone, 1500000, :no, now())
				""").param("id", UUID.randomUUID()).param("key", "FUND:" + UUID.randomUUID()).param("job", this.job)
			.param("product", product).param("milestone", this.first)
			.param("no", String.valueOf(ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE))).update();
	}

	private String handOver() throws Exception {
		String json = "{\"milestoneId\":\"" + this.first + "\",\"version\":5,\"criteria\":[{\"criterionId\":\"" + this.criterion
				+ "\",\"met\":true,\"note\":\"Đã rà đủ chín mục.\"}]"
				// Stories 24.3 and 26.4 (FR-10): an Assessment Job's report reaches the Customer as its "Sản phẩm bàn giao" link.
				+ ",\"links\":[{\"kind\":\"DELIVERABLE\",\"url\":\"https://docs.google.com/document/d/bao-cao\",\"label\":\"Báo cáo đánh giá\"}]}";
		return JsonPath.read(this.mvc.perform(post("/api/v1/boards/" + this.job + "/handovers").with(as(this.hung, Role.MENTOR))
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content(json)).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString(), "$.handoverId");
	}

	private void accept(String handover) throws Exception {
		this.mvc.perform(post("/api/v1/handovers/" + handover + "/accept").with(as(this.lan, Role.CUSTOMER)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"version\":6}"))
			.andExpect(status().isOk());
	}

	/**
	 * The last Milestone is accepted, a request adds one, the Customer proposes to cancel what is left, and a second
	 * request removes the added Milestone while that cancellation waits for the Mentor.
	 */
	private void removedBesideAnOpenCancellation() throws Exception {
		world("FUNDED", false);
		accept(handOver());
		this.clock.advance(Duration.ofDays(1));
		agreed("""
				"addedMilestones":[{"title":"Báo cáo tuần","priceVnd":300000,"dueOn":"2026-12-15","revisionRounds":1,
				   "criteria":[{"statement":"Có báo cáo số bàn","checkSteps":"1. Mở báo cáo."}]}]""");
		String added = text("SELECT id::text FROM job.milestone WHERE job_id = '" + this.job + "' AND title = 'Báo cáo tuần'");
		proposeCancellation();
		this.clock.advance(Duration.ofDays(1));
		agreed("\"milestones\":[{\"milestoneId\":\"" + added + "\",\"remove\":true}]");
	}

	private void proposeCancellation() throws Exception {
		cancellation(this.lan, Role.CUSTOMER, "",
				"{\"scope\":\"REMAINING\",\"reason\":\"Không làm tiếp phần còn lại\",\"version\":" + version() + "}")
			.andExpect(status().is2xxSuccessful());
	}

	private ResultActions cancellation(UUID account, Role role, String action, String body) throws Exception {
		return this.mvc.perform(post("/api/v1/boards/" + this.job + "/cancellation" + action).with(as(account, role))
			.with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	/** Every closure proposal of the Job, oldest first, as kind and status. */
	private List<String> closures() {
		return this.jdbc.sql("SELECT kind || ':' || status FROM job.closure_proposal ORDER BY created_at").query(String.class)
			.list();
	}

	private ResultActions command(UUID account, Role role, String action, long version) throws Exception {
		String path = "/api/v1/boards/" + this.job + "/closure" + (action.isEmpty() ? "" : "/" + action);
		return this.mvc.perform(post(path).with(as(account, role)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"version\":" + version + "}"));
	}

	/** The Mentor proposes the changes with their impact, the Customer approves, and the Mentor confirms. */
	private void agreed(String changes) throws Exception {
		this.mvc.perform(post("/api/v1/boards/" + this.job + "/change-requests").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"description\":\"Đổi thỏa thuận\",\"impact\":\"Đổi phạm vi và giá\",\"items\":[],\"version\":" + version()
					+ "," + changes + "}"))
			.andExpect(status().isCreated());
		String request = text("SELECT id::text FROM job.change_request WHERE job_id = '" + this.job + "' AND status = 'OPEN'");
		answer(this.lan, Role.CUSTOMER, request, "approve").andExpect(status().isOk());
		answer(this.hung, Role.MENTOR, request, "confirm").andExpect(status().isOk());
	}

	/** A side's answer to a Change Request, on the Job version in force. */
	private ResultActions answer(UUID account, Role role, String request, String action) throws Exception {
		return this.mvc.perform(post("/api/v1/change-requests/" + request + "/" + action).with(as(account, role)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"version\":" + version() + "}"));
	}

	private long version() {
		return this.jdbc.sql("SELECT version FROM job.job WHERE id = :id").param("id", this.job).query(Long.class).single();
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

	private String text(String sql) {
		return this.jdbc.sql(sql).query(String.class).single();
	}

	private long notifications(String type) {
		return this.jdbc.sql("SELECT count(*) FROM notification.notification WHERE type = :type").param("type", type)
			.query(Long.class).single();
	}

	private RequestPostProcessor as(UUID account, Role role) {
		return IdentityTestSupport.signedIn(this.sessions, account, role, this.clock.instant());
	}

}
