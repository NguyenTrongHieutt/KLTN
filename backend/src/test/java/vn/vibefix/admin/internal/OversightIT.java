package vn.vibefix.admin.internal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import vn.vibefix.audit.AuditActor;
import vn.vibefix.audit.AuditEntry;
import vn.vibefix.audit.AuditLog;
import vn.vibefix.audit.AuditObject;
import vn.vibefix.identity.internal.AdministratorTestSupport;
import vn.vibefix.identity.internal.AdministratorTestSupport.Administrator;
import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestPeople;

/**
 * ADM-5 and ADM-8 (FR-63, FR-68, SG-28): Jobs filter by state, overdue, and frozen with their Milestones
 * and people; the Audit Log filters by Job (carried or named) and by user (acting or named).
 */
class OversightIT extends IntegrationTest {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private ApplicationContext context;

	@Autowired
	private AuditLog auditLog;

	@Autowired
	private TransactionTemplate transactions;

	private UUID lan;

	private UUID hung;

	@Test
	void jobsFilterByStateOverdueAndFrozenAndTheAuditLogByJobAndUser() throws Exception {
		Administrator ha = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương");
		world();
		UUID overdue = job("ACTIVE", false);
		milestone(overdue, "FUNDED", true);
		UUID frozen = job("ACTIVE", true);
		milestone(frozen, "FUNDED", false);
		UUID open = job("OPEN", false);

		this.mvc.perform(get("/api/v1/admin/jobs").with(admin(ha))).andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(3));
		this.mvc.perform(get("/api/v1/admin/jobs").param("flag", "OVERDUE").with(admin(ha)))
			.andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.items[0].id").value(overdue.toString()))
			.andExpect(jsonPath("$.items[0].customerName").value("Nguyễn Thị Lan"))
			.andExpect(jsonPath("$.items[0].mentorName").value("Đỗ Mạnh Hùng"))
			.andExpect(jsonPath("$.items[0].milestones[0].number").value(1))
			.andExpect(jsonPath("$.items[0].milestones[0].overdueSince").isNotEmpty());
		this.mvc.perform(get("/api/v1/admin/jobs").param("flag", "FROZEN").with(admin(ha)))
			.andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.items[0].id").value(frozen.toString()));
		this.mvc.perform(get("/api/v1/admin/jobs").param("state", "OPEN").with(admin(ha)))
			.andExpect(jsonPath("$.items[0].id").value(open.toString()));
		this.mvc.perform(get("/api/v1/admin/jobs").param("state", "NOPE").with(admin(ha))).andExpect(status().isBadRequest());
		this.mvc.perform(get("/api/v1/admin/jobs/" + frozen).with(admin(ha))).andExpect(status().isOk())
			.andExpect(jsonPath("$.frozen").value(true));

