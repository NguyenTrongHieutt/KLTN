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
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.job.MilestoneFunding;
import vn.vibefix.support.HeldCrewJob;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.timers.DeadlineRequest;
import vn.vibefix.timers.Deadlines;
import vn.vibefix.timers.internal.DeadlinePoller;

/**
 * Story 25.7, part b (FR-36, AD-47 exception 3, R19, R56, R57, B-04, B-05 a): Change Requests in a Self-mentored Job.
 * The Customer, who is the Mentor, proposes. A request of later due dates only takes effect at once and the members are
 * told. Any other change needs the agreement of every member who was active when it was proposed: each answers once, a
 * refusal lapses it, a member who leaves no longer counts, and an unanswered request lapses at its date. The steps of a
 * normal Job's request are not there, and a normal Job is as it was.
 */
class SelfMentoredChangeRequestIT extends IntegrationTest {

	private static final String LATER = "2026-12-20";

	private static final String EARLIER = "2026-10-20";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private TransactionTemplate transactions;

	@Autowired
	private DeadlinePoller poller;

	@Autowired
	private ChangeRequests requests;

	@Autowired
	private MilestoneFunding funding;

	@Autowired
	private Deadlines deadlines;

	private HeldCrewJob world;

	private UUID job;

	private UUID lan;

	private UUID vy;

	private UUID minh;

	/** {@link HeldCrewJob} with the Customer as its Mentor, its Held Milestone due on 2026-11-20. */
	@BeforeEach
	void aSelfMentoredJobWithAHeldMilestoneAndTwoMembers() {
		this.world = HeldCrewJob.create(this.jdbc, this.clock.instant());
		this.job = this.world.job();
		this.lan = this.world.lan();
		this.vy = this.world.vy();
		this.minh = this.world.minh();
		selfMentored(this.job);
	}

