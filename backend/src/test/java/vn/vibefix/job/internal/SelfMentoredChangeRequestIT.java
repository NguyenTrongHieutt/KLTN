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
import vn.vibefix.support.HeldCrewJob;
import vn.vibefix.support.IntegrationTest;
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
		// The last answer would apply the request: refused, and not recorded.
		answer(this.minh, request, true).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("JOB_BUSY"));
		assertThat(count("SELECT count(*) FROM job.proposal_answer WHERE proposal_id = '" + request
				+ "' AND answer IS NOT NULL")).isOne();

		// Minh leaves instead; the Deadline their leave schedules comes again while the Job is busy.
		leave(this.minh);
		awaitListeners();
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

	/** R49's rule for a change: members who left keep a claim on the Held Milestone, so nothing but a later date applies. */
	@Test
	void withNoMemberToAskAndAHeldClaimOnlyALaterDateIsPossible() throws Exception {
		for (UUID member : List.of(this.vy, this.minh)) {
			leave(member);
		}
		awaitListeners();

		propose(scope()).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.reason").value("NO_MEMBER_TO_ASK"));
		assertThat(count("SELECT count(*) FROM job.change_request WHERE job_id = '" + this.job + "'")).isZero();
		assertThat(count("SELECT count(*) FROM job.proposal_answer")).isZero();

		propose(dueDate(LATER)).andExpect(status().isCreated()).andExpect(jsonPath("$.history[0].status").value("APPLIED"));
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
