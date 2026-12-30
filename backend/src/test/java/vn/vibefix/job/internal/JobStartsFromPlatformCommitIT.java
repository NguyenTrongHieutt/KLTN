package vn.vibefix.job.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.job.MilestoneFunding;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestPeople;

/**
 * Story 26.7 (AD-50 fact 2, R86, R87): a Job whose Product has no linked repository and whose Agreement names "Mã
 * nguồn" on a Milestone starts with repositories. J6 records it, the Job waits in Starting, and repo starts a Setup
 * that copies no Source Repository (its GitHub side is JobSetupIT's). A Job that names no code still starts with none
 * (JobWithoutRepositoriesIT).
 */
class JobStartsFromPlatformCommitIT extends IntegrationTest {

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private MilestoneFunding funding;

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
	void aJobInAgreementThatNamesCodeWithNoLinkedRepository() {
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
				VALUES (:id, :product, :owner, 'AGREEMENT', 'Thêm trang báo cáo', 'Chưa có', 'Có báo cáo', 'Khách',
				    ARRAY['NEW_FEATURE'], 'UNDER_2M', DATE '2026-12-20', '{}'::jsonb, 14, :now, :now, :mentor, :application,
				    :now, 3, :now, :now, 1)
				""").param("id", this.job).param("product", product).param("owner", this.lan).param("mentor", this.hung)
			.param("application", UUID.randomUUID()).param("now", now).update();
		this.first = UUID.randomUUID();
		this.second = UUID.randomUUID();
		String content = """
				{"scope":"Thêm trang báo cáo","priceVnd":1600000,"codeJob":false,"assessment":false,"skills":[],"externalAccess":[],
				 "milestones":[
				   {"id":"%s","title":"Bản nháp","priceVnd":800000,"dueOn":"2026-12-10","revisionRounds":2,"objects":["CODE"],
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
		for (Object[] milestone : List.of(new Object[] { this.first, 0, "{CODE}" }, new Object[] { this.second, 1, "{LINK}" })) {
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
	void j6GivesTheJobRepositoriesFromTheCodeItsAgreementNames() throws Exception {
		assertThat(this.funding.refusal(this.job, this.first)).as("nothing refuses the funding").isNull();
		assertThat(this.funding.tryFund(this.job, this.first, UUID.randomUUID(), 800000)).isPresent();

		assertThat(text("SELECT has_repositories::text FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("true");
		assertThat(text("SELECT state FROM job.job WHERE id = '" + this.job + "'")).as("J7 waits for the repositories")
			.isEqualTo("STARTING");
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10))
			.until(() -> count("SELECT count(*) FROM repo.job_setup WHERE job_id = '" + this.job + "'") == 1);
		assertThat(text("SELECT seeded || ' ' || status || ' ' || assessment || ' ' || customer_read FROM repo.job_setup"
				+ " WHERE job_id = '" + this.job + "'")).as("no Source to check and nothing to confirm; the read starts off")
			.isEqualTo("true RUNNING false false");
		assertThat(count("SELECT count(*) FROM audit.audit_entry WHERE action = 'repo.setup_not_needed' AND job_id = '"
				+ this.job + "'")).isZero();
		this.mvc.perform(get("/api/v1/jobs/{id}/setup", this.job)
			.with(IdentityTestSupport.signedIn(this.sessions, this.hung, Role.MENTOR, this.clock.instant())))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.seeded").value(true))
			.andExpect(jsonPath("$.steps.length()").value(3));
		// R82: the link is fixed once the Agreement is complete, so the Job never changes shape after it started.
		this.mvc.perform(delete("/api/v1/jobs/{id}/repository", this.job)
			.with(IdentityTestSupport.signedIn(this.sessions, this.lan, Role.CUSTOMER, this.clock.instant())).with(csrf()))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("REPOSITORY_LINK_FIXED"));
	}

	/**
	 * R86 (independent review, finding 5): an Assessment Job never starts from a platform commit, whatever its
	 * Agreement holds. With no link it has no repository at all, and is Active at once.
	 */
	@Test
	void anAssessmentJobWithNoLinkGetsNoRepositoriesWhateverItsAgreementNames() {
		this.jdbc.sql("UPDATE job.job SET job_types = ARRAY['ASSESSMENT']::TEXT[] WHERE id = :id").param("id", this.job).update();

		assertThat(this.funding.tryFund(this.job, this.first, UUID.randomUUID(), 800000)).isPresent();

		assertThat(text("SELECT has_repositories::text FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("false");
		assertThat(text("SELECT state FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("ACTIVE");
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10))
			.until(() -> count("SELECT count(*) FROM audit.audit_entry WHERE action = 'repo.setup_not_needed' AND job_id = '"
					+ this.job + "'") == 1);
		assertThat(count("SELECT count(*) FROM repo.job_setup WHERE job_id = '" + this.job + "'")).isZero();
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

	private String text(String sql) {
		return this.jdbc.sql(sql).query(String.class).single();
	}

}