	@Test
	void aLaterDueDateTakesEffectAtOnceAndTheMembersAreTold() throws Exception {
		propose(dueDate(LATER)).andExpect(status().isCreated())
			.andExpect(jsonPath("$.selfMentored").value(true))
			.andExpect(jsonPath("$.open").doesNotExist())
			.andExpect(jsonPath("$.canPropose").value(true))
			.andExpect(jsonPath("$.history[0].status").value("APPLIED"))
			.andExpect(jsonPath("$.history[0].agreementVersionNo").value(2))
			.andExpect(jsonPath("$.history[0].answerBy").doesNotExist())
			.andExpect(jsonPath("$.history[0].asked").doesNotExist());
		awaitListeners();

		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + this.world.milestone() + "'")).isEqualTo(LATER);
		assertThat(text("""
				SELECT m ->> 'dueOn' FROM job.confirmed_agreement a, jsonb_array_elements(a.content -> 'milestones') m
				WHERE a.job_id = '%s' AND a.version_no = 2
				""".formatted(this.job))).isEqualTo(LATER);
		// The Customer who mentors is recorded as both sides of the version.
		assertThat(count("SELECT count(*) FROM job.confirmed_agreement WHERE job_id = '" + this.job
				+ "' AND version_no = 2 AND customer_account_id = '" + this.lan + "' AND mentor_account_id = '" + this.lan + "'"))
			.isOne();
		// Nobody was asked, and everybody is told once.
		assertThat(count("SELECT count(*) FROM job.proposal_answer")).isZero();
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_change_request'")).isZero();
		assertThat(count("SELECT count(*) FROM notification.notification WHERE type = 'job.change_request_proposed'")).isZero();
		for (UUID told : List.of(this.lan, this.vy, this.minh)) {
			assertThat(notices("job.change_request_applied", told)).isOne();
		}
		assertThat(count("SELECT count(*) FROM timers.deadline WHERE kind = 'job.change_request_answer'")).isZero();
	}

	@Test
	void anyOtherChangeAsksTheMembersAndTheAgreementOfAllAppliesIt() throws Exception {
		String request = proposed(dueDate(EARLIER));
		awaitListeners();

		read(this.lan).andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("CUSTOMER"))
			.andExpect(jsonPath("$.canPropose").value(false))
			.andExpect(jsonPath("$.open.mine").value(true))
			.andExpect(jsonPath("$.open.customerApprovedAt").exists())
			.andExpect(jsonPath("$.open.answerBy").exists())
			.andExpect(jsonPath("$.open.asked").value(2))
			.andExpect(jsonPath("$.open.agreed").value(0))
			.andExpect(jsonPath("$.open.mayAnswer").value(false));
		// The other side is the members, never the proposer's own account.
		for (UUID member : List.of(this.vy, this.minh)) {
			assertThat(notices("job.change_request_proposed", member)).isOne();
			assertThat(openTodos("job.answer_change_request", member)).isOne();
		}
		assertThat(notices("job.change_request_proposed", this.lan)).isZero();
		assertThat(openTodos("job.answer_change_request", this.lan)).isZero();
		assertThat(text("SELECT DISTINCT role FROM notification.todo WHERE todo_key = 'job.answer_change_request'"))
			.isEqualTo("CREW");

		// A normal Job's steps are not there in the mode, and the Customer is not asked.
		String versioned = "{\"version\":" + version() + "}";
		command(this.lan, request, "impact", "{\"impact\":\"Thêm hai ngày\"}").andExpect(status().isNotFound());
		command(this.lan, request, "approve", versioned).andExpect(status().isNotFound());
		command(this.lan, request, "confirm", versioned).andExpect(status().isNotFound());
		answer(this.lan, request, true).andExpect(status().isForbidden()).andExpect(jsonPath("$.reason").value("NOT_ASKED"));

		read(this.vy).andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("CREW"))
			.andExpect(jsonPath("$.canPropose").value(false))
			.andExpect(jsonPath("$.open.mine").value(false))
			.andExpect(jsonPath("$.open.description").value("Khách cần xong sớm hơn"))
			.andExpect(jsonPath("$.open.mayAnswer").value(true))
			.andExpect(jsonPath("$.open.myAnswer").doesNotExist());
		// A member proposes nothing and withdraws nothing.
		this.mvc.perform(post("/api/v1/boards/" + this.job + "/change-requests").with(as(this.vy)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content(body(dueDate(LATER)))).andExpect(status().isNotFound());
		command(this.vy, request, "withdraw", "{}").andExpect(status().isNotFound());

		answer(this.vy, request, true).andExpect(status().isOk())
			.andExpect(jsonPath("$.open.status").value("OPEN"))
			.andExpect(jsonPath("$.open.agreed").value(1))
			.andExpect(jsonPath("$.open.mayAnswer").value(false))
			.andExpect(jsonPath("$.open.myAnswer").value("AGREED"));
		answer(this.vy, request, false).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("PROPOSAL_ANSWERED"));
		assertThat(openTodos("job.answer_change_request", this.vy)).isZero();
		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + this.world.milestone() + "'"))
			.isEqualTo("2026-11-20");

		answer(this.minh, request, true).andExpect(status().isOk())
			.andExpect(jsonPath("$.open").doesNotExist())
			.andExpect(jsonPath("$.history[0].status").value("APPLIED"))
			.andExpect(jsonPath("$.history[0].myAnswer").value("AGREED"));
		awaitListeners();
		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + this.world.milestone() + "'")).isEqualTo(EARLIER);
		assertThat(count("SELECT count(*) FROM job.change_request WHERE id = '" + request + "' AND customer_account_id = '"
				+ this.lan + "' AND mentor_account_id = '" + this.lan + "' AND agreement_version_no = 2")).isOne();
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_change_request'"
				+ " AND closed_at IS NULL")).isZero();
		for (UUID told : List.of(this.lan, this.vy, this.minh)) {
			assertThat(notices("job.change_request_applied", told)).isOne();
		}
		answer(this.minh, request, true).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("CHANGE_REQUEST_NOT_AWAITING"));
		// Its Deadline finds the request applied.
		this.clock.advance(Duration.ofDays(5).plusMinutes(1));
		this.poller.runDue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("APPLIED");
	}

	@Test
	void aRefusalLapsesTheRequestAtOnce() throws Exception {
		String request = proposed(scope());
		answer(this.vy, request, true).andExpect(status().isOk());

		answer(this.minh, request, false).andExpect(status().isOk())
			.andExpect(jsonPath("$.open").doesNotExist())
			.andExpect(jsonPath("$.history[0].status").value("LAPSED"))
			.andExpect(jsonPath("$.history[0].myAnswer").value("REFUSED"));
		awaitListeners();

		assertThat(count("SELECT count(*) FROM job.confirmed_agreement WHERE job_id = '" + this.job + "'")).isOne();
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_change_request'"
				+ " AND closed_at IS NULL")).isZero();
		for (UUID told : List.of(this.lan, this.vy, this.minh)) {
			assertThat(notices("job.change_request_lapsed", told)).isOne();
		}
		// The Customer proposes again.
		read(this.lan).andExpect(jsonPath("$.canPropose").value(true));
		this.clock.advance(Duration.ofDays(5).plusMinutes(1));
		this.poller.runDue();
		assertThat(notices("job.change_request_lapsed", this.lan)).isOne();
	}

	@Test
	void anUnansweredRequestLapsesAtItsDate() throws Exception {
		String request = proposed(scope());
		answer(this.vy, request, true).andExpect(status().isOk());

		this.clock.advance(Duration.ofDays(4));
		this.poller.runDue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("OPEN");

		this.clock.advance(Duration.ofDays(1).plusMinutes(1));
		this.poller.runDue();
		awaitListeners();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("LAPSED");
		assertThat(openTodos("job.answer_change_request", this.minh)).isZero();
		assertThat(notices("job.change_request_lapsed", this.minh)).isOne();
		assertThat(text("SELECT content ->> 'scope' FROM job.confirmed_agreement WHERE job_id = '" + this.job + "'"))
			.isEqualTo("Đánh giá");
	}

	@Test
	void aMemberWhoLeavesNoLongerCountsAndOneWhoJoinsIsNotAsked() throws Exception {
		String request = proposed(scope());
		UUID an = joined();
		read(an).andExpect(status().isOk())
			.andExpect(jsonPath("$.open.asked").value(2))
			.andExpect(jsonPath("$.open.mayAnswer").value(false));
		answer(an, request, true).andExpect(status().isForbidden()).andExpect(jsonPath("$.reason").value("NOT_ASKED"));
		answer(this.vy, request, true).andExpect(status().isOk()).andExpect(jsonPath("$.open.agreed").value(1));

		// Minh leaves without answering: Vy's agreement is now everybody's, and applies without waiting for the date.
		leave(this.minh);
		awaitListeners();
		assertThat(openTodos("job.answer_change_request", this.minh)).isZero();
		this.poller.runDue();
		awaitListeners();

		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("APPLIED");
		assertThat(text("SELECT content ->> 'scope' FROM job.confirmed_agreement WHERE job_id = '" + this.job
				+ "' AND version_no = 2")).isEqualTo("Đánh giá và sửa lỗi");
		assertThat(notices("job.change_request_applied", an)).isOne();
		assertThat(notices("job.change_request_applied", this.minh)).isZero();
	}

	/** AD-28: a complete agreement waits while the Job is busy, at the last answer and at the Deadline. */
	@Test
	void aBusyJobDelaysACompleteAgreement() throws Exception {
		String request = proposed(scope());
		answer(this.vy, request, true).andExpect(status().isOk());
		busy(true);
		// The last answer cannot apply the request just now: it is recorded, never dropped, and a Deadline comes again.
		answer(this.minh, request, true).andExpect(status().isOk())
			.andExpect(jsonPath("$.open.status").value("OPEN"))
			.andExpect(jsonPath("$.open.agreed").value(2))
			.andExpect(jsonPath("$.open.myAnswer").value("AGREED"));
		assertThat(count("SELECT count(*) FROM job.proposal_answer WHERE proposal_id = '" + request
				+ "' AND answer = 'AGREED'")).isEqualTo(2);
		this.poller.runDue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).as("still busy").isEqualTo("OPEN");
		this.clock.advance(Duration.ofDays(5).plusMinutes(1));
		this.poller.runDue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).as("busy at the date")
			.isEqualTo("OPEN");

		busy(false);
		this.clock.advance(Duration.ofMinutes(10));
		this.poller.runDue();
		awaitListeners();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("APPLIED");
		// A later date applied at once is refused while busy as well, and leaves no request.
		busy(true);
		propose(dueDate(LATER)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("JOB_BUSY"));
		assertThat(count("SELECT count(*) FROM job.change_request WHERE job_id = '" + this.job + "'")).isOne();
	}

	/**
	 * FR-87 (review S1): a Milestone's work is planned from the due date before it, so a later date that leaves the next
	 * Milestone where it was takes time from it and asks the members; moving both as far takes effect at once.
	 */
	@Test
	void aLaterDateThatShortensTheNextMilestoneAsksTheMembers() throws Exception {
		UUID second = second("2026-11-30");
		String both = "\"items\":[{\"milestoneId\":\"%s\",\"newDueOn\":\"2026-11-25\"},{\"milestoneId\":\"" + second
				+ "\",\"newDueOn\":\"%s\"}]";

		String request = proposed(dueDate("2026-11-25"));
		read(this.lan).andExpect(jsonPath("$.open.asked").value(2));
		command(this.lan, request, "withdraw", "{}").andExpect(status().isOk());
		// The second moves less far than the first, or earlier: the members are asked.
		command(this.lan, proposed(both.formatted("%s", "2026-12-02")), "withdraw", "{}").andExpect(status().isOk());
		command(this.lan, proposed(both.formatted("%s", "2026-11-28")), "withdraw", "{}").andExpect(status().isOk());

		// The history lists the newest first, by the time each was proposed.
		this.clock.advance(Duration.ofMinutes(1));
		propose(both.formatted("%s", "2026-12-05")).andExpect(status().isCreated())
			.andExpect(jsonPath("$.open").doesNotExist())
			.andExpect(jsonPath("$.history[0].status").value("APPLIED"));
		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + second + "'")).isEqualTo("2026-12-05");
		// The last Milestone alone moves later at once.
		this.clock.advance(Duration.ofMinutes(1));
		propose("\"items\":[{\"milestoneId\":\"" + second + "\",\"newDueOn\":\"2026-12-20\"}]").andExpect(status().isCreated())
			.andExpect(jsonPath("$.history[0].status").value("APPLIED"));
	}

	/**
	 * FR-87 (review S1): the version a later date wrote alone restates no other date, so a Milestone funded late still
	 * gets its late days from the Agreement the members worked under.
	 */
	@Test
	void aLaterDateAppliedAloneTakesNoLateFundingDays() throws Exception {
		UUID second = second("2026-11-30");
		accepted();
		// 15 days after the first Milestone's due date, the second is still unfunded.
		this.clock.setInstant(Instant.parse("2026-12-05T03:00:00Z"));

		propose("\"items\":[{\"milestoneId\":\"" + second + "\",\"newDueOn\":\"2026-12-06\"}]").andExpect(status().isCreated())
			.andExpect(jsonPath("$.history[0].status").value("APPLIED"));
		assertThat(count("SELECT count(*) FROM job.change_request WHERE job_id = '" + this.job + "' AND dates_moved_alone"))
			.isOne();
		Boolean funded = this.transactions
			.execute(status -> this.funding.tryFund(this.job, second, UUID.randomUUID(), 500000).isPresent());
		assertThat(funded).isTrue();

		// Planned from 20/11 and funded on 05/12: 15 days late, on top of the date the Customer gave.
		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + second + "'")).isEqualTo("2026-12-21");
	}

	/**
	 * Review M3: the members were asked to drop a Milestone that held no money. Funded since, its removal would refund
	 * Held money, so the request lapses when the last of them agrees, and on the funding itself.
	 */
	@Test
	void aMilestoneFundedSinceTheProposalLapsesTheRequest() throws Exception {
		UUID second = second("2026-11-30");
		String retitle = "\"items\":[],\"milestones\":[{\"milestoneId\":\"" + second
				+ "\",\"title\":\"Nhắc lịch qua email\",\"remove\":false}]";
		long versions = count("SELECT count(*) FROM job.confirmed_agreement WHERE job_id = '" + this.job + "'");
		String request = proposed(retitle);
		answer(this.vy, request, true).andExpect(status().isOk());
		this.clock.advance(Duration.ofHours(1));
		funded(second);

		answer(this.minh, request, true).andExpect(status().isOk())
			.andExpect(jsonPath("$.open").doesNotExist())
			.andExpect(jsonPath("$.history[0].status").value("LAPSED"));
		assertThat(count("SELECT count(*) FROM job.confirmed_agreement WHERE job_id = '" + this.job + "'")).isEqualTo(versions);

		// A funding's event that comes late changes nothing: this request asked the members about the Held Milestone.
		this.clock.advance(Duration.ofMinutes(1));
		String held = proposed(retitle);
		this.transactions.executeWithoutResult(status -> this.requests.funded(this.job, second));
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + held + "'")).as("funded before it")
			.isEqualTo("OPEN");
		command(this.lan, held, "withdraw", "{}").andExpect(status().isOk());

		// The funding's own listener lapses one still waiting, and only for a Milestone it touches.
		UUID third = second("2026-12-15");
		String again = proposed("\"items\":[],\"milestones\":[{\"milestoneId\":\"" + third
				+ "\",\"title\":\"Báo cáo tuần\",\"remove\":false}]");
		this.transactions.executeWithoutResult(status -> this.requests.funded(this.job, second));
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + again + "'")).as("another Milestone")
			.isEqualTo("OPEN");
		this.clock.advance(Duration.ofMinutes(1));
		funded(third);
		this.transactions.executeWithoutResult(status -> this.requests.funded(this.job, third));
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + again + "'")).isEqualTo("LAPSED");
	}

	/**
	 * The second review's S1: late funding or a rework leaves the date in force later than the agreed one, and the next
	 * Milestone is planned from the agreed one, so the distance a request moves is measured between agreed dates.
	 */
	@Test
	void aDateInForceLaterThanTheAgreedOneIsMeasuredFromTheAgreedDate() throws Exception {
		UUID second = second("2026-11-30");
		// Agreed for 20/11, in force until 25/11.
		this.jdbc.sql("UPDATE job.milestone SET due_on = DATE '2026-11-25' WHERE id = :id")
			.param("id", this.world.milestone()).update();
		String both = "\"items\":[{\"milestoneId\":\"%s\",\"newDueOn\":\"2026-11-26\"},{\"milestoneId\":\"" + second
				+ "\",\"newDueOn\":\"%s\"}]";

		// One day later in force is six days later than agreed, and the second moves only one: the members are asked.
		String request = proposed(both.formatted("%s", "2026-12-01"));
		read(this.lan).andExpect(jsonPath("$.open.asked").value(2));
		command(this.lan, request, "withdraw", "{}").andExpect(status().isOk());

		this.clock.advance(Duration.ofMinutes(1));
		propose(both.formatted("%s", "2026-12-06")).andExpect(status().isCreated())
			.andExpect(jsonPath("$.open").doesNotExist())
			.andExpect(jsonPath("$.history[0].status").value("APPLIED"));
	}

	/** FR-68 (the second review's M1): a date that ends before the time a freeze gave back is no later date. */
	@Test
	void aLaterDateNeverTakesBackTheTimeAFreezeGave() throws Exception {
		// A freeze pushed the Held Milestone's overdue Deadline ten days past the end of its due date, 20/11.
		Instant ends = DueDates.dueAt(LocalDate.parse("2026-11-20")).plus(Duration.ofDays(10));
		this.transactions.executeWithoutResult(status -> this.deadlines.schedule(
				new DeadlineRequest(MilestoneOverdue.KEY, this.world.milestone(), "2026-11-20", this.job, ends)));

		String request = proposed(dueDate("2026-11-25"));
		read(this.lan).andExpect(jsonPath("$.open.asked").value(2));
		command(this.lan, request, "withdraw", "{}").andExpect(status().isOk());

		this.clock.advance(Duration.ofMinutes(1));
		propose(dueDate("2026-12-05")).andExpect(status().isCreated())
			.andExpect(jsonPath("$.history[0].status").value("APPLIED"));
	}

	/** Review M1: an agreement completed after the Job stopped running changes nothing. */
	@Test
	void aJobThatNoLongerRunsAppliesNothing() throws Exception {
		String request = proposed(scope());
		answer(this.vy, request, true).andExpect(status().isOk());
		this.jdbc.sql("UPDATE job.job SET state = 'CLOSING' WHERE id = :id").param("id", this.job).update();

		answer(this.minh, request, true).andExpect(status().isOk())
			.andExpect(jsonPath("$.history[0].status").value("LAPSED"));
		assertThat(count("SELECT count(*) FROM job.confirmed_agreement WHERE job_id = '" + this.job + "'")).isOne();
	}

	/** R56: every member asked left, so nobody's agreement is taken by default and the request lapses at its date. */
	@Test
	void aRequestWhoseAskedMembersAllLeftLapsesAtItsDate() throws Exception {
		String request = proposed(scope());
		answer(this.vy, request, true).andExpect(status().isOk());
		// A lock takes Vy out as a leave does; Minh leaves.
		this.jdbc.sql("UPDATE identity.account SET locked_at = :at, lock_reason = 'Vi phạm quy tắc' WHERE id = :id")
			.param("at", Timestamp.from(this.clock.instant())).param("id", this.vy).update();
		read(this.lan).andExpect(jsonPath("$.open.asked").value(1)).andExpect(jsonPath("$.open.agreed").value(0));
		leave(this.minh);
		awaitListeners();

		read(this.lan).andExpect(jsonPath("$.open.asked").value(0));
		this.poller.runDue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("OPEN");
		this.clock.advance(Duration.ofDays(5).plusMinutes(1));
		this.poller.runDue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("LAPSED");
	}

	/** A complete agreement that a Submitted Milestone holds back applies once it is sent back, and lapses at the date. */
	@Test
	void aSubmittedMilestoneHoldsACompleteAgreementUntilItsDate() throws Exception {
		String request = proposed(dueDate(EARLIER));
		answer(this.vy, request, true).andExpect(status().isOk());
		submitted(true);
		answer(this.minh, request, true).andExpect(status().isOk()).andExpect(jsonPath("$.open.status").value("OPEN"));
		this.poller.runDue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("OPEN");

		submitted(false);
		this.clock.advance(Duration.ofMinutes(10));
		this.poller.runDue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("APPLIED");

		// Still Submitted at the date: the request lapses.
		String second = proposed(scope());
		submitted(true);
		answer(this.vy, second, true).andExpect(status().isOk());
		answer(this.minh, second, true).andExpect(status().isOk());
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + second + "'")).as("scope touches no Milestone")
			.isEqualTo("APPLIED");
		String third = proposed(dueDate("2026-10-10"));
		answer(this.vy, third, true).andExpect(status().isOk());
		answer(this.minh, third, true).andExpect(status().isOk()).andExpect(jsonPath("$.open.status").value("OPEN"));
		this.clock.advance(Duration.ofDays(5).plusMinutes(1));
		this.poller.runDue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + third + "'")).isEqualTo("LAPSED");
	}

	@Test
	void aRaisedHeldPriceWaitsForTheTopUpOnceTheMembersAgree() throws Exception {
		String request = proposed("\"items\":[],\"milestones\":[{\"milestoneId\":\"" + this.world.milestone()
				+ "\",\"priceVnd\":1200000,\"remove\":false}]");
		answer(this.vy, request, true).andExpect(status().isOk());
		answer(this.minh, request, true).andExpect(status().isOk())
			.andExpect(jsonPath("$.open.status").value("AWAITING_TOP_UP"))
			.andExpect(jsonPath("$.open.topUpVnd").value(200000));
		assertThat(openTodos("payment.fund_top_up", this.lan)).isOne();
		assertThat(count("SELECT count(*) FROM job.confirmed_agreement WHERE job_id = '" + this.job + "'")).isOne();

		// Its date passes while it waits for the money: the Deadline leaves it, and the payment applies it.
		this.clock.advance(Duration.ofDays(5).plusMinutes(1));
		this.poller.runDue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("AWAITING_TOP_UP");
		Boolean applied = this.transactions.execute(status -> this.requests.applyTopUp(this.job, UUID.fromString(request)));
		assertThat(applied).isTrue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("APPLIED");
		assertThat(count("SELECT (content ->> 'priceVnd')::bigint FROM job.confirmed_agreement WHERE job_id = '" + this.job
				+ "' AND version_no = 2")).isEqualTo(1_200_000);
	}

	/**
	 * R72: members who left before the Held Milestone was accepted have no part of it, so with nobody left to ask the
	 * Customer's change takes effect at once, as where nobody ever joined.
	 */
	@Test
	void withEveryMemberGoneTheCustomerChangesAlone() throws Exception {
		for (UUID member : List.of(this.vy, this.minh)) {
			leave(member);
		}
		awaitListeners();

		propose(scope()).andExpect(status().isCreated())
			.andExpect(jsonPath("$.open").doesNotExist())
			.andExpect(jsonPath("$.history[0].status").value("APPLIED"));
		assertThat(text("SELECT content ->> 'scope' FROM job.confirmed_agreement WHERE job_id = '" + this.job
				+ "' AND version_no = 2")).isEqualTo("Đánh giá và sửa lỗi");
		assertThat(count("SELECT count(*) FROM job.proposal_answer")).isZero();
	}

	/** Nobody ever joined: no one else has a claim, so the Customer's change takes effect at once. */
	@Test
	void withNoMemberAndNoClaimTheCustomerChangesAlone() throws Exception {
		this.jdbc.sql("DELETE FROM job.crew_row WHERE job_id = :job").param("job", this.job).update();

		propose(scope()).andExpect(status().isCreated())
			.andExpect(jsonPath("$.open").doesNotExist())
			.andExpect(jsonPath("$.history[0].status").value("APPLIED"));
		assertThat(text("SELECT content ->> 'scope' FROM job.confirmed_agreement WHERE job_id = '" + this.job
				+ "' AND version_no = 2")).isEqualTo("Đánh giá và sửa lỗi");
		assertThat(count("SELECT count(*) FROM job.proposal_answer")).isZero();
		assertThat(count("SELECT count(*) FROM timers.deadline WHERE kind = 'job.change_request_answer'")).isZero();
	}

	/**
	 * R72: while a Dispute freezes the Job the parties of its Held Milestone are those of the freeze, so no change but
	 * later dates alone is proposed, with members or with none.
	 */
	@Test
	void underADisputesFreezeNoOtherChangeIsProposed() throws Exception {
		this.jdbc.sql("UPDATE job.job SET frozen_at = now() WHERE id = :job").param("job", this.job).update();

		propose(scope()).andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("JOB_FROZEN"));

		this.jdbc.sql("DELETE FROM job.crew_row WHERE job_id = :job").param("job", this.job).update();
		propose(scope()).andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("JOB_FROZEN"));
		assertThat(count("SELECT count(*) FROM job.change_request")).isZero();
	}

	/**
	 * R72: a request the members were asked about before a Dispute froze the Job takes effect no sooner than one proposed
	 * under the freeze would. The last agreement is recorded while the Job is frozen, and the request takes effect once
	 * the Job thaws.
	 */
	@Test
	void anAgreementCompletedUnderADisputesFreezeTakesEffectAfterTheThaw() throws Exception {
		String request = proposed(scope());
		answer(this.vy, request, true).andExpect(status().isOk());
		freeze(true);

		answer(this.minh, request, true).andExpect(status().isOk())
			.andExpect(jsonPath("$.open.status").value("OPEN"))
			.andExpect(jsonPath("$.open.agreed").value(2));
		this.poller.runDue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).as("frozen").isEqualTo("OPEN");
		assertThat(count("SELECT count(*) FROM job.confirmed_agreement WHERE job_id = '" + this.job + "'"))
			.as("the Agreement of the freeze stands").isOne();

		freeze(false);
		this.clock.advance(Duration.ofMinutes(1));
		this.poller.runDue();
		awaitListeners();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("APPLIED");
		assertThat(text("SELECT content ->> 'scope' FROM job.confirmed_agreement WHERE job_id = '" + this.job
				+ "' AND version_no = 2")).isEqualTo("Đánh giá và sửa lỗi");
	}

	/**
	 * FR-87: a request agreed under a freeze takes effect at the thaw, but the parties stated its dates when the last of
	 * them agreed. A Milestone funded after the thaw is late from that day, so the frozen days, in which nobody could
	 * pay, still move its due date; counted from the thaw it would be due before it was even funded.
	 */
	@Test
	void aRequestAgreedUnderAFreezeCountsLateFundingFromTheLastAgreement() throws Exception {
		UUID second = second("2026-11-30");
		accepted();
		this.clock.setInstant(Instant.parse("2026-11-21T03:00:00Z"));
		String request = proposed(scope());
		answer(this.vy, request, true).andExpect(status().isOk());
		this.clock.setInstant(Instant.parse("2026-11-22T03:00:00Z"));
		freeze(true);
		this.clock.setInstant(Instant.parse("2026-11-23T03:00:00Z"));
		answer(this.minh, request, true).andExpect(status().isOk()).andExpect(jsonPath("$.open.status").value("OPEN"));

		this.clock.setInstant(Instant.parse("2026-12-08T03:00:00Z"));
		freeze(false);
		this.clock.advance(Duration.ofMinutes(1));
		this.poller.runDue();
		awaitListeners();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("APPLIED");

		this.clock.setInstant(Instant.parse("2026-12-10T03:00:00Z"));
		Boolean funded = this.transactions
			.execute(status -> this.funding.tryFund(this.job, second, UUID.randomUUID(), 500000).isPresent());
		assertThat(funded).isTrue();

		// Agreed on 23/11 and funded on 10/12: 17 days late on top of 30/11. From the thaw, 08/12, it would be 02/12.
		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + second + "'")).isEqualTo("2026-12-17");
	}

	/**
	 * FR-87: the agreement of a request is complete when the last member who counts has agreed, or when the one who had
	 * not answered leaves. Late funding counts from that day, not from an earlier answer: the days the request still
	 * waited for a member are not the Customer's late funding.
	 */
	@Test
	void anAgreementCompletedByAMembersLeaveCountsLateFundingFromTheLeave() throws Exception {
		UUID second = second("2026-12-05");
		accepted();
		this.clock.setInstant(Instant.parse("2026-11-21T03:00:00Z"));
		String request = proposed(scope());
		answer(this.vy, request, true).andExpect(status().isOk());

		this.clock.setInstant(Instant.parse("2026-11-24T03:00:00Z"));
		leave(this.minh);
		awaitListeners();
		this.poller.runDue();
		awaitListeners();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("APPLIED");

		this.clock.setInstant(Instant.parse("2026-11-25T03:00:00Z"));
		Boolean funded = this.transactions
			.execute(status -> this.funding.tryFund(this.job, second, UUID.randomUUID(), 500000).isPresent());
		assertThat(funded).isTrue();

		// Complete on 24/11 and funded on 25/11: one day late on top of 05/12. From Vy's answer, 21/11, it would be 09/12.
		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + second + "'")).isEqualTo("2026-12-06");
	}

	/**
	 * FR-87: under a Dispute's freeze the member who had not answered leaves, which completes the agreement; the request
	 * takes effect at the thaw, days later. Late funding counts from the leave, so the frozen days still move the due
	 * date.
	 */
	@Test
	void anAgreementCompletedByALeaveUnderAFreezeCountsLateFundingFromTheLeave() throws Exception {
		UUID second = second("2026-11-30");
		accepted();
		this.clock.setInstant(Instant.parse("2026-11-21T03:00:00Z"));
		String request = proposed(scope());
		answer(this.vy, request, true).andExpect(status().isOk());
		this.clock.setInstant(Instant.parse("2026-11-22T03:00:00Z"));
		freeze(true);
		this.clock.setInstant(Instant.parse("2026-11-23T03:00:00Z"));
		leave(this.minh);
		awaitListeners();
		this.poller.runDue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).as("frozen").isEqualTo("OPEN");

		this.clock.setInstant(Instant.parse("2026-12-08T03:00:00Z"));
		freeze(false);
		this.clock.advance(Duration.ofMinutes(1));
		this.poller.runDue();
		awaitListeners();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("APPLIED");

		this.clock.setInstant(Instant.parse("2026-12-10T03:00:00Z"));
		Boolean funded = this.transactions
			.execute(status -> this.funding.tryFund(this.job, second, UUID.randomUUID(), 500000).isPresent());
		assertThat(funded).isTrue();

		// Complete on 23/11 by the leave and funded on 10/12: 17 days late on top of 30/11. From the thaw it would be 02/12.
		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + second + "'")).isEqualTo("2026-12-17");
	}

	/**
	 * FR-67 in a Self-mentored Job: the members were being asked about a cancellation when a request removed the Held
	 * Milestone, the last work left, so the System proposed no closure beside it. A member then refuses the cancellation,
	 * which ends it and leaves the Job running with nothing to do: the System proposes closure now.
	 */
	@Test
	void aClosureHeldBackByTheMembersCancellationIsProposedWhenAMemberRefusesIt() throws Exception {
		UUID second = second("2026-12-05");
		accepted();
		funded(second);
		this.mvc.perform(post("/api/v1/boards/" + this.job + "/cancellation").with(as(this.lan)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"scope\":\"REMAINING\",\"reason\":\"Không làm tiếp phần còn lại\",\"version\":" + version() + "}"))
			.andExpect(status().is2xxSuccessful());
		String cancellation = text("SELECT id::text FROM job.cancellation_proposal WHERE job_id = '" + this.job
				+ "' AND status = 'OPEN'");
		this.clock.advance(Duration.ofHours(1));
		String request = proposed("\"items\":[],\"milestones\":[{\"milestoneId\":\"" + second + "\",\"remove\":true}]");
		answer(this.vy, request, true).andExpect(status().isOk());
		answer(this.minh, request, true).andExpect(status().isOk());
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("APPLIED");
		assertThat(text("SELECT status FROM job.cancellation_proposal WHERE id = '" + cancellation + "'")).isEqualTo("OPEN");
		assertThat(count("SELECT count(*) FROM job.closure_proposal WHERE job_id = '" + this.job + "'"))
			.as("none beside the cancellation").isZero();

		this.clock.advance(Duration.ofHours(1));
		this.mvc.perform(post("/api/v1/boards/" + this.job + "/cancellation/answer").with(as(this.vy)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"proposalId\":\"" + cancellation + "\",\"agree\":false}"))
			.andExpect(status().is2xxSuccessful());

		assertThat(text("SELECT status FROM job.cancellation_proposal WHERE id = '" + cancellation + "'")).isEqualTo("REFUSED");
		assertThat(text("SELECT kind || ':' || status FROM job.closure_proposal WHERE job_id = '" + this.job + "'"))
			.isEqualTo("AUTOMATIC:OPEN");
	}

	/** A Dispute's freeze of the Job and of its timers, or its thaw. */
	private void freeze(boolean frozen) {
		this.transactions.executeWithoutResult(status -> {
			this.jdbc.sql("UPDATE job.job SET frozen_at = :at WHERE id = :job")
				.param("at", frozen ? java.sql.Timestamp.from(this.clock.instant()) : null)
				.param("job", this.job)
				.update();
			if (frozen) {
				this.deadlines.freeze(this.job);
			}
			else {
				this.deadlines.unfreeze(this.job);
			}
		});
	}

	@Test
	void theCustomerWithdrawsARequestTheMembersAreAnswering() throws Exception {
		String request = proposed(scope());
		answer(this.vy, request, true).andExpect(status().isOk());

		command(this.lan, request, "withdraw", "{}").andExpect(status().isOk())
			.andExpect(jsonPath("$.open").doesNotExist())
			.andExpect(jsonPath("$.history[0].status").value("WITHDRAWN"));
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_change_request'"
				+ " AND closed_at IS NULL")).isZero();
		answer(this.minh, request, true).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("CHANGE_REQUEST_NOT_AWAITING"));
		this.clock.advance(Duration.ofDays(5).plusMinutes(1));
		this.poller.runDue();
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("WITHDRAWN");
	}

	@Test
	void aNormalJobIsAsItWas() throws Exception {
		HeldCrewJob normal = HeldCrewJob.create(this.jdbc, this.clock.instant());
		this.jdbc.sql("UPDATE job.milestone SET due_on = DATE '2026-11-20' WHERE id = :id").param("id", normal.milestone())
			.update();
		String body = "{\"description\":\"Khách cần thêm thời gian\",\"items\":[{\"milestoneId\":\"" + normal.milestone()
				+ "\",\"newDueOn\":\"" + LATER + "\"}],\"version\":5}";
		String request = JsonPath.read(this.mvc
			.perform(post("/api/v1/boards/" + normal.job() + "/change-requests").with(as(normal.lan())).with(csrf())
				.contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.selfMentored").value(false))
			.andExpect(jsonPath("$.open.status").value("OPEN"))
			.andExpect(jsonPath("$.open.answerBy").doesNotExist())
			.andExpect(jsonPath("$.open.asked").doesNotExist())
			.andExpect(jsonPath("$.open.customerApprovedAt").doesNotExist())
			.andReturn().getResponse().getContentAsString(), "$.open.id");

		// A later date still waits for the Mentor, the members read nothing, and nobody answers.
		assertThat(count("SELECT count(*) FROM job.proposal_answer")).isZero();
		this.mvc.perform(get("/api/v1/boards/" + normal.job() + "/change-requests").with(as(normal.vy())))
			.andExpect(status().isNotFound());
		for (UUID caller : List.of(normal.lan(), normal.hung(), normal.vy())) {
			this.mvc.perform(post("/api/v1/change-requests/" + request + "/answer").with(as(caller)).with(csrf())
				.contentType(MediaType.APPLICATION_JSON).content("{\"agree\":true}")).andExpect(status().isNotFound());
		}
		assertThat(notices("job.change_request_proposed", normal.hung())).isOne();
		assertThat(notices("job.change_request_proposed", normal.vy())).isZero();
	}

	private void selfMentored(UUID jobId) {
		this.jdbc.sql("""
				UPDATE job.job SET self_mentored = TRUE, self_mentored_notice_version = '1.0',
				    mentor_account_id = customer_account_id, selected_application_id = NULL WHERE id = :id
				""").param("id", jobId).update();
		this.jdbc.sql("UPDATE job.milestone SET due_on = DATE '2026-11-20' WHERE job_id = :id").param("id", jobId).update();
	}

	/** One more Milestone, Planned, after the others: live, and in a next Agreement version confirmed now. */
	private UUID second(String dueOn) {
		UUID second = UUID.randomUUID();
		int position = (int) count("SELECT count(*) FROM job.milestone WHERE job_id = '" + this.job + "'");
		String milestone = """
				{"id":"%s","title":"Nhắc lịch %d","priceVnd":500000,"dueOn":"%s","revisionRounds":2,
				 "criteria":[{"id":"%s","statement":"Tiêu chí","checkSteps":"Cách kiểm tra"}]}
				""".formatted(second, position, dueOn, UUID.randomUUID());
		// A confirmed version is never changed, so the Milestone comes with the next one.
		this.jdbc.sql("""
				INSERT INTO job.confirmed_agreement (job_id, version_no, draft_version_no, content, crew_usernames,
				    freeze_committed, customer_account_id, approved_at, mentor_account_id, confirmed_at)
				SELECT job_id, version_no + 1, draft_version_no,
				       jsonb_set(jsonb_set(content, '{milestones}', (content -> 'milestones') || CAST(:milestone AS JSONB)),
				           '{priceVnd}', to_jsonb(CAST(content ->> 'priceVnd' AS BIGINT) + 500000)),
				       crew_usernames, freeze_committed, customer_account_id, :now, mentor_account_id, :now
				FROM job.confirmed_agreement WHERE job_id = :job ORDER BY version_no DESC LIMIT 1
				""").param("milestone", milestone).param("job", this.job).param("now", Timestamp.from(this.clock.instant()))
			.update();
		this.jdbc.sql("""
				UPDATE job.job SET agreement_version_no = (SELECT max(version_no) FROM job.confirmed_agreement
				    WHERE job_id = :job) WHERE id = :job
				""").param("job", this.job).update();
		this.jdbc.sql("""
				INSERT INTO job.milestone (id, job_id, position, title, price_vnd, due_on, revision_rounds, created_at, state)
				VALUES (:id, :job, :position, :title, 500000, CAST(:due AS DATE), 2, :now, 'PLANNED')
				""").param("id", second).param("job", this.job).param("position", position).param("title", "Nhắc lịch " + position)
			.param("due", dueOn).param("now", Timestamp.from(this.clock.instant())).update();
		return second;
	}

	/** The Held Milestone as accepted work. */
	private void accepted() {
		this.jdbc.sql("""
				UPDATE job.milestone SET state = 'ACCEPTED', submitted_at = :at, handover_id = :handover, accepted_at = :at
				WHERE id = :id
				""").param("at", Timestamp.from(this.clock.instant())).param("handover", UUID.randomUUID())
			.param("id", this.world.milestone()).update();
	}

	/** The Milestone funded now, as M1 leaves its row. */
	private void funded(UUID milestone) {
		this.jdbc.sql("UPDATE job.milestone SET state = 'FUNDED', funded_at = :at WHERE id = :id")
			.param("at", Timestamp.from(this.clock.instant())).param("id", milestone).update();
	}

	/** The Held Milestone handed over, or sent back for a revision. */
	private void submitted(boolean submitted) {
		if (!submitted) {
			this.jdbc.sql("UPDATE job.milestone SET state = 'REVISION_REQUESTED' WHERE id = :id")
				.param("id", this.world.milestone()).update();
			return;
		}
		this.jdbc.sql("""
				UPDATE job.milestone SET state = 'SUBMITTED', submitted_at = :at, handover_id = :handover WHERE id = :id
				""").param("at", Timestamp.from(this.clock.instant())).param("handover", UUID.randomUUID())
			.param("id", this.world.milestone()).update();
	}

	private void busy(boolean busy) {
		this.jdbc.sql(busy ? """
				UPDATE job.job SET busy_operation_key = 'test:busy', busy_purpose = 'ACCEPTANCE', busy_subject = 'test',
				    busy_since = now() WHERE id = :id
				""" : """
				UPDATE job.job SET busy_operation_key = NULL, busy_purpose = NULL, busy_subject = NULL, busy_since = NULL
				WHERE id = :id
				""").param("id", this.job).update();
	}

	/** A third member who signed after the request was proposed. */
	private UUID joined() {
		UUID an = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :student, 'ACTIVE', :at, :at, now())
				""").param("id", UUID.randomUUID()).param("job", this.job).param("student", an)
			.param("at", Timestamp.from(this.clock.instant())).update();
		return an;
	}

	private static String dueDate(String due) {
		return "\"items\":[{\"milestoneId\":\"%s\",\"newDueOn\":\"" + due + "\"}]";
	}

	private static String scope() {
		return "\"items\":[],\"scope\":\"Đánh giá và sửa lỗi\"";
	}

	private String body(String changes) {
		return "{\"description\":\"Khách cần xong sớm hơn\"," + changes.formatted(this.world.milestone()) + ",\"version\":"
				+ version() + "}";
	}

	private ResultActions propose(String changes) throws Exception {
		return this.mvc.perform(post("/api/v1/boards/" + this.job + "/change-requests").with(as(this.lan)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content(body(changes)));
	}

	/** The Customer's request, open and waiting for the members. */
	private String proposed(String changes) throws Exception {
		return JsonPath.read(propose(changes).andExpect(status().isCreated())
			.andExpect(jsonPath("$.open.status").value("OPEN")).andReturn().getResponse().getContentAsString(), "$.open.id");
	}

	private ResultActions read(UUID account) throws Exception {
		return this.mvc.perform(get("/api/v1/boards/" + this.job + "/change-requests").with(as(account)));
	}

	private ResultActions answer(UUID member, String request, boolean agree) throws Exception {
		return command(member, request, "answer", "{\"agree\":" + agree + "}");
	}

	private ResultActions command(UUID account, String request, String action, String body) throws Exception {
		return this.mvc.perform(post("/api/v1/change-requests/" + request + "/" + action).with(as(account)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private void leave(UUID member) throws Exception {
		this.mvc.perform(post("/api/v1/jobs/" + this.job + "/crew/leave").with(as(member)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isNoContent());
	}

	private long version() {
		return count("SELECT version FROM job.job WHERE id = '" + this.job + "'");
	}

	private long notices(String type, UUID account) {
		return this.jdbc.sql("SELECT count(*) FROM notification.notification WHERE type = :type AND account_id = :account")
			.param("type", type).param("account", account).query(Long.class).single();
	}

	private long openTodos(String key, UUID account) {
		return this.jdbc.sql("""
				SELECT count(*) FROM notification.todo WHERE todo_key = :key AND account_id = :account AND closed_at IS NULL
				""").param("key", key).param("account", account).query(Long.class).single();
	}

	private void awaitListeners() {
		await().atMost(Duration.ofSeconds(15))
			.until(() -> count("SELECT count(*) FROM platform.event_publication WHERE completion_date IS NULL") == 0);
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

	private String text(String sql) {
		return this.jdbc.sql(sql).query(String.class).single();
	}

	private RequestPostProcessor as(UUID account) {
		return IdentityTestSupport.signedIn(this.sessions, account, Role.CUSTOMER, this.clock.instant());
	}

}
