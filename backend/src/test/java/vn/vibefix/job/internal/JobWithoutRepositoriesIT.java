package vn.vibefix.job.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.job.HandoverObject;
import vn.vibefix.job.MilestoneFunding;
import vn.vibefix.job.internal.ChangeRequests.Changes;
import vn.vibefix.job.internal.ChangeRequests.MilestoneChange;
import vn.vibefix.job.internal.ClosureProposals.Party;
import vn.vibefix.shared.ApiException;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestPeople;

/**
 * Story 26.3 (AD-50 fact 2, R86, R88, R95): a Job whose Product has no linked repository and whose Agreement names no
 * code starts with no repositories: J6 records it, M1's cascade applies J7 at once, and repo sets nothing up; it closes
 * with no closing choice (J8 then J9 at once); and no Change Request gives it its first code.
 */
class JobWithoutRepositoriesIT extends IntegrationTest {

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private MilestoneFunding funding;

	@Autowired
	private Closures closures;

	@Autowired
	private ChangeRequests requests;

	@Autowired
	private org.springframework.test.web.servlet.MockMvc mvc;

	@Autowired
	private org.springframework.session.SessionRepository<? extends org.springframework.session.Session> sessions;

	private UUID lan;

	private UUID hung;

	private UUID job;

	private UUID first;

	private UUID second;

