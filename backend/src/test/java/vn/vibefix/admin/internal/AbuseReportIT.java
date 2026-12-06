package vn.vibefix.admin.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import vn.vibefix.authz.JobContent;
import vn.vibefix.identity.internal.AdministratorTestSupport;
import vn.vibefix.identity.internal.AdministratorTestSupport.Administrator;
import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.support.HeldCrewJob;
import vn.vibefix.support.IntegrationTest;

/**
 * Story 16.1 (FR-69, FR-60, AD-20, AD-34): users report what they can see, at most 10 a day; ADM-6 queues the
 * reports; taking a report on a chat message or a Work Item note opens a grant on that one item, a takeover
 * ends it at once, and the decision 30 days later; the assignee hides through FR-60, records an action, or
 * dismisses, and the reporter hears the outcome.
 */
class AbuseReportIT extends IntegrationTest {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private ApplicationContext context;

	@Autowired
	private AdminPersonalData personalData;

	private HeldCrewJob world;

	private Administrator ha;

	/** A second Administrator, without a step-up secret: only the first is enrolled through the bootstrap. */
	private UUID quan;

	private UUID post;

	/** The Product of {@link #post}. */
	private UUID postProduct;

	private UUID crewMessage;

	private UUID otherMessage;

	@BeforeEach
	void aRunningJobWithItsRecordsAnOpenJobPostAndTwoAdministrators() {
		this.world = HeldCrewJob.create(this.jdbc, this.clock.instant());
		this.ha = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương");
		this.quan = IdentityTestSupport.insertAccount(this.jdbc, Role.ADMINISTRATOR, null);
		this.jdbc.sql("""
				INSERT INTO identity.administrator_credential (account_id, email, display_name, password_hash,
				    totp_key_version, totp_nonce, totp_ciphertext, created_at)
				VALUES (:id, 'quan.le@vibefix.test', 'Lê Quân', '$argon2id$x', 1, '\\x00'::bytea, '\\x00'::bytea, now())
				""").param("id", this.quan).update();
		Timestamp at = Timestamp.from(this.clock.instant().minus(Duration.ofDays(1)));
		// A Product has exactly one Job: the Open Job Post has a Product of its own, beside the running Job's.
		this.postProduct = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ đặt bàn Quán Mây', 'Đặt bàn.', ARRAY['LOVABLE'], :github, :name, 'User', 'main',
				    '1.0', '1.0', '1.0', now(), now())
				""").param("id", this.postProduct).param("owner", this.world.lan())
			.param("github", java.util.concurrent.ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE))
			.param("name", "lan/so-dat-ban-" + this.postProduct).update();
		this.post = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, version, created_at, updated_at)
				VALUES (:id, :product, :owner, 'OPEN', 'Thêm thanh toán QR', 'Chưa có', 'Có QR', 'Khách', ARRAY['BUG_FIX'],
				    'UNDER_2M', DATE '2026-12-01', '{}'::jsonb, 14, :at, :lapses, 1, :at, :at)
				""").param("id", this.post).param("product", this.postProduct).param("owner", this.world.lan())
			.param("at", at).param("lapses", Timestamp.from(this.clock.instant().plus(Duration.ofDays(10)))).update();
		UUID chat = UUID.randomUUID();
		this.jdbc.sql("INSERT INTO chat.chat (id, job_id, product_id, kind, opened_at) VALUES (:id, :job, :product, 'CREW', :at)")
			.param("id", chat).param("job", this.world.job()).param("product", this.world.product()).param("at", at).update();
		this.crewMessage = message(chat, "Lời lẽ xúc phạm trong nhóm", at);
		this.otherMessage = message(chat, "Tin nhắn khác của nhóm", at);
	}

	@Test
	void aMentorReportsAJobPostAndTheAssigneeHidesItThroughFr60() throws Exception {
		file(this.world.hung(), Role.MENTOR, "JOB_POST", this.post).andExpect(status().isCreated());
		file(this.world.hung(), Role.MENTOR, "JOB_POST", this.post).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("ALREADY_REPORTED"));
		// Whoever reads "Tìm việc" may report what it shows, whatever role they hold elsewhere (Story 20.3); without
		// GitHub linked nobody reads it, so nobody reports it.
		IdentityTestSupport.unlinkGitHub(this.jdbc, this.world.vy());
		file(this.world.vy(), Role.STUDENT, "JOB_POST", this.post).andExpect(status().isNotFound());
		file(this.ha.accountId(), Role.ADMINISTRATOR, "JOB_POST", this.post).andExpect(status().isNotFound());
		// Nobody reports their own content: the Job Post's Customer reads it on "Tìm việc" but cannot report it.
		file(this.world.lan(), Role.CUSTOMER, "JOB_POST", this.post).andExpect(status().isNotFound());
		file(this.world.lan(), Role.CUSTOMER, "PRODUCT", this.postProduct).andExpect(status().isNotFound());
		file(this.world.hung(), Role.MENTOR, "PRODUCT", this.postProduct).andExpect(status().isCreated());

		this.mvc.perform(get("/api/v1/admin/abuse-reports").with(admin(this.ha.accountId())))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.kind == 'JOB_POST')].label").value("Thêm thanh toán QR"))
			.andExpect(jsonPath("$[?(@.kind == 'JOB_POST')].reporterName").value("Đỗ Mạnh Hùng"))
			.andExpect(jsonPath("$[?(@.kind == 'JOB_POST')].status").value("OPEN"))
			.andExpect(jsonPath("$[?(@.kind == 'PRODUCT')].label").value("Sổ đặt bàn Quán Mây"));
		UUID report = reportOf("JOB_POST");
		decide(this.ha.accountId(), report, "HIDE", "Tin tuyển lừa đảo").andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("NOT_ASSIGNED"));
		take(this.ha.accountId(), report).andExpect(jsonPath("$.hideable").value(true))
			.andExpect(jsonPath("$.itemReadable").value(false));
		decide(this.ha.accountId(), report, "HIDE", "Tin tuyển lừa đảo").andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("HIDDEN"))
			.andExpect(jsonPath("$.outcome").value("Đã ẩn tin tuyển."));

		assertThat(count("SELECT count(*) FROM job.job WHERE id = '" + this.post + "' AND hidden_at IS NOT NULL")).isOne();
		assertThat(count("SELECT count(*) FROM notification.notification WHERE type = 'admin.content_hidden' AND account_id = '"
				+ this.world.lan() + "'")).isOne();
		assertThat(count("SELECT count(*) FROM notification.notification WHERE type = 'admin.abuse_report_resolved' AND account_id = '"
				+ this.world.hung() + "'")).isOne();
		assertThat(count("SELECT count(*) FROM audit.audit_entry WHERE action = 'admin.abuse_report_decided'")).isOne();
		decide(this.ha.accountId(), report, "DISMISS", null).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("ALREADY_DECIDED"));
	}

	/** Story 21.1: a recruiting Job is listed, so it and its Product are reportable until recruitment turns off. */
	@Test
	void aRecruitingJobAndItsProductAreReportableWhileListed() throws Exception {
		UUID product = UUID.randomUUID();
		Timestamp at = Timestamp.from(this.clock.instant().minus(Duration.ofDays(1)));
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ thu chi', 'Ghi thu chi.', ARRAY['LOVABLE'], :github, 'lan/so-thu-chi', 'User', 'main',
				    '1.0', '1.0', '1.0', :at, :at)
				""").param("id", product).param("owner", this.world.lan())
			.param("github", java.util.concurrent.ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE)).param("at", at).update();
		UUID job = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, mentor_account_id, selected_application_id,
				    selected_at, recruiting, recruiting_since, open_slots, version, created_at, updated_at)
				VALUES (:id, :product, :owner, 'AGREEMENT', 'Tuyển thêm thành viên', 'Lỗi', 'Đúng', 'Khách', ARRAY['BUG_FIX'],
				    'UNDER_2M', DATE '2026-12-01', '{}'::jsonb, 14, :at, :mentor, :application, :at, true, :at, 1, 3, :at, :at)
				""").param("id", job).param("product", product).param("owner", this.world.lan())
			.param("mentor", this.world.hung()).param("application", UUID.randomUUID()).param("at", at).update();

		file(this.world.minh(), Role.STUDENT, "JOB_POST", job).andExpect(status().isCreated());
		file(this.world.minh(), Role.STUDENT, "PRODUCT", product).andExpect(status().isCreated());

		this.jdbc.sql("UPDATE job.job SET recruiting = false WHERE id = :id").param("id", job).update();
		file(this.world.vy(), Role.STUDENT, "JOB_POST", job).andExpect(status().isNotFound());
		file(this.world.vy(), Role.STUDENT, "PRODUCT", product).andExpect(status().isNotFound());
	}

	/**
	 * Story 21.7 (FR-60, FR-69): a recruitment note is reported against the Mentor while it shows, and it cannot be
	 * hidden, so the Administrator acts on the person, reading the note as it was filed.
	 */
	@Test
	void aShowingRecruitmentNoteIsReportedAgainstTheMentorAndCannotBeHidden() throws Exception {
		UUID job = recruitingJob("Cần người kiểm thử");

		file(this.world.hung(), Role.MENTOR, "RECRUITMENT_NOTE", job).andExpect(status().isNotFound());
		file(this.ha.accountId(), Role.ADMINISTRATOR, "RECRUITMENT_NOTE", job).andExpect(status().isNotFound());
		file(this.world.vy(), Role.STUDENT, "RECRUITMENT_NOTE", job).andExpect(status().isCreated());
		file(this.world.vy(), Role.STUDENT, "RECRUITMENT_NOTE", job).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("ALREADY_REPORTED"));

		assertThat(this.jdbc.sql("""
				SELECT target_id || ' ' || job_id || ' ' || author_account_id || ' ' || label FROM admin.abuse_report
				WHERE kind = 'RECRUITMENT_NOTE'
				""").query(String.class).single())
			.isEqualTo(job + " " + job + " " + this.world.hung() + " Tuyển thêm thành viên");
		UUID report = reportOf("RECRUITMENT_NOTE");
		this.mvc.perform(get("/api/v1/admin/abuse-reports").with(admin(this.ha.accountId())))
			.andExpect(status().isOk())
			.andExpect(content().string(not(containsString("Cần người kiểm thử"))));
		this.mvc.perform(get("/api/v1/admin/abuse-reports/" + report).with(admin(this.ha.accountId())))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.reportedText").value("Cần người kiểm thử"))
			.andExpect(jsonPath("$.authorId").value(this.world.hung().toString()));
		take(this.ha.accountId(), report).andExpect(jsonPath("$.hideable").value(false))
			.andExpect(jsonPath("$.itemReadable").value(false));
		decide(this.ha.accountId(), report, "HIDE", "Ẩn đi").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("NOT_HIDEABLE"));
		decide(this.ha.accountId(), report, "ACTION_TAKEN", null).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ACTION_TAKEN"));

		// The report keeps the note as it read at filing, whatever the Mentor writes afterwards.
		this.jdbc.sql("UPDATE job.job SET recruit_note = 'Đã viết lại' WHERE id = :id").param("id", job).update();
		this.mvc.perform(get("/api/v1/admin/abuse-reports/" + report).with(admin(this.ha.accountId())))
			.andExpect(jsonPath("$.reportedText").value("Cần người kiểm thử"));
		this.personalData.eraseAccount(this.world.hung());
		this.mvc.perform(get("/api/v1/admin/abuse-reports/" + report).with(admin(this.ha.accountId())))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.reportedText").doesNotExist())
			.andExpect(jsonPath("$.authorId").doesNotExist())
			.andExpect(jsonPath("$.label").value("Tuyển thêm thành viên"));
	}

	/** MEN-3 shows the note to a reader with no role and to a former member, never to the Customer or a running member. */
	@Test
	void onlyThoseShownARecruitmentNoteReportIt() throws Exception {
		UUID job = recruitingJob("Cần người kiểm thử");
		UUID picked = IdentityTestSupport.insertAccount(this.jdbc, Role.STUDENT, null);
		UUID member = IdentityTestSupport.insertAccount(this.jdbc, Role.STUDENT, null);
		UUID former = IdentityTestSupport.insertAccount(this.jdbc, Role.STUDENT, null);
		Instant signed = this.clock.instant().minus(Duration.ofDays(3));
		JobContent.crewRow(this.jdbc, job, picked, "ASSIGNED", null, signed);
		JobContent.crewRow(this.jdbc, job, member, "ACTIVE", null, signed);
		JobContent.crewRow(this.jdbc, job, former, "LEFT", this.clock.instant().minus(Duration.ofDays(1)), signed);

		file(this.world.lan(), Role.CUSTOMER, "RECRUITMENT_NOTE", job).andExpect(status().isNotFound());
		file(picked, Role.STUDENT, "RECRUITMENT_NOTE", job).andExpect(status().isNotFound());
		file(member, Role.STUDENT, "RECRUITMENT_NOTE", job).andExpect(status().isNotFound());
		file(former, Role.STUDENT, "RECRUITMENT_NOTE", job).andExpect(status().isCreated());
	}

	/** {@code ProfileReportable}'s person branch: an account with no profile row is named by its GitHub username. */
	@Test
	void aPersonWithNoProfileIsReportableUntilLocked() throws Exception {
		UUID person = IdentityTestSupport.insertAccount(this.jdbc, Role.STUDENT, null);
		String login = this.jdbc.sql("SELECT github_login FROM identity.account WHERE id = :id")
			.param("id", person)
			.query(String.class)
			.single();

		file(this.world.vy(), Role.STUDENT, "USER", person).andExpect(status().isCreated());
		// The username lookup reads every account with or without a profile, so it finds this one too.
		fileByLogin(this.world.hung(), Role.MENTOR, login).andExpect(status().isCreated());
		assertThat(this.jdbc.sql("SELECT label FROM admin.abuse_report WHERE kind = 'USER' AND target_id = :id")
			.param("id", person)
			.query(String.class)
			.list()).containsExactly("@" + login, "@" + login);

		IdentityTestSupport.lock(this.jdbc, person, "Vi phạm");
		file(this.world.minh(), Role.STUDENT, "USER", person).andExpect(status().isNotFound());
		fileByLogin(this.world.lan(), Role.CUSTOMER, login).andExpect(status().isNotFound());
	}

	private ResultActions fileByLogin(UUID account, Role role, String login) throws Exception {
		return this.mvc.perform(post("/api/v1/abuse-reports").with(as(account, role)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"kind\":\"USER\",\"targetLogin\":\"" + login + "\",\"reason\":\"Mạo danh\"}"));
	}

	/** No note, a note no longer shown, or a hidden Job: nothing to report, as for any other kind. */
	@Test
	void aRecruitmentNoteThatDoesNotShowIsNotReportable() throws Exception {
		UUID silent = recruitingJob(null);
		file(this.world.vy(), Role.STUDENT, "RECRUITMENT_NOTE", silent).andExpect(status().isNotFound());
		file(this.world.vy(), Role.STUDENT, "RECRUITMENT_NOTE", this.post).andExpect(status().isNotFound());

		UUID closed = recruitingJob("Cần người kiểm thử");
		this.jdbc.sql("UPDATE job.job SET recruiting = false WHERE id = :id").param("id", closed).update();
		file(this.world.vy(), Role.STUDENT, "RECRUITMENT_NOTE", closed).andExpect(status().isNotFound());

		UUID hidden = recruitingJob("Cần người kiểm thử");
		this.jdbc.sql("UPDATE job.job SET hidden_at = now(), hidden_reason = 'Vi phạm' WHERE id = :id")
			.param("id", hidden)
			.update();
		file(this.world.vy(), Role.STUDENT, "RECRUITMENT_NOTE", hidden).andExpect(status().isNotFound());

		file(this.world.vy(), Role.STUDENT, "RECRUITMENT_NOTE", UUID.randomUUID()).andExpect(status().isNotFound());
		assertThat(count("SELECT count(*) FROM admin.abuse_report WHERE kind = 'RECRUITMENT_NOTE'")).isZero();
	}

	/** An Agreement Job of a Product of its own, with Hùng recruiting one member. */
	private UUID recruitingJob(String note) {
		UUID product = UUID.randomUUID();
		Timestamp at = Timestamp.from(this.clock.instant().minus(Duration.ofDays(1)));
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ thu chi', 'Ghi thu chi.', ARRAY['LOVABLE'], :github, :name, 'User', 'main',
				    '1.0', '1.0', '1.0', :at, :at)
				""").param("id", product).param("owner", this.world.lan())
			.param("github", java.util.concurrent.ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE))
			.param("name", "lan/so-" + product).param("at", at).update();
		UUID job = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, mentor_account_id, selected_application_id,
				    selected_at, recruiting, recruiting_since, open_slots, recruit_note, version, created_at, updated_at)
				VALUES (:id, :product, :owner, 'AGREEMENT', 'Tuyển thêm thành viên', 'Lỗi', 'Đúng', 'Khách', ARRAY['BUG_FIX'],
				    'UNDER_2M', DATE '2026-12-01', '{}'::jsonb, 14, :at, :mentor, :application, :at, true, :at, 1, :note, 3, :at, :at)
				""").param("id", job).param("product", product).param("owner", this.world.lan())
			.param("mentor", this.world.hung()).param("application", UUID.randomUUID()).param("at", at).param("note", note)
			.update();
		return job;
	}

	@Test
	void aChatReportGrantsTheAssigneeThatOneMessageUntilThirtyDaysAfterTheDecision() throws Exception {
		file(this.world.lan(), Role.CUSTOMER, "CREW_CHAT_MESSAGE", this.crewMessage).andExpect(status().isNotFound());
		file(this.world.vy(), Role.STUDENT, "CREW_CHAT_MESSAGE", this.crewMessage).andExpect(status().isCreated());
		UUID report = reportOf("CREW_CHAT_MESSAGE");
		this.mvc.perform(get("/api/v1/admin/abuse-reports").with(admin(this.ha.accountId())))
			.andExpect(status().isOk())
			.andExpect(content().string(not(containsString("Lời lẽ xúc phạm"))));
		message(this.ha.accountId(), this.crewMessage).andExpect(status().isNotFound());

		take(this.ha.accountId(), report).andExpect(jsonPath("$.itemReadable").value(true))
			.andExpect(jsonPath("$.hideable").value(false));
		message(this.ha.accountId(), this.crewMessage).andExpect(status().isOk())
			.andExpect(jsonPath("$.body").value("Lời lẽ xúc phạm trong nhóm"));
		message(this.ha.accountId(), this.otherMessage).andExpect(status().isNotFound());
		this.mvc.perform(get("/api/v1/boards/" + this.world.job() + "/crew-chat/messages").with(admin(this.ha.accountId())))
			.andExpect(status().isNotFound());
		assertThat(count("SELECT count(*) FROM audit.audit_entry WHERE action = 'chat.admin_read' AND actor_account_id = '"
				+ this.ha.accountId() + "'")).isOne();

		take(this.quan, report);
		message(this.ha.accountId(), this.crewMessage).andExpect(status().isNotFound());
		message(this.quan, this.crewMessage).andExpect(status().isOk());
		decide(this.quan, report, "HIDE", "Ẩn đi").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("NOT_HIDEABLE"));
		decide(this.quan, report, "ACTION_TAKEN", null).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ACTION_TAKEN"));
		assertThat(count("SELECT count(*) FROM notification.notification WHERE type = 'admin.abuse_report_resolved' AND account_id = '"
				+ this.world.vy() + "'")).isOne();

		this.clock.advance(Duration.ofDays(29));
		message(this.quan, this.crewMessage).andExpect(status().isOk());
		this.clock.advance(Duration.ofDays(2));
		message(this.quan, this.crewMessage).andExpect(status().isNotFound());
	}

	/**
	 * Story 24.2 (FR-69, AD-8): the Board is retired, so no new report may name a Work Item note -- and the ones
	 * filed before it stay in ADM-7, labelled by their kind. No migration deletes them and the column still accepts
	 * the kind, so the Administrator who has to decide such a report must still be able to read its queue row.
	 */
	@Test
	void aWorkItemNoteIsNoLongerReportableAndTheOnesFiledBeforeStay() throws Exception {
		UUID filedBefore = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO admin.abuse_report (id, reporter_account_id, kind, target_id, job_id, product_id, label,
				    reason, status, created_at)
				VALUES (:id, :reporter, 'WORK_ITEM_NOTE', :target, :job, :product, 'SDB-1 Sửa trang đặt bàn',
				    'Lời lẽ xúc phạm', 'OPEN', :at)
				""").param("id", filedBefore).param("reporter", this.world.minh()).param("target", UUID.randomUUID())
			.param("job", this.world.job()).param("product", this.world.product())
			.param("at", Timestamp.from(this.clock.instant().minus(Duration.ofDays(3))))
			.update();

		file(this.world.minh(), Role.STUDENT, "WORK_ITEM_NOTE", UUID.randomUUID()).andExpect(status().isBadRequest());

		this.mvc.perform(get("/api/v1/admin/abuse-reports").with(admin(this.ha.accountId())))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.kind == 'WORK_ITEM_NOTE')].label").value("SDB-1 Sửa trang đặt bàn"));
		this.mvc.perform(get("/api/v1/admin/abuse-reports/" + filedBefore).with(admin(this.ha.accountId())))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.kind").value("WORK_ITEM_NOTE"))
			// ContentHiding knows no such kind, so ADM-6 offers no hide on it.
			.andExpect(jsonPath("$.hideable").value(false));
	}

	@Test
	void ratingsAndPublicProfilesAreReportableAndTheDailyLimitHolds() throws Exception {
		UUID rating = this.world.rating(this.jdbc, this.world.vy(), this.clock.instant().minus(Duration.ofDays(2)));
		file(this.world.minh(), Role.STUDENT, "RATING", rating).andExpect(status().isCreated());
		file(this.world.vy(), Role.STUDENT, "USER", this.world.hung()).andExpect(status().isCreated());
		file(this.world.vy(), Role.STUDENT, "USER", this.world.vy()).andExpect(status().isNotFound());
		String minh = this.jdbc.sql("SELECT github_login FROM identity.account WHERE id = :id")
			.param("id", this.world.minh())
			.query(String.class)
			.single();
		this.mvc.perform(post("/api/v1/abuse-reports").with(as(this.world.hung(), Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"kind\":\"USER\",\"targetLogin\":\"" + minh + "\",\"reason\":\"Mạo danh\"}"))
			.andExpect(status().isCreated());
		assertThat(count("SELECT count(*) FROM admin.abuse_report WHERE kind = 'USER' AND target_id = '" + this.world.minh() + "'"))
			.isOne();
		this.mvc.perform(post("/api/v1/abuse-reports").with(as(this.world.hung(), Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"kind\":\"RATING\",\"targetLogin\":\"" + minh + "\",\"reason\":\"Sai loại\"}"))
			.andExpect(status().isBadRequest());
		// Story 24.2 and Story 24.1: the Board and the Documentation Space are retired, so neither WORK_ITEM_NOTE nor
		// PAGE is a kind of reportable content at all; an unknown kind is refused before anything is looked up.
		file(this.world.vy(), Role.STUDENT, "WORK_ITEM_NOTE", UUID.randomUUID()).andExpect(status().isBadRequest());
		file(this.world.vy(), Role.STUDENT, "PAGE", UUID.randomUUID()).andExpect(status().isBadRequest());

		for (int i = 0; i < 9; i++) {
			this.jdbc.sql("""
					INSERT INTO admin.abuse_report (id, reporter_account_id, kind, target_id, label, reason, status, created_at)
					VALUES (:id, :reporter, 'USER', :target, 'Ai đó', 'Spam', 'OPEN', :now)
					""").param("id", UUID.randomUUID()).param("reporter", this.world.vy()).param("target", UUID.randomUUID())
				.param("now", Timestamp.from(this.clock.instant())).update();
		}
		file(this.world.vy(), Role.STUDENT, "CREW_CHAT_MESSAGE", this.otherMessage).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.reason").value("ABUSE_REPORT_LIMIT"))
			.andExpect(header().exists("Retry-After"));
		this.clock.advance(Duration.ofDays(1));
		file(this.world.vy(), Role.STUDENT, "CREW_CHAT_MESSAGE", this.otherMessage).andExpect(status().isCreated());
	}

	private ResultActions file(UUID account, Role role, String kind, UUID target) throws Exception {
		return this.mvc.perform(post("/api/v1/abuse-reports").with(as(account, role)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"kind\":\"" + kind + "\",\"targetId\":\"" + target + "\",\"reason\":\"Vi phạm quy định\"}"));
	}

	/** Story 22.3 (AD-19, A-17): an Administrator linked to the reporter or the reported account does not take the report. */
	@Test
	void anAdministratorLinkedToTheReporterCannotTakeTheReportAndAnotherCan() throws Exception {
		file(this.world.hung(), Role.MENTOR, "JOB_POST", this.post).andExpect(status().isCreated());
		UUID report = reportOf("JOB_POST");
		linkToAdministrator(this.world.hung());

		this.mvc.perform(post("/api/v1/admin/abuse-reports/" + report + "/take").with(admin(this.ha.accountId())).with(csrf()))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.code").value("GUARD_FAILED"))
			.andExpect(jsonPath("$.reason").value("CONFLICT_OF_INTEREST"));

		assertThat(count("SELECT count(*) FROM audit.audit_entry WHERE action = 'admin.take_conflict_refused'")).isOne();
		assertThat(count("SELECT count(*) FROM admin.abuse_report WHERE assigned_admin_id IS NOT NULL")).isZero();
		take(this.quan, report);
	}

	/** Hùng wrote the message Vy reported: Vy, the reporter, is linked to nobody. */
	@Test
	void anAdministratorLinkedToTheAuthorOfWhatWasReportedCannotTakeTheReport() throws Exception {
		file(this.world.vy(), Role.STUDENT, "CREW_CHAT_MESSAGE", this.crewMessage).andExpect(status().isCreated());
		UUID report = reportOf("CREW_CHAT_MESSAGE");
		linkToAdministrator(this.world.hung());

		this.mvc.perform(post("/api/v1/admin/abuse-reports/" + report + "/take").with(admin(this.ha.accountId())).with(csrf()))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("CONFLICT_OF_INTEREST"));
		assertThat(count("SELECT count(*) FROM admin.abuse_report WHERE assigned_admin_id IS NOT NULL")).isZero();
	}

	@Test
	void anAdministratorLinkedToAReportedPersonCannotTakeTheReport() throws Exception {
		UUID person = IdentityTestSupport.insertAccount(this.jdbc, Role.STUDENT, null);
		file(this.world.vy(), Role.STUDENT, "USER", person).andExpect(status().isCreated());
		UUID report = reportOf("USER");
		linkToAdministrator(person);

		this.mvc.perform(post("/api/v1/admin/abuse-reports/" + report + "/take").with(admin(this.ha.accountId())).with(csrf()))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("CONFLICT_OF_INTEREST"));
		assertThat(count("SELECT count(*) FROM admin.abuse_report WHERE assigned_admin_id IS NOT NULL")).isZero();
	}

	/** The Administrator Hà Phương and {@code person} come to share a person-link signal. */
	private void linkToAdministrator(UUID person) {
		for (UUID holder : List.of(this.ha.accountId(), person)) {
			this.jdbc.sql("""
					INSERT INTO identity.person_signal (id, account_id, kind, source, hmac, key_version, recorded_at)
					VALUES (:id, :account, 'EMAIL', 'GOOGLE_EMAIL', :hmac, 1, now())
					""").param("id", UUID.randomUUID()).param("account", holder).param("hmac", "ab".repeat(32)).update();
		}
	}

	private ResultActions take(UUID admin, UUID report) throws Exception {
		return this.mvc.perform(post("/api/v1/admin/abuse-reports/" + report + "/take").with(admin(admin)).with(csrf()))
			.andExpect(status().isOk());
	}

	private ResultActions decide(UUID admin, UUID report, String action, String hideReason) throws Exception {
		String hide = hideReason == null ? "" : ",\"hideReason\":\"" + hideReason + "\"";
		return this.mvc.perform(post("/api/v1/admin/abuse-reports/" + report + "/decision").with(admin(admin)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"action\":\"" + action + "\",\"outcome\":\"Đã ẩn tin tuyển.\"" + hide + "}"));
	}

	private ResultActions message(UUID admin, UUID message) throws Exception {
		return this.mvc.perform(get("/api/v1/chat-messages/" + message).with(admin(admin)));
	}

	private UUID reportOf(String kind) {
		return this.jdbc.sql("SELECT id FROM admin.abuse_report WHERE kind = :kind").param("kind", kind).query(UUID.class).single();
	}

	private UUID message(UUID chat, String body, Timestamp at) {
		UUID id = UUID.randomUUID();
		this.jdbc.sql("INSERT INTO chat.message (id, chat_id, author_account_id, body, sent_at) VALUES (:id, :chat, :author, :body, :at)")
			.param("id", id).param("chat", chat).param("author", this.world.hung()).param("body", body).param("at", at).update();
		return id;
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

	private RequestPostProcessor admin(UUID account) {
		return IdentityTestSupport.signedIn(this.sessions, account, Role.ADMINISTRATOR, this.clock.instant());
	}

	private RequestPostProcessor as(UUID account, Role role) {
		return IdentityTestSupport.signedIn(this.sessions, account, role, this.clock.instant());
	}

}
