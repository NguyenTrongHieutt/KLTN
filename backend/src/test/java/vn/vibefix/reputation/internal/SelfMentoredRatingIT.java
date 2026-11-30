package vn.vibefix.reputation.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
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

import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.job.JobTransitioned;
import vn.vibefix.reputation.PrivateFeedback;
import vn.vibefix.reputation.RatingRole;
import vn.vibefix.reputation.RatingSummary;
import vn.vibefix.reputation.Reputation;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestPeople;
import vn.vibefix.timers.internal.DeadlinePoller;

/**
 * FR-49, FR-78, AD-47 exception 8, R18, R60, R62 (Story 25.8): the Rating Window of a Self-mentored Job has no
 * Customer–Mentor pair. Its Customer rates each member who was ever active, with the Mentor's Rating of a member, which
 * stays hidden until the window ends and then counts in the member's Rating as Crew member; nobody rates the Customer;
 * and the members' private feedback is about the Customer, read by Administrators apart from feedback on Mentors.
 */
class SelfMentoredRatingIT extends IntegrationTest {

	private static final String CANARY = "phản hồi kín về khách canary 25-8";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private ReputationListeners listeners;

	@Autowired
	private DeadlinePoller poller;

	@Autowired
	private Reputation reputation;

	@Autowired
	private PrivateFeedback privateFeedback;

	@Autowired
	private ReputationCounts counts;

	@Test
	void theCustomerRatesTheMembersAndTheirFeedbackIsAboutTheCustomer() throws Exception {
		UUID lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		UUID vy = student("Trần Thảo Vy");
		UUID minh = student("Lê Quang Minh");
		UUID an = student("Phạm Hoài An");
		UUID never = student("Ngô Chưa Ký");
		UUID job = job(lan);
		crewRow(job, vy, true);
		crewRow(job, minh, true);
		crewRow(job, an, true);
		crewRow(job, never, false);

		closes(job);
		await().atMost(Duration.ofSeconds(10)).until(() -> openTodos() == 4);
		assertThat(text("SELECT self_mentored::text FROM reputation.rating_window WHERE job_id = '" + job + "'"))
			.isEqualTo("true");
		// The one account is asked once, as the Customer, and the notice names the members it rates.
		assertThat(this.jdbc.sql("""
				SELECT type || ':' || count(*) FROM notification.notification WHERE type LIKE 'reputation.%' GROUP BY type
				ORDER BY type
				""").query(String.class).list())
			.containsExactly("reputation.private_feedback_invited:3", "reputation.rating_window_opened:1");
		assertThat(text("""
				SELECT account_id || '|' || (params ->> 'party') FROM notification.notification
				WHERE type = 'reputation.rating_window_opened'
				""")).startsWith(lan + "|").contains("Trần Thảo Vy").contains("Lê Quang Minh").contains("Phạm Hoài An")
			.doesNotContain("Ngô Chưa Ký");
		assertThat(this.jdbc.sql("""
				SELECT account_id || ':' || role FROM notification.todo WHERE todo_key = 'reputation.rate'
				""").query(String.class).list()).containsExactly(lan + ":CUSTOMER_MENTOR");

		read(lan, Role.CUSTOMER, job).andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("CUSTOMER_MENTOR"))
			.andExpect(jsonPath("$.selfMentored").value(true))
			.andExpect(jsonPath("$.toRate.length()").value(3))
			.andExpect(jsonPath("$.toRate[?(@.role != 'CREW')]").isEmpty())
			.andExpect(jsonPath("$.feedbackDue").doesNotExist())
			.andExpect(jsonPath("$.hiddenUntil").isNotEmpty());