	@BeforeEach
	void aJobInAgreementWithLinksAndFilesAndNoRepository() {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.hung = TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng", List.of(TestPeople.REACT), "React");
		UUID vy = IdentityTestSupport.insertAccount(this.jdbc, Role.STUDENT, null);
		UUID product = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, created_at, source_status)
				VALUES (:id, :owner, 'Sổ đặt bàn', 'Đặt bàn.', ARRAY['LOVABLE'], now(), NULL)
				""").param("id", product).param("owner", this.lan).update();
		this.job = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, mentor_account_id,
				    selected_application_id, selected_at, version, created_at, updated_at, agreement_version_no)
				VALUES (:id, :product, :owner, 'AGREEMENT', 'Viết hướng dẫn triển khai', 'Chưa có', 'Có hướng dẫn', 'Khách',
				    ARRAY['DOCUMENTATION'], 'UNDER_2M', DATE '2026-12-20', '{}'::jsonb, 14, :now, :now, :mentor, :application,
				    :now, 3, :now, :now, 1)
				""").param("id", this.job).param("product", product).param("owner", this.lan).param("mentor", this.hung)
			.param("application", UUID.randomUUID()).param("now", now).update();
		this.first = UUID.randomUUID();
		this.second = UUID.randomUUID();
		String content = """
				{"scope":"Viết hướng dẫn","priceVnd":1600000,"codeJob":false,"assessment":false,"skills":[],"externalAccess":[],
				 "milestones":[
				   {"id":"%s","title":"Bản nháp","priceVnd":800000,"dueOn":"2026-12-10","revisionRounds":2,"objects":["FILE"],
				    "criteria":[{"id":"%s","statement":"Có bản nháp","checkSteps":"1. Mở tệp."}]},
				   {"id":"%s","title":"Bản cuối","priceVnd":800000,"dueOn":"2026-12-20","revisionRounds":2,"objects":["LINK"],
				    "criteria":[{"id":"%s","statement":"Có bản cuối","checkSteps":"1. Mở liên kết."}]}]}
				""".formatted(this.first, UUID.randomUUID(), this.second, UUID.randomUUID());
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
		for (Object[] milestone : List.of(new Object[] { this.first, 0, "{FILE}" }, new Object[] { this.second, 1, "{LINK}" })) {
			this.jdbc.sql("""
					INSERT INTO job.milestone (id, job_id, position, title, price_vnd, due_on, revision_rounds, created_at, state,
					    handover_objects)
					VALUES (:id, :job, :position, 'Giai đoạn', 800000, DATE '2026-12-20', 2, :now, 'PLANNED',
					    CAST(:objects AS TEXT[]))
					""").param("id", milestone[0]).param("job", this.job).param("position", milestone[1])
				.param("objects", milestone[2]).param("now", now).update();
		}
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :vy, 'ACTIVE', :now, :now, :now)
				""").param("id", UUID.randomUUID()).param("job", this.job).param("vy", vy).param("now", now).update();
	}

	@Test
	void theJobStartsWithNoRepositoryAndClosesWithNoClosingChoice() throws Exception {
		assertThat(this.funding.refusal(this.job, this.first)).as("nothing refuses the funding").isNull();
		assertThat(this.funding.tryFund(this.job, this.first, UUID.randomUUID(), 800000)).isPresent();

		assertThat(text("SELECT state FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("ACTIVE");
		assertThat(text("SELECT has_repositories::text FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("false");
		assertThat(text("SELECT state FROM job.milestone WHERE id = '" + this.first + "'")).isEqualTo("FUNDED");
		waitFor("SELECT count(*) FROM audit.audit_entry WHERE action = 'repo.setup_not_needed' AND job_id = '" + this.job
				+ "'");
		assertThat(count("SELECT count(*) FROM repo.job_setup WHERE job_id = '" + this.job + "'")).as("no repository step")
			.isZero();
		assertThat(count("SELECT count(*) FROM repo.job_grant WHERE job_id = '" + this.job + "'")).isZero();
		// Review C2: nobody is shown a setup that will never run.
		this.mvc.perform(get("/api/v1/jobs/{id}/setup", this.job)
			.with(IdentityTestSupport.signedIn(this.sessions, this.hung, Role.MENTOR, this.clock.instant())))
			.andExpect(status().isNotFound());

		this.jdbc.sql("UPDATE job.milestone SET state = 'ACCEPTED', accepted_at = now() WHERE id = :id")
			.param("id", this.first).update();
		long version = count("SELECT version FROM job.job WHERE id = '" + this.job + "'");
		this.closures.propose(this.job, this.lan, Party.CUSTOMER, version);
		this.closures.confirm(this.job, this.hung, Party.MENTOR, count("SELECT version FROM job.job WHERE id = '" + this.job + "'"));

		assertThat(text("SELECT state FROM job.job WHERE id = '" + this.job + "'")).as("J8 then J9 at once").isEqualTo("CLOSED");
	}

	@Test
	void aChangeRequestGivesNoCodeToAJobThatStartedWithNoRepository() {
		assertThat(this.funding.tryFund(this.job, this.first, UUID.randomUUID(), 800000)).isPresent();
		long version = count("SELECT version FROM job.job WHERE id = '" + this.job + "'");
		Changes changes = new Changes(null, List.of(new MilestoneChange(this.second, null, null, false,
				java.util.Set.of(HandoverObject.CODE, HandoverObject.LINK))), List.of(), List.of(), List.of(), List.of());

		assertThatThrownBy(() -> this.requests.propose(this.job, this.hung, ChangeRequests.Party.MENTOR, version, null,
				"Thêm mã", Map.<UUID, LocalDate>of(), changes))
			.isInstanceOfSatisfying(ApiException.class,
					refused -> assertThat(refused.reason()).contains("JOB_HAS_NO_REPOSITORIES"));
	}

	/**
	 * Story 26.7 (R88; independent review, finding 2): a request that names code may be proposed before J6, while the
	 * Job's repositories are not decided, and J6 decides them from the Agreement in force, which does not hold the
	 * request. Once the Job is recorded as having none, that request never takes effect: neither side can agree to it.
	 * The fact is set here as J6 records it, with no event, so that the refusal is read on its own (J6's listener lapses
	 * the request: the next test).
	 */
	@Test
	void aChangeRequestThatNamesCodeNeverTakesEffectOnceTheJobHasNoRepository() {
		ChangeRequests.ChangeRequest request = this.requests.propose(this.job, this.hung, ChangeRequests.Party.MENTOR,
				version(), null, "Thêm mã", Map.<UUID, LocalDate>of(), codeOnTheSecondMilestone());
		this.jdbc.sql("UPDATE job.job SET has_repositories = FALSE WHERE id = :id").param("id", this.job).update();

		assertThatThrownBy(() -> this.requests.approve(request.id(), this.lan, version()))
			.isInstanceOfSatisfying(ApiException.class,
					refused -> assertThat(refused.reason()).contains("JOB_HAS_NO_REPOSITORIES"));
		// Even a request the Customer had approved before the start is not confirmed after it.
		this.jdbc.sql("UPDATE job.change_request SET customer_approved_at = now(), customer_account_id = :lan WHERE id = :id")
			.param("lan", this.lan).param("id", request.id()).update();
		assertThatThrownBy(() -> this.requests.confirm(request.id(), this.hung, version()))
			.isInstanceOfSatisfying(ApiException.class,
					refused -> assertThat(refused.reason()).contains("JOB_HAS_NO_REPOSITORIES"));

		assertThat(text("SELECT array_to_string(handover_objects, ',') FROM job.milestone WHERE id = '" + this.second + "'"))
			.isEqualTo("LINK");
		assertThat(count("SELECT count(*) FROM job.confirmed_agreement WHERE job_id = '" + this.job + "'")).isOne();
	}

	/**
	 * Re-review, finding 4: such a request lapses when J6 records that the Job has no repositories, so nobody is left
	 * with a to-do that cannot be answered and a new request can be proposed. A Milestone a request adds counts too.
	 */
	@Test
	void anOpenRequestThatNamesCodeLapsesWhenTheJobStartsWithNoRepository() {
		Changes added = new Changes(null, List.of(), List.of(new ChangeRequests.AddedMilestone(UUID.randomUUID(), "Thêm trang",
				500000, LocalDate.parse("2026-12-28"), 2,
				List.of(new ChangeRequests.NewCriterion(UUID.randomUUID(), "Có trang mới", "1. Mở trang.")),
				java.util.Set.of(HandoverObject.CODE))), List.of(), List.of(), List.of());
		ChangeRequests.ChangeRequest request = this.requests.propose(this.job, this.hung, ChangeRequests.Party.MENTOR,
				version(), null, "Thêm mã", Map.<UUID, LocalDate>of(), added);
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_change_request'"
				+ " AND closed_at IS NULL AND account_id = '" + this.lan + "'")).as("the Customer is asked").isOne();

		assertThat(this.funding.tryFund(this.job, this.first, UUID.randomUUID(), 800000)).isPresent();
		assertThat(text("SELECT has_repositories::text FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("false");

		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10))
			.until(() -> "LAPSED".equals(text("SELECT status FROM job.change_request WHERE id = '" + request.id() + "'")));
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key = 'job.answer_change_request'"
				+ " AND closed_at IS NULL AND account_id = '" + this.lan + "'")).as("nothing is left to answer").isZero();
		assertThat(count("SELECT count(*) FROM notification.notification WHERE type = 'job.change_request_lapsed'"
				+ " AND job_id = '" + this.job + "'")).as("both sides are told").isEqualTo(2);
		assertThat(count("SELECT count(*) FROM job.milestone WHERE job_id = '" + this.job + "' AND removed_at IS NULL"))
			.as("nothing was added").isEqualTo(2);
		// A request that names no code is proposed and stays.
		Changes files = new Changes(null, List.of(new MilestoneChange(this.second, null, null, false,
				java.util.Set.of(HandoverObject.FILE, HandoverObject.LINK))), List.of(), List.of(), List.of(), List.of());
		this.requests.propose(this.job, this.hung, ChangeRequests.Party.MENTOR, version(), null, "Thêm tệp",
				Map.<UUID, LocalDate>of(), files);
		assertThat(count("SELECT count(*) FROM job.change_request WHERE job_id = '" + this.job + "' AND status = 'OPEN'"))
			.isOne();
	}

	/** The same request confirmed before the start is in the Agreement in force at J6, so the Job gets repositories. */
	@Test
	void aChangeRequestConfirmedBeforeTheStartGivesTheJobItsRepositories() {
		ChangeRequests.ChangeRequest request = this.requests.propose(this.job, this.hung, ChangeRequests.Party.MENTOR,
				version(), null, "Thêm mã", Map.<UUID, LocalDate>of(), codeOnTheSecondMilestone());
		this.requests.approve(request.id(), this.lan, version());
		this.requests.confirm(request.id(), this.hung, version());
		assertThat(count("SELECT count(*) FROM job.confirmed_agreement WHERE job_id = '" + this.job + "'")).isEqualTo(2);

		assertThat(this.funding.tryFund(this.job, this.first, UUID.randomUUID(), 800000)).isPresent();

		assertThat(text("SELECT has_repositories::text FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("true");
		assertThat(text("SELECT state FROM job.job WHERE id = '" + this.job + "'")).as("it waits for its repositories")
			.isEqualTo("STARTING");
	}

	private Changes codeOnTheSecondMilestone() {
		return new Changes(null, List.of(new MilestoneChange(this.second, null, null, false,
				java.util.Set.of(HandoverObject.CODE, HandoverObject.LINK))), List.of(), List.of(), List.of(), List.of());
	}

	private long version() {
		return count("SELECT version FROM job.job WHERE id = '" + this.job + "'");
	}

	private void waitFor(String sql) {
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> count(sql) == 1);
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

	private String text(String sql) {
		return this.jdbc.sql(sql).query(String.class).single();
	}

}