		this.transactions.executeWithoutResult(status -> {
			this.auditLog.record(AuditEntry.of(AuditActor.user(this.hung), "job.milestone_submitted",
					AuditObject.of("job.milestone", UUID.randomUUID())).forJob(overdue));
			this.auditLog.record(AuditEntry.of(AuditActor.user(ha.accountId()), "dispute.dispute_taken",
					AuditObject.of("job.job", frozen)));
			this.auditLog.record(AuditEntry.of(AuditActor.system(), "identity.account_locked",
					AuditObject.of("identity.account", this.lan)));
		});
		this.mvc.perform(get("/api/v1/admin/audit").param("jobId", overdue.toString()).with(admin(ha)))
			.andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.items[0].action").value("job.milestone_submitted"))
			.andExpect(jsonPath("$.items[0].actorName").value("Đỗ Mạnh Hùng"));
		this.mvc.perform(get("/api/v1/admin/audit").param("jobId", frozen.toString()).with(admin(ha)))
			.andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.items[0].actorName").value("Hà Phương"));
		this.mvc.perform(get("/api/v1/admin/audit").param("accountId", this.lan.toString()).with(admin(ha)))
			.andExpect(jsonPath("$.items[?(@.action == 'identity.account_locked')].system").value(true));
		this.mvc.perform(get("/api/v1/admin/audit").param("accountId", this.hung.toString()).with(admin(ha)))
			.andExpect(jsonPath("$.items[?(@.action == 'job.milestone_submitted')]").isNotEmpty());
	}

	/**
	 * Story 21.7 (AD-8): the entries of the retired Teams stay in {@code audit}, and ADM-8 shows them as raw codes, as
	 * it shows any action. None ever named a Job: a member's own entry is found by their account too, and a system
	 * release, which names only the Team, on the unfiltered list.
	 */
	@Test
	void anOldTeamEntryStaysListedAsItsRawCode() throws Exception {
		Administrator ha = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương");
		world();
		this.transactions.executeWithoutResult(status -> {
			this.auditLog.record(AuditEntry.of(AuditActor.user(this.hung), "team.member_left",
					AuditObject.of("team.team", UUID.randomUUID())));
			this.auditLog.record(AuditEntry.of(AuditActor.system(), "team.member_released",
					AuditObject.of("team.team", UUID.randomUUID())));
		});

		this.mvc.perform(get("/api/v1/admin/audit").param("accountId", this.hung.toString()).with(admin(ha)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[?(@.action == 'team.member_left')].actorName").value("Đỗ Mạnh Hùng"));
		this.mvc.perform(get("/api/v1/admin/audit").with(admin(ha)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[?(@.action == 'team.member_left')]").isNotEmpty())
			.andExpect(jsonPath("$.items[?(@.action == 'team.member_released')].system").value(true));
	}

	/**
	 * Story 22.4 (AD-8, SG-63): the entries of the retired Crew Terms and share Team Issues stay in {@code audit}, and ADM-8
	 * lists them as raw codes with their objects: an Administrator's old read of a Job's Crew Terms is found by the Job and
	 * by the Administrator.
	 */
	@Test
	void anOldCrewTermsReadAndAnOldShareIssueEntryStayListedAsTheirRawCodes() throws Exception {
		Administrator ha = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương");
		world();
		UUID job = job("ACTIVE", false);
		UUID issue = UUID.randomUUID();
		this.transactions.executeWithoutResult(status -> {
			this.auditLog.record(AuditEntry.of(AuditActor.user(ha.accountId()), "job.admin_read",
					AuditObject.of("job.crew_terms_version", job)).forJob(job));
			this.auditLog.record(AuditEntry.of(AuditActor.user(this.hung), "dispute.team_issue_answered",
					AuditObject.of("dispute.team_issue", issue)).forJob(job));
		});

		this.mvc.perform(get("/api/v1/admin/audit").param("jobId", job.toString()).with(admin(ha)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(2))
			.andExpect(jsonPath("$.items[?(@.action == 'job.admin_read')].objects[0].type").value("job.crew_terms_version"))
			.andExpect(jsonPath("$.items[?(@.action == 'dispute.team_issue_answered')].actorName").value("Đỗ Mạnh Hùng"));
		this.mvc.perform(get("/api/v1/admin/audit").param("accountId", ha.accountId().toString()).with(admin(ha)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[?(@.action == 'job.admin_read')].objects[0].id").value(job.toString()));
	}

	private void world() {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.jdbc.sql("""
				INSERT INTO identity.profile (account_id, kind, display_name, contact_email, updated_at)
				VALUES (:id, 'INDIVIDUAL', 'Nguyễn Thị Lan', 'lan@example.com', now())
				""").param("id", this.lan).update();
		this.hung = TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng",
				List.of(TestPeople.REACT), "React");
	}

	/** A Product of Lan's; a Product has exactly one Job, so each Job a test inserts needs its own. */
	private UUID product() {
		UUID id = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ đặt bàn', 'Đặt bàn.', ARRAY['LOVABLE'], :github, :fullName, 'User', 'main',
				    '1.0', '1.0', '1.0', now(), now())
				""").param("id", id).param("owner", this.lan)
			.param("github", ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE))
			.param("fullName", "lan/so-dat-ban-" + id).update();
		return id;
	}

	private UUID job(String state, boolean frozen) {
		UUID job = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, mentor_account_id,
				    selected_application_id, selected_at, version, created_at, updated_at, frozen_at)
				VALUES (:id, :product, :owner, :state, 'Đánh giá sổ đặt bàn', 'Lỗi', 'Đúng', 'Khách', ARRAY['ASSESSMENT'],
				    'UNDER_2M', DATE '2026-12-01', '{}'::jsonb, 14, :now, :lapses, :mentor, :application, :selected, 6, :now,
				    :now, :frozen)
				""")
			.param("id", job)
			.param("product", product())
			.param("owner", this.lan)
			.param("state", state)
			.param("mentor", "OPEN".equals(state) ? null : this.hung)
			.param("application", "OPEN".equals(state) ? null : UUID.randomUUID())
			.param("now", now)
			.param("lapses", Timestamp.from(this.clock.instant().plus(Duration.ofDays(14))))
			.param("selected", "OPEN".equals(state) ? null : now)
			.param("frozen", frozen ? now : null)
			.update();
		return job;
	}

	private void milestone(UUID job, String state, boolean overdue) {
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.milestone (id, job_id, position, title, price_vnd, due_on, revision_rounds, created_at, state,
				    funded_at, overdue_since)
				VALUES (:id, :job, 0, 'Sửa lỗi', 800000, DATE '2026-01-20', 2, :now, :state, :now, :overdue)
				""")
			.param("id", UUID.randomUUID())
			.param("job", job)
			.param("state", state)
			.param("now", now)
			.param("overdue", overdue ? now : null)
			.update();
	}

	private RequestPostProcessor admin(Administrator administrator) {
		return IdentityTestSupport.signedIn(this.sessions, administrator.accountId(), Role.ADMINISTRATOR, this.clock.instant());
	}

}