		// Nobody rates the Customer who mentors, the Customer included; and only a member is rated.
		rate(lan, Role.CUSTOMER, job, lan, 5, "Tự khen").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("RATEE_NOT_ALLOWED"));
		rate(lan, Role.CUSTOMER, job, never, 5, "Chưa từng làm").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("RATEE_NOT_ALLOWED"));
		rate(vy, Role.STUDENT, job, lan, 1, "Không được").andExpect(status().isForbidden())
			.andExpect(jsonPath("$.reason").value("NOT_A_RATER"));

		rate(lan, Role.CUSTOMER, job, vy, 4, "Chăm chỉ").andExpect(status().isCreated())
			.andExpect(jsonPath("$.toRate.length()").value(2))
			.andExpect(jsonPath("$.ratings.length()").value(1))
			.andExpect(jsonPath("$.ratings[0].kind").value("MENTOR_TO_STUDENT"))
			.andExpect(jsonPath("$.ratings[0].mine").value(true))
			.andExpect(jsonPath("$.hiddenUntil").isNotEmpty());
		rate(lan, Role.CUSTOMER, job, vy, 5, "Lần nữa").andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("ALREADY_SUBMITTED"));
		assertThat(openTodo("reputation.rate", lan)).isTrue();
		rate(lan, Role.CUSTOMER, job, minh, 3, "Cần chủ động hơn").andExpect(status().isCreated());
		rate(lan, Role.CUSTOMER, job, an, 5, "Rất tốt").andExpect(status().isCreated())
			.andExpect(jsonPath("$.toRate.length()").value(0));
		assertThat(openTodo("reputation.rate", lan)).isFalse();
		// No pair exists, so nothing is published before the window ends.
		assertThat(text("""
				SELECT (pair_published_at IS NULL)::text || ':' || (crew_published_at IS NULL)::text
				FROM reputation.rating_window WHERE job_id = '%s'
				""".formatted(job))).isEqualTo("true:true");
		assertThat(count("SELECT count(*) FROM reputation.rating WHERE kind <> 'MENTOR_TO_STUDENT'")).isZero();

		read(vy, Role.STUDENT, job).andExpect(status().isOk())
			.andExpect(jsonPath("$.selfMentored").value(true))
			.andExpect(jsonPath("$.ratings.length()").value(0))
			.andExpect(jsonPath("$.feedbackDue").value(true))
			.andExpect(jsonPath("$.hiddenUntil").isNotEmpty());
		assertThat(this.reputation.visibleSummary(vy, RatingRole.CREW)).isEqualTo(RatingSummary.NONE);

		feedback(lan, Role.CUSTOMER, job, 5, "Tự khen").andExpect(status().isNotFound());
		feedback(vy, Role.STUDENT, job, 2, CANARY).andExpect(status().isNoContent());
		feedback(vy, Role.STUDENT, job, 1, "Lần nữa").andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("ALREADY_SUBMITTED"));
		feedback(minh, Role.STUDENT, job, 2, "Hay đổi yêu cầu").andExpect(status().isNoContent());
		assertThat(this.jdbc.sql("""
				SELECT DISTINCT subject_role || ':' || mentor_account_id FROM reputation.private_feedback WHERE job_id = :job
				""").param("job", job).query(String.class).list()).containsExactly("CUSTOMER:" + lan);
		assertThat(read(lan, Role.CUSTOMER, job).andReturn().getResponse().getContentAsString()).doesNotContain(CANARY)
			.doesNotContain("\"feedbackGiven\":true");

		// R60: feedback on a Customer who mentors never enters a figure about Mentors, and follows the same thresholds.
		assertThat(this.privateFeedback.summary(lan)).isEmpty();
		assertThat(this.privateFeedback.belowThreshold()).isEmpty();
		PrivateFeedback.Summary summary = this.privateFeedback.customerSummary(lan).orElseThrow();
		assertThat(summary.count()).isEqualTo(2);
		// Both were given at the same instant of the test clock, so their order is the IDs'.
		assertThat(summary.comments()).containsExactlyInAnyOrder(CANARY, "Hay đổi yêu cầu");
		assertThat(this.privateFeedback.customersBelowThreshold()).isEmpty();
		feedback(an, Role.STUDENT, job, 1, "Trả lời chậm").andExpect(status().isNoContent());
		assertThat(this.privateFeedback.customersBelowThreshold()).extracting(PrivateFeedback.Summary::mentorId)
			.containsExactly(lan);
		assertThat(this.privateFeedback.belowThreshold()).isEmpty();
		assertThat(this.privateFeedback.customerStatistics()).isEmpty();
		assertThat(this.privateFeedback.statistics()).isEmpty();

		this.clock.advance(Duration.ofDays(11));
		this.poller.runDue();
		read(vy, Role.STUDENT, job).andExpect(jsonPath("$.ratings.length()").value(1))
			.andExpect(jsonPath("$.ratings[0].stars").value(4))
			.andExpect(jsonPath("$.open").value(false))
			.andExpect(jsonPath("$.hiddenUntil").doesNotExist());
		// R62: the Customer's Rating counts in the member's Rating as Crew member, and gives the Customer none as Mentor.
		assertThat(this.reputation.visibleSummary(vy, RatingRole.CREW)).isEqualTo(new RatingSummary(new BigDecimal("4.0"), 1));
		assertThat(this.reputation.visibleSummary(lan, RatingRole.MENTOR)).isEqualTo(RatingSummary.NONE);
		assertThat(this.reputation.visibleSummary(lan, RatingRole.CUSTOMER)).isEqualTo(RatingSummary.NONE);
		// Only the rated members are told: no Rating of this Job is about the Customer.
		assertThat(this.jdbc.sql("""
				SELECT account_id FROM notification.notification WHERE type = 'reputation.ratings_published'
				""").query(UUID.class).list()).containsExactlyInAnyOrder(vy, minh, an);
		assertThat(openTodos()).isZero();
		rate(lan, Role.CUSTOMER, job, vy, 3, "Muộn").andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("RATING_WINDOW_CLOSED"));
	}

	/** A member with no name to show is not left out of a list of names: the notice then names nobody. */
	@Test
	void theNoticeNamesNobodyWhenAMemberHasNoNameToShow() throws Exception {
		UUID lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		UUID vy = student("Trần Thảo Vy");
		UUID nameless = IdentityTestSupport.insertGoogleAccount(this.jdbc, "google-nameless", "3.1");
		UUID job = job(lan);
		crewRow(job, vy, true);
		crewRow(job, nameless, true);

		closes(job);
		await().atMost(Duration.ofSeconds(10)).until(() -> openTodos() == 3);

		assertThat(text("SELECT params ->> 'party' FROM notification.notification WHERE type = 'reputation.rating_window_opened'"))
			.isEqualTo("các thành viên nhóm");
		assertThat(text("SELECT params ->> 'party' FROM notification.todo WHERE todo_key = 'reputation.rate'"))
			.isEqualTo("các thành viên nhóm");
	}

	/** With no member ever active the window opens and nobody is asked to rate anyone. */
	@Test
	void aSelfMentoredJobWithNoMemberAsksNobodyToRate() throws Exception {
		UUID lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		UUID job = job(lan);

		closes(job);
		await().atMost(Duration.ofSeconds(10))
			.until(() -> count("SELECT count(*) FROM reputation.rating_window WHERE job_id = '" + job + "'") == 1);

		assertThat(count("SELECT count(*) FROM notification.notification WHERE type LIKE 'reputation.%'")).isZero();
		assertThat(openTodos()).isZero();
		read(lan, Role.CUSTOMER, job).andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("CUSTOMER_MENTOR"))
			.andExpect(jsonPath("$.open").value(true))
			.andExpect(jsonPath("$.toRate.length()").value(0));
	}

	/**
	 * R60, FR-62: the statistics of feedback on Customers who led their own Jobs follow the thresholds of feedback on
	 * Mentors (5 feedbacks across 3 people) and are a figure of their own, which the Mentors' figure never takes in.
	 */
	@Test
	void theStatisticsOfFeedbackOnCustomersAreAFigureOfTheirOwn() {
		UUID first = UUID.randomUUID();
		UUID second = UUID.randomUUID();
		for (int stars : List.of(1, 2, 3)) {
			feedbackRow(window(first, true), first, "CUSTOMER", stars);
		}
		feedbackRow(window(second, true), second, "CUSTOMER", 4);
		feedbackRow(window(second, true), second, "CUSTOMER", 5);
		// Five feedbacks across two Customers: one short of the three people the figure needs.
		assertThat(this.privateFeedback.customerStatistics()).isEmpty();
		assertThat(groups()).doesNotContain("privateFeedbackOnCustomers", "privateFeedback");

		UUID third = UUID.randomUUID();
		feedbackRow(window(third, true), third, "CUSTOMER", 3);
		PrivateFeedback.Statistics customers = this.privateFeedback.customerStatistics().orElseThrow();
		assertThat(customers.count()).isEqualTo(6);
		assertThat(customers.mentors()).isEqualTo(3);
		assertThat(customers.average()).isEqualByComparingTo("3.0");
		assertThat(this.privateFeedback.statistics()).isEmpty();
		assertThat(figures()).contains("privateFeedbackOnCustomers:COUNT:6", "privateFeedbackOnCustomers:AVERAGE_TENTHS:30");
		assertThat(groups()).doesNotContain("privateFeedback");

		// The Mentors' figure counts feedback on Mentors only, the first Customer's as a Mentor of another Job included.
		for (UUID mentor : List.of(first, UUID.randomUUID(), UUID.randomUUID())) {
			feedbackRow(window(mentor, false), mentor, "MENTOR", 5);
			feedbackRow(window(mentor, false), mentor, "MENTOR", 4);
		}
		assertThat(this.privateFeedback.statistics().orElseThrow().count()).isEqualTo(6);
		assertThat(figures()).contains("privateFeedback:COUNT:6", "privateFeedback:AVERAGE_TENTHS:45",
				"privateFeedbackOnCustomers:COUNT:6", "privateFeedbackOnCustomers:AVERAGE_TENTHS:30");
		assertThat(this.privateFeedback.customerSummary(first).orElseThrow().count()).isEqualTo(3);
		assertThat(this.privateFeedback.summary(first).orElseThrow().count()).isEqualTo(2);
	}

	private List<String> figures() {
		return this.counts.counts().stream().map(count -> count.group() + ":" + count.key() + ":" + count.value()).toList();
	}

	private List<String> groups() {
		return this.counts.counts().stream().map(count -> count.group()).distinct().toList();
	}

	/** A Rating Window of a Job the person led as its Customer ({@code selfMentored}) or mentored; returns its Job. */
	private UUID window(UUID subject, boolean selfMentored) {
		UUID job = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO reputation.rating_window (job_id, product_id, customer_account_id, mentor_account_id, job_title,
				    opened_at, ends_at, self_mentored)
				VALUES (:job, :product, :customer, :subject, 'Sổ đặt bàn', :now, :ends, :selfMentored)
				""")
			.param("job", job)
			.param("product", UUID.randomUUID())
			.param("customer", selfMentored ? subject : UUID.randomUUID())
			.param("subject", subject)
			.param("now", Timestamp.from(this.clock.instant()))
			.param("ends", Timestamp.from(this.clock.instant().plus(Duration.ofDays(14))))
			.param("selfMentored", selfMentored)
			.update();
		return job;
	}

	private void feedbackRow(UUID job, UUID subject, String subjectRole, int stars) {
		this.jdbc.sql("""
				INSERT INTO reputation.private_feedback (id, job_id, mentor_account_id, student_account_id, stars, created_at,
				    delete_after, subject_role)
				VALUES (:id, :job, :subject, :student, :stars, :now, :later, :role)
				""")
			.param("id", UUID.randomUUID())
			.param("job", job)
			.param("subject", subject)
			.param("student", UUID.randomUUID())
			.param("stars", stars)
			.param("now", Timestamp.from(this.clock.instant()))
			.param("later", Timestamp.from(this.clock.instant().plus(Duration.ofDays(730))))
			.param("role", subjectRole)
			.update();
	}

	private void closes(UUID job) {
		this.listeners.onJobTransitioned(new JobTransitioned(UUID.randomUUID(), UUID.randomUUID(), job, "J9", "SYSTEM",
				"CLOSING", "CLOSED", 7, 1, Map.of("ratingWindowDays", "10")));
	}

	private ResultActions rate(UUID account, Role role, UUID job, UUID ratee, int stars, String comment) throws Exception {
		return this.mvc.perform(post("/api/v1/boards/" + job + "/ratings").with(as(account, role)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"rateeId\":\"" + ratee + "\",\"stars\":" + stars + ",\"comment\":\"" + comment + "\"}"));
	}

	private ResultActions feedback(UUID account, Role role, UUID job, int stars, String comment) throws Exception {
		return this.mvc.perform(post("/api/v1/boards/" + job + "/private-feedback").with(as(account, role)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"stars\":" + stars + ",\"comment\":\"" + comment + "\"}"));
	}

	private ResultActions read(UUID account, Role role, UUID job) throws Exception {
		return this.mvc.perform(get("/api/v1/boards/" + job + "/ratings").with(as(account, role)));
	}

	private long openTodos() {
		return count("SELECT count(*) FROM notification.todo WHERE todo_key LIKE 'reputation.%' AND closed_at IS NULL");
	}

	private boolean openTodo(String key, UUID account) {
		return this.jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM notification.todo WHERE todo_key = :key AND account_id = :account
				    AND closed_at IS NULL)
				""").param("key", key).param("account", account).query(Boolean.class).single();
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

	private String text(String sql) {
		return this.jdbc.sql(sql).query(String.class).single();
	}

	private UUID student(String name) {
		return TestPeople.student(this.jdbc, name, true, List.of(TestPeople.REACT), "React", LocalDate.parse("2026-09-30"));
	}

	/** A Closed Self-mentored Job: its Customer is its Mentor, by the mode column (AD-47). */
	private UUID job(UUID owner) {
		UUID product = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ đặt bàn', 'Đặt bàn.', ARRAY['LOVABLE'], :github, 'lan/so-dat-ban', 'User', 'main',
				    '1.0', '1.0', '1.0', now(), now())
				""").param("id", product).param("owner", owner)
			.param("github", ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE)).update();
		UUID job = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, mentor_account_id,
				    selected_at, version, created_at, updated_at, self_mentored, self_mentored_notice_version)
				VALUES (:id, :product, :owner, 'ACTIVE', 'Đánh giá sổ đặt bàn', 'Lỗi', 'Đúng', 'Khách', ARRAY['ASSESSMENT'],
				    'UNDER_2M', DATE '2026-12-01', '{"RATING_WINDOW_DAYS": 10}'::jsonb, 14, :now, :now, :owner, :now, 5, :now,
				    :now, TRUE, '1.0')
				""").param("id", job).param("product", product).param("owner", owner).param("now", now).update();
		this.jdbc.sql("UPDATE job.job SET state = 'CLOSED', closing_at = :now, closed_at = :now WHERE id = :id")
			.param("id", job).param("now", now).update();
		return job;
	}

	private void crewRow(UUID job, UUID student, boolean wasActive) {
		Timestamp signed = Timestamp.from(this.clock.instant().minus(Duration.ofDays(5)));
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, window_end, released_at,
				    released_reason, created_at)
				VALUES (:id, :job, :student, 'RELEASED', :signed, :activated, :end, :released, :reason, now())
				""")
			.param("id", UUID.randomUUID())
			.param("job", job)
			.param("student", student)
			.param("signed", wasActive ? signed : null)
			.param("activated", wasActive ? signed : null)
			.param("end", wasActive ? Timestamp.from(this.clock.instant()) : null)
			.param("released", Timestamp.from(this.clock.instant()))
			.param("reason", wasActive ? "JOB_ENDED" : "DECLINED")
			.update();
	}

	private RequestPostProcessor as(UUID account, Role role) {
		return IdentityTestSupport.signedIn(this.sessions, account, role, this.clock.instant());
	}

}
