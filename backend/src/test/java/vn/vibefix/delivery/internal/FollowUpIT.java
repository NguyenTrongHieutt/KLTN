package vn.vibefix.delivery.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.jayway.jsonpath.JsonPath;

import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.job.JobTransitioned;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestPeople;
import vn.vibefix.support.TestProducts;

/**
 * FR-11, FR-9: M5 on an Assessment Job opens the Mentor's follow-up to-do; the Mentor drafts follow-up
 * Jobs, each naming in their own words the recommendation it follows, and submits them; the Customer opens
 * each as a Draft Job Post or discards it, and nothing is published without their own J1. Nothing reads a
 * Page: the Documentation Space is retired (Story 24.1).
 */
class FollowUpIT extends IntegrationTest {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private DeliveryListeners listeners;

	private UUID lan;

	private UUID hung;

	private UUID vy;

	@Test
	void theMentorDraftsFromTheAcceptedHandoverAndTheCustomerOpensOrDiscards() throws Exception {
		people();
		UUID job = job("ACCEPTED");
		this.listeners.onAssessmentAccepted(new JobTransitioned(UUID.randomUUID(), UUID.randomUUID(), job, "M5", "USER",
				"SUBMITTED", "ACCEPTED", 9, 1, Map.of()));
		await().atMost(Duration.ofSeconds(10)).until(() -> openTodo("delivery.draft_follow_ups", this.hung, job));

		read(this.hung, Role.MENTOR, job).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(true))
			.andExpect(jsonPath("$.skillIds[0]").value(TestPeople.REACT));
		read(this.vy, Role.STUDENT, job).andExpect(status().isNotFound());
		this.mvc
			.perform(post("/api/v1/boards/" + job + "/follow-ups").with(as(this.hung, Role.MENTOR))
				.with(csrf())
				.contentType(MediaType.APPLICATION_JSON)
				.content(content("   ", "Không có đề xuất", "BUG_FIX")))
			.andExpect(status().isBadRequest());
		this.mvc
			.perform(post("/api/v1/boards/" + job + "/follow-ups").with(as(this.hung, Role.MENTOR))
				.with(csrf())
				.contentType(MediaType.APPLICATION_JSON)
				.content(content("Đ".repeat(501), "Đề xuất quá dài", "BUG_FIX")))
			.andExpect(status().isBadRequest());
		create(this.lan, Role.CUSTOMER, job, 1, "Không được").andExpect(status().isForbidden())
			.andExpect(jsonPath("$.reason").value("MENTOR_ONLY"));

