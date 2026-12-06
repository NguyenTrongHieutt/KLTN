package vn.vibefix.admin.internal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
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

import vn.vibefix.identity.internal.AdministratorTestSupport;
import vn.vibefix.identity.internal.AdministratorTestSupport.Administrator;
import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestPeople;

/**
 * ADM-9 (FR-62, UX-DR110): every module's figures in their groups, in the fixed order; the private-feedback figure
 * stays out below 5 feedbacks across 3 Mentors. Story 17.2 adds the rates (completion, on time, first-pass
 * approvals, acceptance shares), the Rating averages without hidden Ratings, and Team Issues by outcome; a
 * rate without a denominator is left out. Story 20.3 counts users by Verification and by the roles they hold per
 * Job, with no account-role row.
 */
class StatisticsIT extends IntegrationTest {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private ApplicationContext context;

	@Test
	void theFiguresComeGroupedAndCountsOnly() throws Exception {
		Administrator ha = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương");
		IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, "Vi phạm");
		TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng", List.of(TestPeople.REACT), "React");
		TestPeople.student(this.jdbc, "Trần Thảo Vy", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		IdentityTestSupport.insertAccount(this.jdbc, Role.STUDENT, null);
		IdentityTestSupport.insertGoogleAccount(this.jdbc, "google-thong-ke", "3.1");

		this.mvc.perform(get("/api/v1/admin/statistics").with(admin(ha))).andExpect(status().isOk())
			.andExpect(jsonPath("$.groups[0].group").value("usersByVerification"))
			.andExpect(jsonPath("$.groups[1].group").value("usersByJobRole"))
			// Story 20.3: no account-role row; the five shim accounts have GitHub linked, the Google one has not.
			.andExpect(jsonPath("$.groups[?(@.group == 'usersByRole')]").isEmpty())
			.andExpect(jsonPath("$.groups[?(@.group == 'usersByVerification')].counts[?(@.key == 'GITHUB')].value").value(5))
			.andExpect(jsonPath("$.groups[?(@.group == 'usersByVerification')].counts[?(@.key == 'LINKEDIN')].value").value(0))
			.andExpect(jsonPath("$.groups[?(@.group == 'usersByVerification')].counts[?(@.key == 'STUDENT')].value").value(1))
			.andExpect(jsonPath("$.groups[?(@.group == 'usersByJobRole')].counts[?(@.key == 'CUSTOMER')].value").value(0))
			// Story 25.8: both modes are always sent, so that the split reads even with no Job of one of them.
			.andExpect(jsonPath("$.groups[?(@.group == 'jobsByMode')].counts[?(@.key == 'NORMAL')].value").value(0))
			.andExpect(jsonPath("$.groups[?(@.group == 'jobsByMode')].counts[?(@.key == 'SELF_MENTORED')].value").value(0))
			// Story 20.3: usersByVerification's STUDENT replaces the students-by-verification group.
			.andExpect(jsonPath("$.groups[?(@.group == 'studentsByVerification')]").isEmpty())
			// Story 19.7: nobody is approved, so no Mentor or application count by decision exists.
			.andExpect(jsonPath("$.groups[?(@.group == 'mentorsByApproval')]").isEmpty())
			.andExpect(jsonPath("$.groups[?(@.group == 'mentorApplicationsByDecision')]").isEmpty())
			// Story 21.7: Teams are gone, so no empty group is left of them, and the Crews stay.
			.andExpect(jsonPath("$.groups[?(@.group == 'teamsBySize')]").isEmpty())
			.andExpect(jsonPath("$.groups[?(@.group == 'crewsBySize')]").isNotEmpty())
			.andExpect(jsonPath("$.groups[?(@.group == 'lockedAccounts')].counts[?(@.key == 'LOCKED')].value").value(1))
			.andExpect(jsonPath("$.groups[?(@.group == 'privateFeedback')].counts.length()").value(0))
			.andExpect(jsonPath("$.groups.length()").value(AdminStatisticsController.ORDER.size()));
	}

	/**
	 * FR-62, R23, AD-47 exception 10 (Story 25.8): a Customer who mentors their own Job is counted under "tự hướng
	 * dẫn", never as a Mentor, and as a Customer only for a Job they do not mentor; posted Jobs are counted by mode; and
	 * the returned handovers and the late first handovers are reported, the latter with their average days late.
	 */
	@Test
	void selfMentoredJobsAreCountedApartAndReturnsAndLatenessAreReported() throws Exception {
		Administrator ha = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương");
		UUID lan = IdentityTestSupport.insertGoogleAccount(this.jdbc, "google-lan", "3.1");
		UUID hung = IdentityTestSupport.insertGoogleAccount(this.jdbc, "google-hung", "3.1");
		UUID normal = job(product(lan), lan, hung, "ACTIVE", true);
		UUID own = job(product(lan), lan, hung, "ACTIVE", true);
		// Mai's only Job is one she mentors herself: the combined role is the one role she holds (B-19).
		UUID mai = IdentityTestSupport.insertGoogleAccount(this.jdbc, "google-mai", "3.1");
		UUID only = job(product(mai), mai, hung, "ACTIVE", true);
		this.jdbc.sql("""
				UPDATE job.job SET self_mentored = TRUE, mentor_account_id = customer_account_id,
				    selected_application_id = NULL, self_mentored_notice_version = '1.0'
				WHERE id IN (:jobs)
				""").param("jobs", List.of(own, only)).update();
		// A Draft with the mode chosen is not a posted Job: in neither count by mode, and its Customer is a Customer.
		UUID nam = IdentityTestSupport.insertGoogleAccount(this.jdbc, "google-nam", "3.1");
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, job_types, self_mentored, created_at,
				    updated_at)
				VALUES (:id, :product, :owner, 'DRAFT', 'Việc nháp tự hướng dẫn', ARRAY['ASSESSMENT'], TRUE, :now, :now)
				""").param("id", UUID.randomUUID()).param("product", product(nam)).param("owner", nam)
			.param("now", Timestamp.from(this.clock.instant())).update();
		// Due 2026-11-20: one first handover on time, one nearly three days after the due day's end in Vietnam.
		milestone(normal, Instant.parse("2026-11-19T03:00:00Z"), false, 0);
		milestone(own, Instant.parse("2026-11-23T10:00:00Z"), false, 0);
		this.jdbc.sql("UPDATE job.milestone SET handover_returns_used = 2 WHERE job_id = :job").param("job", own).update();
		// A first handover five days late that is not accepted yet: lateness is counted over accepted Milestones, as the
		// on-time rate is, so it is in neither figure.
		milestone(only, Instant.parse("2026-11-25T10:00:00Z"), false, 0);
		this.jdbc.sql("UPDATE job.milestone SET state = 'SUBMITTED', accepted_at = NULL WHERE job_id = :job")
			.param("job", only)
			.update();

		String role = "$.groups[?(@.group == 'usersByJobRole')].counts[?(@.key == '%s')].value";
		String mode = "$.groups[?(@.group == 'jobsByMode')].counts[?(@.key == '%s')].value";
		String milestones = "$.groups[?(@.group == 'milestones')].counts[?(@.key == '%s')]";
		this.mvc.perform(get("/api/v1/admin/statistics").with(admin(ha))).andExpect(status().isOk())
			.andExpect(jsonPath(role.formatted("CUSTOMER")).value(2))
			.andExpect(jsonPath(role.formatted("MENTOR")).value(1))
			.andExpect(jsonPath(role.formatted("SELF_MENTOR")).value(2))
			.andExpect(jsonPath(mode.formatted("NORMAL")).value(1))
			.andExpect(jsonPath(mode.formatted("SELF_MENTORED")).value(2))
			.andExpect(jsonPath(milestones.formatted("RETURNED") + ".value").value(1))
			.andExpect(jsonPath(milestones.formatted("RETURNS") + ".value").value(2))
			.andExpect(jsonPath(milestones.formatted("LATE") + ".value").value(1))
			.andExpect(jsonPath(milestones.formatted("AVERAGE_DAYS_LATE") + ".value").value(30))
			.andExpect(jsonPath(milestones.formatted("AVERAGE_DAYS_LATE") + ".unit").value("DAYS_TENTHS"));
	}

	@Test
	void usersCountOnceInEachRoleTheyHoldInAnyJobAndByEachVerificationTheyHold() throws Exception {
		Administrator ha = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương");
		UUID lan = IdentityTestSupport.insertGoogleAccount(this.jdbc, "google-lan", "3.1");
		IdentityTestSupport.linkGitHub(this.jdbc, lan);
		UUID hung = IdentityTestSupport.insertGoogleAccount(this.jdbc, "google-hung", "3.1");
		IdentityTestSupport.linkGitHub(this.jdbc, hung);
		UUID vy = IdentityTestSupport.insertGoogleAccount(this.jdbc, "google-vy", "3.1");
		IdentityTestSupport.verifyStudent(this.jdbc, vy, LocalDate.parse("2026-09-30"));
		UUID minh = IdentityTestSupport.insertGoogleAccount(this.jdbc, "google-minh", "3.1");
		// Lan is the Customer of Jobs A and C and the Mentor of Job B; Hung the Mentor of Job A and the Customer of
		// Job B; Vy a Crew member of Job A; Minh's Crew row on Job B was never activated, so it counts for nothing.
		UUID jobA = job(product(lan), lan, hung, "ACTIVE", true);
		UUID jobB = job(product(hung), hung, lan, "AGREEMENT", true);
		job(product(lan), lan, hung, "CLOSED", true);
		crewRow(jobA, vy, true);
		crewRow(jobB, minh, false);

		this.mvc.perform(get("/api/v1/admin/statistics").with(admin(ha))).andExpect(status().isOk())
			.andExpect(jsonPath("$.groups[?(@.group == 'usersByJobRole')].counts[?(@.key == 'CUSTOMER')].value").value(2))
			.andExpect(jsonPath("$.groups[?(@.group == 'usersByJobRole')].counts[?(@.key == 'MENTOR')].value").value(2))
			.andExpect(jsonPath("$.groups[?(@.group == 'usersByJobRole')].counts[?(@.key == 'CREW')].value").value(1))
			.andExpect(jsonPath("$.groups[?(@.group == 'usersByVerification')].counts[?(@.key == 'GITHUB')].value").value(2))
			.andExpect(jsonPath("$.groups[?(@.group == 'usersByVerification')].counts[?(@.key == 'STUDENT')].value").value(1));
	}

	@Test
	void aRenewedVerificationCountsOnceAndAnUnlinkedOrRevokedOneNotAtAll() throws Exception {
		Administrator ha = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương");
		UUID renewed = TestPeople.student(this.jdbc, "Gia hạn", true, List.of(), "", LocalDate.parse("2026-09-30"));
		this.jdbc.sql("""
				INSERT INTO identity.verification (id, account_id, kind, provider, subject_hmac, key_version, consent_version,
				    verified_at, valid_until, ended_at, ended_reason)
				VALUES (:id, :account, 'STUDENT', 'EMAIL_CODE', :hmac, 1, '1.0', now() - interval '1 year', DATE '2025-09-30',
				        now(), 'REPLACED')
				""").param("id", UUID.randomUUID()).param("account", renewed)
			.param("hmac", IdentityTestSupport.fakeHmac("renewed-old")).update();
		for (String reason : List.of("UNLINKED", "REVOKED")) {
			UUID ended = TestPeople.student(this.jdbc, reason, true, List.of(), "", LocalDate.parse("2026-09-30"));
			this.jdbc.sql("""
					UPDATE identity.verification SET ended_at = now(), ended_reason = :reason, facts = NULL WHERE account_id = :id
					""").param("id", ended).param("reason", reason).update();
		}

		this.mvc.perform(get("/api/v1/admin/statistics").with(admin(ha))).andExpect(status().isOk())
			.andExpect(jsonPath("$.groups[?(@.group == 'usersByVerification')].counts[?(@.key == 'STUDENT')].value").value(1));
	}

	@Test
	void ratesAndAveragesFollowTheFr62Formulas() throws Exception {
		Administrator ha = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương");
		this.mvc.perform(get("/api/v1/admin/statistics").with(admin(ha))).andExpect(status().isOk())
			.andExpect(jsonPath("$.groups[?(@.group == 'rates')].counts.length()").value(0))
			.andExpect(jsonPath("$.groups[?(@.group == 'ratings')].counts.length()").value(0));

		UUID lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		UUID hung = TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng", List.of(TestPeople.REACT),
				"React");
		// A Product has exactly one Job: each of the three closed Jobs has its own, which its Rating and Team Issue carry.
		List<UUID> products = List.of(product(lan), product(lan), product(lan));
		List<UUID> closed = List.of(job(products.get(0), lan, hung, "CLOSED", true),
				job(products.get(1), lan, hung, "CLOSED", true), job(products.get(2), lan, hung, "CLOSED", true));
		job(product(lan), lan, hung, "CANCELLED", true);
		job(product(lan), lan, hung, "CANCELLED", false);
		// due 2026-11-20 ends at 17:00 UTC: one handover in time, one an hour late
		milestone(closed.get(0), Instant.parse("2026-11-20T16:00:00Z"), false, 0);
		milestone(closed.get(1), Instant.parse("2026-11-20T18:00:00Z"), true, 1);
		rating(closed.get(0), products.get(0), lan, hung, 5, false);
		rating(closed.get(1), products.get(1), lan, hung, 4, false);
		rating(closed.get(2), products.get(2), lan, hung, 1, true);
		teamIssue(closed.get(0), products.get(0), null, null);
		teamIssue(closed.get(1), products.get(1), Instant.parse("2026-11-22T03:00:00Z"), null);
		teamIssue(closed.get(2), products.get(2), null, "ACCEPTED");

		this.mvc.perform(get("/api/v1/admin/statistics").with(admin(ha))).andExpect(status().isOk())
			.andExpect(jsonPath("$.groups[?(@.group == 'rates')].counts[?(@.key == 'COMPLETION')].value").value(750))
			.andExpect(jsonPath("$.groups[?(@.group == 'rates')].counts[?(@.key == 'COMPLETION')].unit").value("PERCENT_TENTHS"))
			.andExpect(jsonPath("$.groups[?(@.group == 'rates')].counts[?(@.key == 'ON_TIME')].value").value(500))
			.andExpect(jsonPath("$.groups[?(@.group == 'acceptances')].counts[?(@.key == 'MANUAL_SHARE')].value").value(500))
			.andExpect(jsonPath("$.groups[?(@.group == 'acceptances')].counts[?(@.key == 'AUTOMATIC_SHARE')].value").value(500))
			.andExpect(jsonPath("$.groups[?(@.group == 'acceptances')].counts[?(@.key == 'MANUAL')].unit").value("COUNT"))
			.andExpect(jsonPath("$.groups[?(@.group == 'acceptedMilestones')].counts[?(@.key == 'FIRST_PASS')].value").value(1))
			.andExpect(jsonPath("$.groups[?(@.group == 'acceptedMilestones')].counts[?(@.key == 'AFTER_REVISION')].value")
				.value(1))
			.andExpect(jsonPath("$.groups[?(@.group == 'acceptedMilestones')].counts[?(@.key == 'FIRST_PASS_SHARE')].value")
				.value(500))
			.andExpect(jsonPath("$.groups[?(@.group == 'ratings')].counts[?(@.key == 'CUSTOMER_TO_MENTOR_AVERAGE')].value")
				.value(45))
			.andExpect(jsonPath("$.groups[?(@.group == 'ratings')].counts[?(@.key == 'CUSTOMER_TO_MENTOR_AVERAGE')].unit")
				.value("AVERAGE_TENTHS"))
			.andExpect(jsonPath("$.groups[?(@.group == 'ratings')].counts[?(@.key == 'CUSTOMER_TO_MENTOR_COUNT')].value")
				.value(2))
			.andExpect(jsonPath("$.groups[?(@.group == 'teamIssuesByOutcome')].counts[?(@.key == 'OPEN')].value").value(1))
			.andExpect(jsonPath("$.groups[?(@.group == 'teamIssuesByOutcome')].counts[?(@.key == 'ESCALATED')].value").value(1))
			.andExpect(jsonPath("$.groups[?(@.group == 'teamIssuesByOutcome')].counts[?(@.key == 'ACCEPTED')].value").value(1));
	}

	private UUID product(UUID owner) {
		UUID id = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ đặt bàn', 'Đặt bàn.', ARRAY['LOVABLE'], :github, :fullName, 'User', 'main',
				    '1.0', '1.0', '1.0', now(), now())
				""").param("id", id).param("owner", owner)
			.param("github", ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE))
			.param("fullName", "lan/so-dat-ban-" + id).update();
		return id;
	}

	/** An Assessment Job in {@code state}, with Agreement version 1 confirmed when {@code confirmed}. */
	private UUID job(UUID product, UUID owner, UUID mentor, String state, boolean confirmed) {
		UUID id = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, mentor_account_id,
				    selected_application_id, selected_at, version, created_at, updated_at)
				VALUES (:id, :product, :owner, :state, 'Đánh giá sổ đặt bàn', 'Lỗi', 'Đúng', 'Khách', ARRAY['ASSESSMENT'],
				    'UNDER_2M', DATE '2026-12-01', '{}'::jsonb, 14, :now, :now, :mentor, :application, :now, 5, :now, :now)
				""").param("id", id).param("product", product).param("owner", owner).param("state", state).param("now", now)
			.param("mentor", mentor).param("application", UUID.randomUUID()).update();
		if (confirmed) {
			String content = """
					{"scope":"Đánh giá","priceVnd":800000,"codeJob":false,"assessment":true,"skills":[],"externalAccess":[],
					 "milestones":[]}""";
			this.jdbc.sql("""
					INSERT INTO job.agreement_version (job_id, version_no, status, content, author_account_id, created_at)
					VALUES (:job, 1, 'SHARED', CAST(:content AS JSONB), :mentor, :now)
					""").param("job", id).param("content", content).param("mentor", mentor).param("now", now).update();
			this.jdbc.sql("""
					INSERT INTO job.confirmed_agreement (job_id, version_no, draft_version_no, content, crew_usernames,
					    freeze_committed, customer_account_id, approved_at, mentor_account_id, confirmed_at)
					VALUES (:job, 1, 1, CAST(:content AS JSONB), '{}', false, :owner, :now, :mentor, :now)
					""").param("job", id).param("content", content).param("owner", owner).param("mentor", mentor)
				.param("now", now).update();
		}
		return id;
	}

	/**
	 * An accepted Milestone due 2026-11-20 whose accepted handover was submitted at {@code submitted}, after
	 * {@code roundsUsed} Revision Rounds (FR-62, Story 24.2: none means it was accepted on its first handover).
	 */
	private void milestone(UUID job, Instant submitted, boolean automatic, int roundsUsed) {
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.milestone (id, job_id, position, title, price_vnd, due_on, revision_rounds,
				    revision_rounds_used, created_at, state, funded_at, submitted_at, handover_id, accepted_at, auto_accepted)
				VALUES (:id, :job, 0, 'Đánh giá', 800000, DATE '2026-11-20', 2, :rounds, :now, 'ACCEPTED', :now, :submitted,
				    :handover, :accepted, :automatic)
				""").param("id", UUID.randomUUID()).param("job", job).param("now", now).param("rounds", roundsUsed)
			.param("submitted", Timestamp.from(submitted)).param("handover", UUID.randomUUID())
			.param("accepted", Timestamp.from(submitted.plusSeconds(3600))).param("automatic", automatic).update();
		// As M2 records it (FR-87, AD-48): the first handover's time and its days late against the due date.
		this.jdbc.sql("""
				UPDATE job.milestone SET first_submitted_at = submitted_at, first_days_late = GREATEST(0, CEIL(EXTRACT(EPOCH FROM
				    (submitted_at - ((due_on + 1)::timestamp AT TIME ZONE 'Asia/Ho_Chi_Minh'))) / 86400.0))::INTEGER
				WHERE job_id = :job AND submitted_at IS NOT NULL AND first_submitted_at IS NULL
				""").param("job", job).update();
	}

	private void rating(UUID job, UUID product, UUID customer, UUID mentor, int stars, boolean hidden) {
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO reputation.rating_window (job_id, product_id, customer_account_id, mentor_account_id, job_title,
				    opened_at, ends_at, pair_published_at)
				VALUES (:job, :product, :customer, :mentor, 'Đánh giá sổ đặt bàn', :now, :ends, :now)
				""").param("job", job).param("product", product).param("customer", customer).param("mentor", mentor)
			.param("now", now).param("ends", Timestamp.from(this.clock.instant().plusSeconds(14 * 86_400))).update();
		this.jdbc.sql("""
				INSERT INTO reputation.rating (id, job_id, kind, rater_account_id, ratee_account_id, stars, comment, created_at,
				    hidden_at, hidden_reason)
				VALUES (:id, :job, 'CUSTOMER_TO_MENTOR', :customer, :mentor, :stars, 'Nhận xét', :now, :hidden, :reason)
				""").param("id", UUID.randomUUID()).param("job", job).param("customer", customer).param("mentor", mentor)
			.param("stars", stars).param("now", now).param("hidden", hidden ? now : null)
			.param("reason", hidden ? "Vi phạm quy tắc" : null).update();
	}

	private void teamIssue(UUID job, UUID product, Instant escalated, String ending) {
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO dispute.team_issue (id, job_id, product_id, subject, rating_id, reason, phase, answer_days,
				    escalation_days, raised_at, answer_due_at, escalated_at, ending, ended_at)
				VALUES (:id, :job, :product, 'RATING', :rating, 'Không công bằng', :phase, 3, 3, :now, :now, :escalated, :ending,
				    :ended)
				""").param("id", UUID.randomUUID()).param("job", job).param("product", product).param("rating", UUID.randomUUID())
			.param("phase", ending != null ? "ENDED" : escalated != null ? "ESCALATED" : "ANSWER").param("now", now)
			.param("escalated", escalated == null ? null : Timestamp.from(escalated)).param("ending", ending)
			.param("ended", ending == null ? null : now).update();
	}

	/** A Crew row of the member on the Job, activated when {@code activated} (AD-41). */
	private void crewRow(UUID job, UUID member, boolean activated) {
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :member, :status, :signed, :activated, :now)
				""").param("id", UUID.randomUUID()).param("job", job).param("member", member)
			.param("status", activated ? "ACTIVE" : "ASSIGNED").param("signed", activated ? now : null)
			.param("activated", activated ? now : null).param("now", now).update();
	}

	private RequestPostProcessor admin(Administrator administrator) {
		return IdentityTestSupport.signedIn(this.sessions, administrator.accountId(), Role.ADMINISTRATOR, this.clock.instant());
	}

}