		create(this.hung, Role.MENTOR, job, 1, "Sửa lỗi đặt trùng bàn").andExpect(status().isCreated())
			.andExpect(jsonPath("$.followUps[0].recommendationText").value("Đề xuất số 1"));
		String body = create(this.hung, Role.MENTOR, job, 3, "Hướng dẫn nhân viên").andExpect(status().isCreated())
			.andExpect(jsonPath("$.followUps.length()").value(2))
			.andReturn()
			.getResponse()
			.getContentAsString();
		String second = JsonPath.read(body, "$.followUps[1].id");
		String extra = JsonPath.read(create(this.hung, Role.MENTOR, job, 2, "Nhắc lịch").andReturn().getResponse()
			.getContentAsString(), "$.followUps[2].id");
		this.mvc.perform(delete("/api/v1/follow-ups/" + extra).with(as(this.hung, Role.MENTOR)).with(csrf()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.followUps.length()").value(2));
		this.mvc.perform(put("/api/v1/follow-ups/" + second).with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content(content("Đề xuất số 3", "Viết hướng dẫn cho nhân viên", "DOCUMENTATION")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.followUps[1].title").value("Viết hướng dẫn cho nhân viên"));
		read(this.lan, Role.CUSTOMER, job).andExpect(jsonPath("$.followUps.length()").value(0))
			.andExpect(jsonPath("$.submitted").value(false));

		submit(this.hung, job).andExpect(status().isOk()).andExpect(jsonPath("$.submitted").value(true));
		submit(this.hung, job).andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("FOLLOW_UPS_SUBMITTED"));
		create(this.hung, Role.MENTOR, job, 2, "Muộn").andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("FOLLOW_UPS_SUBMITTED"));
		assertThat(openTodo("delivery.draft_follow_ups", this.hung, job)).isFalse();
		assertThat(openTodo("delivery.approve_follow_ups", this.lan, job)).isTrue();
		assertThat(this.jdbc.sql("""
				SELECT params ->> 'n' FROM notification.notification WHERE type = 'delivery.follow_up_drafts_ready'
				""").query(String.class).single()).isEqualTo("2");

		String customerView = read(this.lan, Role.CUSTOMER, job).andExpect(jsonPath("$.followUps.length()").value(2))
			.andReturn()
			.getResponse()
			.getContentAsString();
		String first = JsonPath.read(customerView, "$.followUps[0].id");
		this.mvc.perform(post("/api/v1/follow-ups/" + first + "/open").with(as(this.hung, Role.MENTOR)).with(csrf()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.reason").value("CUSTOMER_ONLY"));
		String opened = this.mvc.perform(post("/api/v1/follow-ups/" + first + "/open").with(as(this.lan, Role.CUSTOMER))
			.with(csrf())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		String draft = JsonPath.read(opened, "$.draftJobId");
		assertThat(this.jdbc.sql("""
				SELECT state || ':' || title || ':' || array_to_string(job_types, ',') || ':' || (problem IS NOT NULL)
				FROM job.job WHERE id = :id
				""").param("id", UUID.fromString(draft)).query(String.class).single())
			.isEqualTo("DRAFT:Sửa lỗi đặt trùng bàn:BUG_FIX:true");
		assertOnItsOwnProductWithNoRepository(job, UUID.fromString(draft));
		this.mvc.perform(post("/api/v1/follow-ups/" + first + "/open").with(as(this.lan, Role.CUSTOMER)).with(csrf()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("FOLLOW_UP_NOT_AWAITING"));
		assertThat(openTodo("delivery.approve_follow_ups", this.lan, job)).isTrue();
		this.mvc.perform(post("/api/v1/follow-ups/" + second + "/discard").with(as(this.lan, Role.CUSTOMER)).with(csrf()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.followUps[0].status").value("OPENED"))
			.andExpect(jsonPath("$.followUps[0].draftJobId").value(draft))
			.andExpect(jsonPath("$.followUps[1].status").value("DISCARDED"));
		assertThat(openTodo("delivery.approve_follow_ups", this.lan, job)).isFalse();
	}

	@Test
	void nothingIsDraftedBeforeTheHandoverIsAccepted() throws Exception {
		people();
		UUID job = job("SUBMITTED");
		this.listeners.onAssessmentAccepted(new JobTransitioned(UUID.randomUUID(), UUID.randomUUID(), job, "M5", "USER",
				"SUBMITTED", "ACCEPTED", 9, 1, Map.of()));
		read(this.hung, Role.MENTOR, job).andExpect(jsonPath("$.available").value(false));
		create(this.hung, Role.MENTOR, job, 1, "Sớm").andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("REPORT_NOT_ACCEPTED"));
		assertThat(openTodo("delivery.draft_follow_ups", this.hung, job)).isFalse();
	}

	/**
	 * AD-47 exception 3 (B-11), FR-11, Story 25.8: in a Self-mentored Assessment Job the Customer drafts the follow-up
	 * Jobs on the Mentor's commands, and submitting makes each one a Draft Job Post of theirs at once. Nothing is sent
	 * and nothing waits for an approval, and opening or discarding finds nothing.
	 */
	@Test
	void theCustomerOfASelfMentoredJobDraftsTheFollowUpsAndSubmittingMakesThemDrafts() throws Exception {
		people();
		UUID job = job("ACCEPTED");
		this.jdbc.sql("""
				UPDATE job.job SET self_mentored = TRUE, mentor_account_id = customer_account_id,
				    selected_application_id = NULL, self_mentored_notice_version = '1.0'
				WHERE id = :job
				""").param("job", job).update();
		this.listeners.onAssessmentAccepted(new JobTransitioned(UUID.randomUUID(), UUID.randomUUID(), job, "M5", "USER",
				"SUBMITTED", "ACCEPTED", 9, 1, Map.of()));
		await().atMost(Duration.ofSeconds(10)).until(() -> openTodo("delivery.draft_follow_ups", this.lan, job));
		assertThat(this.jdbc.sql("SELECT role FROM notification.todo WHERE todo_key = 'delivery.draft_follow_ups'")
			.query(String.class).single()).isEqualTo("CUSTOMER_MENTOR");

		read(this.lan, Role.CUSTOMER, job).andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("CUSTOMER"))
			.andExpect(jsonPath("$.selfMentored").value(true))
			.andExpect(jsonPath("$.available").value(true));
		read(this.vy, Role.STUDENT, job).andExpect(status().isNotFound());
		this.mvc.perform(post("/api/v1/boards/" + job + "/follow-ups/submit").with(as(this.lan, Role.CUSTOMER)).with(csrf()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("NO_FOLLOW_UPS"));

		create(this.lan, Role.CUSTOMER, job, 1, "Sửa lỗi đặt trùng bàn").andExpect(status().isCreated())
			.andExpect(jsonPath("$.followUps[0].status").value("DRAFTING"));
		String body = create(this.lan, Role.CUSTOMER, job, 3, "Hướng dẫn nhân viên").andExpect(status().isCreated())
			.andExpect(jsonPath("$.followUps.length()").value(2))
			.andReturn()
			.getResponse()
			.getContentAsString();
		String first = JsonPath.read(body, "$.followUps[0].id");
		String second = JsonPath.read(body, "$.followUps[1].id");
		String extra = JsonPath.read(create(this.lan, Role.CUSTOMER, job, 2, "Nhắc lịch").andReturn().getResponse()
			.getContentAsString(), "$.followUps[2].id");
		this.mvc.perform(delete("/api/v1/follow-ups/" + extra).with(as(this.lan, Role.CUSTOMER)).with(csrf()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.followUps.length()").value(2));
		this.mvc.perform(put("/api/v1/follow-ups/" + second).with(as(this.lan, Role.CUSTOMER)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content(content("Đề xuất số 3", "Viết hướng dẫn cho nhân viên", "DOCUMENTATION")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.followUps[1].title").value("Viết hướng dẫn cho nhân viên"));
		// Nothing waits for the one account while it drafts.
		this.mvc.perform(post("/api/v1/follow-ups/" + first + "/open").with(as(this.lan, Role.CUSTOMER)).with(csrf()))
			.andExpect(status().isNotFound());
		this.mvc.perform(post("/api/v1/follow-ups/" + first + "/discard").with(as(this.lan, Role.CUSTOMER)).with(csrf()))
			.andExpect(status().isNotFound());
		long draftsBefore = this.jdbc.sql("SELECT count(*) FROM job.job WHERE state = 'DRAFT'").query(Long.class).single();

		// The author's decision of 2026-12-10 (K9): the Drafts count against the Customer's day (R80, five a day), and a
		// submit past what the day still allows makes none.
		createdToday(this.lan, 4);
		this.mvc.perform(post("/api/v1/boards/" + job + "/follow-ups/submit").with(as(this.lan, Role.CUSTOMER)).with(csrf()))
			.andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.reason").value("FOLLOW_UP_LIMIT"))
			.andExpect(jsonPath("$.remaining").value(1))
			.andExpect(jsonPath("$.count").value(2))
			.andExpect(jsonPath("$.perDay").value(5));
		assertThat(this.jdbc.sql("SELECT count(*) FROM job.job WHERE state = 'DRAFT'").query(Long.class).single())
			.isEqualTo(draftsBefore);
		assertThat(createdToday(this.lan)).isEqualTo(4);
		createdToday(this.lan, 3);

		this.mvc.perform(post("/api/v1/boards/" + job + "/follow-ups/submit").with(as(this.lan, Role.CUSTOMER)).with(csrf()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.submitted").value(true))
			.andExpect(jsonPath("$.followUps.length()").value(2))
			.andExpect(jsonPath("$.followUps[0].status").value("OPENED"))
			.andExpect(jsonPath("$.followUps[0].draftJobId").isNotEmpty())
			.andExpect(jsonPath("$.followUps[1].status").value("OPENED"));
		assertThat(this.jdbc.sql("""
				SELECT j.title FROM delivery.follow_up f JOIN job.job j ON j.id = f.draft_job_id
				WHERE f.job_id = :job AND j.state = 'DRAFT' AND j.customer_account_id = :lan AND NOT j.self_mentored
				ORDER BY f.created_at
				""").param("job", job).param("lan", this.lan).query(String.class).list())
			.containsExactly("Sửa lỗi đặt trùng bàn", "Viết hướng dẫn cho nhân viên");
		for (UUID draftJob : this.jdbc.sql("SELECT draft_job_id FROM delivery.follow_up WHERE job_id = :job")
			.param("job", job).query(UUID.class).list()) {
			assertOnItsOwnProductWithNoRepository(job, draftJob);
		}
		assertThat(this.jdbc.sql("SELECT count(*) FROM job.job WHERE state = 'DRAFT'").query(Long.class).single())
			.isEqualTo(draftsBefore + 2);
		assertThat(createdToday(this.lan)).as("both counted").isEqualTo(5);
		assertThat(openTodo("delivery.draft_follow_ups", this.lan, job)).isFalse();
		assertThat(this.jdbc.sql("SELECT count(*) FROM notification.todo WHERE todo_key = 'delivery.approve_follow_ups'")
			.query(Long.class).single()).isZero();
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM notification.notification WHERE type = 'delivery.follow_up_drafts_ready'
				""").query(Long.class).single()).isZero();

		this.mvc.perform(post("/api/v1/boards/" + job + "/follow-ups/submit").with(as(this.lan, Role.CUSTOMER)).with(csrf()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("FOLLOW_UPS_SUBMITTED"));
		create(this.lan, Role.CUSTOMER, job, 2, "Muộn").andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("FOLLOW_UPS_SUBMITTED"));
		this.mvc.perform(post("/api/v1/follow-ups/" + first + "/open").with(as(this.lan, Role.CUSTOMER)).with(csrf()))
			.andExpect(status().isNotFound());
		this.mvc.perform(post("/api/v1/follow-ups/" + first + "/discard").with(as(this.lan, Role.CUSTOMER)).with(csrf()))
			.andExpect(status().isNotFound());
	}

	/** Sets how many Products the Customer created on today's Vietnam day (R80's counter). */
	private void createdToday(UUID customer, int created) {
		this.jdbc.sql("""
				INSERT INTO product.daily_creation (customer_account_id, day, created) VALUES (:customer, :day, :created)
				ON CONFLICT (customer_account_id) DO UPDATE SET day = :day, created = :created
				""")
			.param("customer", customer)
			.param("day", java.sql.Date.valueOf(today()))
			.param("created", created)
			.update();
	}

	/** How many Products the Customer created on today's Vietnam day. */
	private int createdToday(UUID customer) {
		return this.jdbc.sql("SELECT created FROM product.daily_creation WHERE customer_account_id = :customer AND day = :day")
			.param("customer", customer)
			.param("day", java.sql.Date.valueOf(today()))
			.query(Integer.class)
			.optional()
			.orElse(0);
	}

	private LocalDate today() {
		return LocalDate.ofInstant(this.clock.instant(), java.time.ZoneId.of("Asia/Ho_Chi_Minh"));
	}

	/**
	 * AD-49: a follow-up Draft is a new Job with a Product of its own, which copies the name, the description and the AI
	 * tools of the Product it follows and has no repository.
	 */
	private void assertOnItsOwnProductWithNoRepository(UUID sourceJob, UUID draftJob) throws Exception {
		UUID source = TestProducts.of(this.jdbc, sourceJob);
		UUID own = TestProducts.of(this.jdbc, draftJob);
		assertThat(own).as("the Draft is not put on the Product it follows").isNotEqualTo(source);
		assertThat(this.jdbc.sql("""
				SELECT name || '|' || description || '|' || array_to_string(ai_tools, ',') || '|' || (repository_github_id IS NULL)
				    || '|' || (repository_full_name IS NULL) || '|' || (source_status IS NULL) || '|' || customer_account_id
				FROM product.product WHERE id = :id
				""").param("id", own).query(String.class).single())
			.isEqualTo("Sổ đặt bàn|Đặt bàn.|LOVABLE|true|true|true|" + this.lan);
		assertThat(this.jdbc.sql("SELECT repository_full_name FROM product.product WHERE id = :id").param("id", source)
			.query(String.class).single()).as("the source Product keeps its repository").isEqualTo("lan/so-dat-ban");
		assertThat(this.jdbc.sql("SELECT continues_from_job_id FROM job.job WHERE id = :id").param("id", draftJob)
			.query(UUID.class).single()).as("the Draft records the Assessment it continues from (R75)").isEqualTo(sourceJob);
		this.mvc.perform(get("/api/v1/jobs/{id}", sourceJob).with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.continuedBy[?(@.jobId == '" + draftJob + "')].productId").value(own.toString()));
		this.mvc.perform(get("/api/v1/jobs/{id}", draftJob).with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.continuesFrom.jobId").value(sourceJob.toString()))
			.andExpect(jsonPath("$.continuesFrom.repositoryUrl").value("https://github.com/lan/so-dat-ban"));
	}

	private void people() {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.hung = TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng",
				List.of(TestPeople.REACT), "React");
		this.vy = TestPeople.student(this.jdbc, "Trần Thảo Vy", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
	}

	/** An Active Assessment Job whose one Milestone Handover is in {@code handoverStatus}. */
	private UUID job(String handoverStatus) {
		UUID product = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ đặt bàn', 'Đặt bàn.', ARRAY['LOVABLE'], :github, 'lan/so-dat-ban', 'User', 'main',
				    '1.0', '1.0', '1.0', now(), now())
				""").param("id", product).param("owner", this.lan)
			.param("github", ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE)).update();
		UUID job = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, skill_ids, skill_names, budget, deadline, rules, selection_days, opened_at, lapses_at,
				    mentor_account_id, selected_application_id, selected_at, version, created_at, updated_at)
				VALUES (:id, :product, :owner, 'ACTIVE', 'Đánh giá sổ đặt bàn', 'Lỗi', 'Đúng', 'Khách', ARRAY['ASSESSMENT'],
				    ARRAY[CAST(:react AS UUID)], ARRAY['React'], 'UNDER_2M', DATE '2026-12-01', '{}'::jsonb, 14, :now, :now,
				    :mentor, :application, :now, 9, :now, :now)
				""").param("id", job).param("product", product).param("owner", this.lan).param("mentor", this.hung)
			.param("react", TestPeople.REACT).param("application", UUID.randomUUID()).param("now", now).update();
		Timestamp signed = Timestamp.from(this.clock.instant().minus(Duration.ofDays(5)));
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :student, 'ACTIVE', :signed, :signed, now())
				""").param("id", UUID.randomUUID()).param("job", job).param("student", this.vy).param("signed", signed).update();
		boolean accepted = "ACCEPTED".equals(handoverStatus);
		this.jdbc.sql("""
				INSERT INTO delivery.handover (id, job_id, product_id, milestone_id, milestone_number, milestone_title, round,
				    mentor_account_id, status, job_version, transition_id, check_by, created_at, decided_at, decided_by)
				VALUES (:id, :job, :product, :milestone, 1, 'Báo cáo đánh giá', 1, :mentor, :status, 7, :transition,
				    :now, :now, :decided, :decider)
				""")
			.param("id", UUID.randomUUID())
			.param("job", job)
			.param("product", product)
			.param("milestone", UUID.randomUUID())
			.param("mentor", this.hung)
			.param("status", handoverStatus)
			.param("transition", UUID.randomUUID())
			.param("now", now)
			.param("decided", accepted ? now : null)
			.param("decider", accepted ? this.lan : null)
			.update();
		return job;
	}

	private ResultActions read(UUID account, Role role, UUID job) throws Exception {
		return this.mvc.perform(get("/api/v1/boards/" + job + "/follow-ups").with(as(account, role)));
	}

	/**
	 * A draft, a second apart from the one before: the follow-ups are read in writing order, and the clock of an
	 * integration test stands still unless a test moves it.
	 */
	private ResultActions create(UUID account, Role role, UUID job, int recommendation, String title) throws Exception {
		this.clock.advance(Duration.ofSeconds(1));
		return this.mvc.perform(post("/api/v1/boards/" + job + "/follow-ups").with(as(account, role)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content(content("Đề xuất số " + recommendation, title, recommendation == 3 ? "DOCUMENTATION" : "BUG_FIX")));
	}

	private ResultActions submit(UUID account, UUID job) throws Exception {
		return this.mvc.perform(post("/api/v1/boards/" + job + "/follow-ups/submit").with(as(account, Role.MENTOR)).with(csrf()));
	}

	private static String content(String recommendation, String title, String type) {
		return """
				{"recommendationText":"%s","title":"%s","jobTypes":["%s"],"skillIds":["%s"],"scope":"Phạm vi của việc.",
				 "criteria":["Hai khách không đặt trùng bàn","Có thông báo khi trùng"],"effortDays":5}
				""".formatted(recommendation, title, type, TestPeople.REACT);
	}

	private boolean openTodo(String key, UUID account, UUID job) {
		return this.jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM notification.todo WHERE todo_key = :key AND account_id = :account AND subject_id = :job
				    AND closed_at IS NULL)
				""").param("key", key).param("account", account).param("job", job).query(Boolean.class).single();
	}

	private RequestPostProcessor as(UUID account, Role role) {
		return IdentityTestSupport.signedIn(this.sessions, account, role, this.clock.instant());
	}

}
