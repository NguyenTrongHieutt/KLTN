package vn.vibefix.delivery.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import com.jayway.jsonpath.JsonPath;

import tools.jackson.databind.JsonNode;
import vn.vibefix.dispute.internal.DisputeTestSupport;
import vn.vibefix.github.internal.ActionsExchangeSupport;
import vn.vibefix.github.internal.GitHubStub;
import vn.vibefix.github.internal.TestKeys;
import vn.vibefix.identity.internal.AdministratorTestSupport;
import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.job.JobFreezes;
import vn.vibefix.operations.Lane;
import vn.vibefix.operations.internal.OperationWorker;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestPeople;
import vn.vibefix.timers.Deadlines;
import vn.vibefix.timers.internal.DeadlinePoller;

/**
 * Story 8.2 (FR-23, FR-32, AD-11, AD-18, AD-33, NFR-3): a Code Job's handover covers the commits on the
 * Working Repository's default branch since the commit Setup copied. It needs at least one of them, and no
 * change under {@code .github/workflows/}, which the folder's tree at both ends shows even when GitHub's list
 * of changed files stops at 300; vibefix scans no code (Story 23.1), so nothing waits for a scan. "Gửi bàn
 * giao" pins the head on {@code handover/{id}} in the Intermediary Repository with the System's pull request,
 * applies M2, and
 * records each commit with its author's GitHub ID, and the Sensitive
 * Changes. When M2 refuses, the pull request is closed again. A Bug fixing handover carries a
 * preview that responds, or a reason with a "Bản ghi / video" link, up to five images (Story 8.3), and up to ten
 * links that are never requested (Story 24.3). Heads are
 * compared only at acceptance (Story 23.2, D9): a push to the Working Repository voids nothing, and only the
 * acceptance merge's 409, when {@code handover/{id}} no longer holds the Handover Commit, applies M3 with an
 * Administrator alert. M3 and M4 close the older pull request with a reason comment and "(lần {n})" in its
 * title, once, and leave one GitHub shows merged as it is. GitHub and git hosting are {@link GitHubStub}; the
 * sandbox jobs run in process; the preview check is {@link ScriptedPreviewChecks}.
 */
class CodeHandoverIT extends IntegrationTest {

	private static final Path DIRECTORY;

	private static final GitHubStub GITHUB;

	private static final AtomicLong REPOSITORY_IDS = new AtomicLong(990000);

	/** One client address per call of a run, so the exchange's abuse limits never cross tests (AD-34). */
	private static final AtomicLong ADDRESSES = new AtomicLong();

	/** The title the handover's pull request opens with: the Milestone's number and title. */
	private static final String PULL_TITLE = "Bàn giao Giai đoạn 1: Chặn đặt trùng bàn";

	/** AD-46: the one repository of the organization whose GitHub Actions may run. */
	private static final String RUNNER = "vibefix-runner";

	/** The runner's numeric ID, which the copy run's ID token names (Story 23.8a). */
	private static final long RUNNER_ID;

	/** The dev stack's exchange host, which every dispatch names (AD-44). */
	private static final String TUNNEL = "https://exchange.example.test";

	/** N-33's version in force, which "Gửi bàn giao" names and the handover records (FR-25, R28, Story 23.8b). */
	private static final String TEAM_CODE_NOTICE = "1.1";

	/** The Platform App's webhook secret (Story 24.5a), fake and built at run time. */
	private static final byte[] PLATFORM_SECRET;

	static {
		try {
			DIRECTORY = Files.createTempDirectory("code-handover-");
			GITHUB = new GitHubStub(Files.createDirectories(DIRECTORY.resolve("git")));
			PLATFORM_SECRET = ActionsExchangeSupport.webhookSecret(DIRECTORY.resolve("platform-webhook-secret"));
			// AD-46: the runner the organization read-back requires (Story 23.3), which runs the handover copy.
			GITHUB.runner(RUNNER);
			RUNNER_ID = GITHUB.organizationRepositoryId(RUNNER);
			Files.writeString(DIRECTORY.resolve("app-key"), TestKeys.pkcs1());
			// The stand-in for GitHub Actions' OIDC issuer, whose ID tokens a copy run exchanges (Story 23.4).
			ActionsExchangeSupport.issue(GITHUB);
		}
		catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private OperationWorker worker;

	@Autowired
	private AcceptanceMerges acceptanceMerges;

	@Autowired
	private ScriptedPreviewChecks previews;

	@Autowired
	private DeadlinePoller poller;

	@Autowired
	private Deadlines deadlines;

	@Autowired
	private JobFreezes freezes;

	@Autowired
	private TransactionTemplate transactions;

	@Autowired
	private ApplicationContext context;

	@Autowired
	private vn.vibefix.github.ActionsRuns runs;

	private UUID lan;

	private UUID hung;

	/** The Job's one {@code ACTIVE} Crew member, who reads the copy's run row on JOB-5 (Story 23.8b). */
	private UUID vy;

	/** Who hands over in the helpers: the Mentor, or in a Self-mentored Job the Crew member (Story 25.5). */
	private UUID maker;

	private Role makerRole;

	private UUID job;

	private UUID milestone;

	private UUID criterion;

	private String intermediary;

	private String working;

	@DynamicPropertySource
	static void github(DynamicPropertyRegistry registry) {
		registry.add("vibefix.github.api-url", () -> GITHUB.apiUrl().toString());
		registry.add("vibefix.github.git-url", () -> GITHUB.gitUrl().toString());
		registry.add("vibefix.github.platform-app.id", () -> "123456");
		registry.add("vibefix.github.platform-app.installation-id", () -> String.valueOf(GitHubStub.INSTALLATION));
		registry.add("vibefix.github.platform-app.key-file", () -> DIRECTORY.resolve("app-key").toString());
		registry.add("vibefix.github.runner-repository", () -> RUNNER);
		// Story 24.5a: the Platform App's webhook, which tells the copy that the runner's run completed.
		registry.add("vibefix.github.platform-app.webhook-secret-file",
				() -> DIRECTORY.resolve("platform-webhook-secret").toString());
		// Story 23.8a: the handover copy runs on the runner's Actions, which reach the exchange through the dev tunnel.
		registry.add("vibefix.github.exchange.public-url", () -> TUNNEL);
		registry.add("vibefix.github.exchange.issuer", () -> GITHUB.apiUrl().toString());
	}

	@AfterAll
	static void stop() {
		GITHUB.close();
	}

	@BeforeEach
	void anActiveCodeJobAfterItsSetup() throws Exception {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.hung = TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng", List.of(TestPeople.REACT),
				"React");
		this.vy = TestPeople.student(this.jdbc, "Trần Thảo Vy", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		UUID vy = this.vy;
		this.maker = this.hung;
		this.makerRole = Role.MENTOR;
		long id = REPOSITORY_IDS.incrementAndGet();
		String source = "so-dat-ban-" + id;
		GITHUB.source("lan-dev", source);
		UUID product = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ đặt bàn Quán Mây', 'Đặt bàn.', ARRAY['LOVABLE'], :github, :name, 'User', 'main',
				    '1.0', '1.0', '1.0', now(), now())
				""").param("id", product).param("owner", this.lan).param("github", id).param("name", "lan-dev/" + source).update();
		this.job = UUID.randomUUID();
		this.milestone = UUID.randomUUID();
		this.criterion = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, mentor_account_id,
				    selected_application_id, selected_at, version, created_at, updated_at)
				VALUES (:id, :product, :owner, 'ACTIVE', 'Sửa lỗi đặt bàn', 'Lỗi', 'Đúng', 'Khách', ARRAY['BUG_FIX'],
				    'UNDER_2M', DATE '2026-12-01', '{}'::jsonb, 14, :now, :now, :mentor, :application, :now, 5, :now, :now)
				""").param("id", this.job).param("product", product).param("owner", this.lan).param("mentor", this.hung)
			.param("application", UUID.randomUUID()).param("now", now).update();
		String content = """
				{"scope":"Sửa lỗi","priceVnd":1500000,"codeJob":true,"assessment":false,"skills":[],"externalAccess":[],
				 "milestones":[{"id":"%s","title":"Chặn đặt trùng bàn","priceVnd":1500000,"dueOn":"2026-11-20","revisionRounds":2,
				   "criteria":[{"id":"%s","statement":"Hai khách không đặt trùng bàn","checkSteps":"Đặt hai lần cùng giờ"}]}]}
				""".formatted(this.milestone, this.criterion);
		this.jdbc.sql("""
				INSERT INTO job.agreement_version (job_id, version_no, status, content, author_account_id, created_at)
				VALUES (:job, 1, 'SHARED', CAST(:content AS JSONB), :mentor, :now)
				""").param("job", this.job).param("content", content).param("mentor", this.hung).param("now", now).update();
		this.jdbc.sql("""
				INSERT INTO job.confirmed_agreement (job_id, version_no, draft_version_no, content, crew_usernames,
				    freeze_committed, customer_account_id, approved_at, mentor_account_id, confirmed_at)
				VALUES (:job, 1, 1, CAST(:content AS JSONB), '{}', true, :owner, :now, :mentor, :now)
				""").param("job", this.job).param("content", content).param("owner", this.lan).param("mentor", this.hung)
			.param("now", now).update();
		this.jdbc.sql("UPDATE job.job SET agreement_version_no = 1 WHERE id = :id").param("id", this.job).update();
		this.jdbc.sql("""
				INSERT INTO job.milestone (id, job_id, position, title, price_vnd, revision_rounds, created_at, state, funded_at)
				VALUES (:id, :job, 0, 'Chặn đặt trùng bàn', 1500000, 2, now(), 'FUNDED', :funded)
				""").param("id", this.milestone).param("job", this.job)
			.param("funded", Timestamp.from(this.clock.instant().minus(Duration.ofMinutes(1)))).update();
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :student, 'ACTIVE', :signed, :signed, now())
				""").param("id", UUID.randomUUID()).param("job", this.job).param("student", vy)
			.param("signed", Timestamp.from(this.clock.instant().minus(Duration.ofMinutes(5)))).update();
		// The repositories as Setup leaves them (Story 23.3): two private copies at the commit Setup approved, so every
		// pull-request call and the Working head read need contents read, and the pin clones Working with a read token.
		this.intermediary = "job-" + id + "-intermediary";
		this.working = "job-" + id + "-working";
		long intermediaryId = GITHUB.platformRepository(this.intermediary, "lan-dev", source);
		long workingId = GITHUB.platformRepository(this.working, GitHubStub.ORGANIZATION, this.intermediary);
		String approved = GITHUB.head("lan-dev", source, "main");
		this.jdbc.sql("""
				INSERT INTO repo.job_setup (id, job_id, product_id, status, source_full_name, default_branch, head_sha,
				    head_read_at, approved_sha, confirmed_at, intermediary_github_id, intermediary_name, working_github_id,
				    working_name, checked_at, intermediary_at, working_at, copied_at, started_at, finished_at)
				VALUES (:id, :job, :product, 'DONE', :source, 'main', :sha, :now, :sha, :now, :intermediaryId, :intermediary,
				    :workingId, :working, :now, :now, :now, :now, :now, :now)
				""").param("id", UUID.randomUUID()).param("job", this.job).param("product", product)
			.param("source", "lan-dev/" + source).param("sha", approved).param("intermediaryId", intermediaryId)
			.param("intermediary", GitHubStub.ORGANIZATION + "/" + this.intermediary).param("workingId", workingId)
			.param("working", GitHubStub.ORGANIZATION + "/" + this.working).param("now", now).update();
		GITHUB.userIds.put("hung@example.test", 4242L);
	}

	@Test
	void theHandoverIsCopiedOnTheRunnerAndRecordedWithItsCommitsAndSensitiveChanges() throws Exception {
		preflight().andExpect(jsonPath("$.problems").value(Matchers.contains("NO_NEW_COMMITS")));
		// NFR-3: a commit message is text, wherever it shows.
		String message = "SDB-1 Chặn đặt trùng bàn <img src=x onerror=alert(1)>";
		GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n", message,
				"hung@example.test");
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "package.json", "{\"name\":\"quan-may\"}\n",
				"Thêm thư viện nhắc lịch", "unknown@example.test");

		preflight().andExpect(jsonPath("$.problems").isEmpty())
			.andExpect(jsonPath("$.commitCount").value(2))
			.andExpect(jsonPath("$.sensitiveChanges[0].path").value("package.json"))
			.andExpect(jsonPath("$.sensitiveChanges[0].kind").value("DEPENDENCIES"));

		// Story 23.8a: "Gửi bàn giao" answers 202 with its pending submission; no handover exists yet.
		String handover = JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andExpect(jsonPath("$.state").value("PENDING"))
			.andExpect(jsonPath("$.handoverId").doesNotExist())
			.andReturn().getResponse().getContentAsString(), "$.id");
		UUID submission = UUID.fromString(handover);
		assertThat(this.jdbc.sql("SELECT count(*) FROM delivery.handover WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).as("no handover before the copy").isZero();
		// AD-46: the copy holds no busy marker, so acceptance, chat and work go on while the runner copies.
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/busy").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.busy").value(false));

		dispatchCopy();
		UUID correlation = correlation(submission);
		Map<String, Object> run = GITHUB.runs.get(runId(correlation));
		assertThat(run.get("repository_full_name")).isEqualTo(GitHubStub.ORGANIZATION + "/" + RUNNER);
		assertThat(inputs(run)).containsEntry("source_repository", GitHubStub.ORGANIZATION + "/" + this.working)
			.containsEntry("target_repository", GitHubStub.ORGANIZATION + "/" + this.intermediary)
			.containsEntry("target_branch", "handover/" + submission)
			.containsEntry("sha", head)
			.containsEntry("from_sha", startSha());
		copyRunSucceeds(submission, head, List.of("src/booking.js", "package.json"));

		assertThat(GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "handover/" + submission)).isEqualTo(head);
		assertThat(submissionState(submission)).isEqualTo("DONE");
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/handovers/submission").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.state").value("DONE"))
			.andExpect(jsonPath("$.handoverId").value(handover));
		int pull = pull(submission);
		assertThat(GITHUB.pullHeads.get(this.intermediary)).containsEntry(pull, "handover/" + submission);
		assertThat(this.jdbc.sql("SELECT author_github_id FROM delivery.handover_commit WHERE handover_id = :id ORDER BY position")
			.param("id", submission).query(Long.class).list()).containsExactly(4242L, null);
		assertThat(this.jdbc.sql("SELECT state FROM job.milestone WHERE id = :id").param("id", this.milestone)
			.query(String.class).single()).isEqualTo("SUBMITTED");
		assertThat(this.jdbc.sql("SELECT commits_truncated FROM delivery.handover WHERE id = :id").param("id", submission)
			.query(Boolean.class).single()).as("a reported list is never truncated").isFalse();
		this.mvc.perform(get("/api/v1/handovers/" + handover).with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.code.handoverCommit").value(head))
			.andExpect(jsonPath("$.code.commits.length()").value(2))
			.andExpect(jsonPath("$.code.commits[0].message").value(message))
			.andExpect(jsonPath("$.code.commits[0].workItemKeys").doesNotExist())
			.andExpect(jsonPath("$.code.unattributed").value(1))
			.andExpect(jsonPath("$.preview.preview.domain").value("so-dat-ban-gd1.vercel.app"))
			.andExpect(jsonPath("$.preview.preview.checkedAt").exists());
		this.mvc.perform(get("/api/v1/handovers/" + handover).with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.preview.preview.url").value("https://so-dat-ban-gd1.vercel.app"))
			.andExpect(jsonPath("$.preview.preview.checkedAt").doesNotExist())
			.andExpect(jsonPath("$.code.sensitiveChanges[0].kind").value("DEPENDENCIES"))
			.andExpect(jsonPath("$.code.sensitiveChangeCount").value(1));
	}

	@Autowired
	private vn.vibefix.github.PlatformRepositories platformRepositories;

	/**
	 * Story 26.7 (R87): the fixture's Job as one that started from the platform's own commit. Its Product has no linked
	 * repository, and both repositories start from one first commit, made the way J7 makes it.
	 */
	private void startedFromThePlatformCommit() {
		UUID product = vn.vibefix.support.TestProducts.of(this.jdbc, this.job);
		vn.vibefix.support.TestProducts.unlink(this.jdbc, product);
		long id = REPOSITORY_IDS.incrementAndGet();
		this.intermediary = "job-" + id + "-intermediary";
		this.working = "job-" + id + "-working";
		vn.vibefix.github.PlatformRepositories.PlatformRepository intermediary = this.platformRepositories
			.create(this.intermediary);
		vn.vibefix.github.PlatformRepositories.PlatformRepository working = this.platformRepositories.create(this.working);
		String readme = "# Sửa lỗi đặt bàn\n";
		vn.vibefix.github.PlatformRepositories.Seed seed = this.platformRepositories.seed(intermediary, readme,
				"Khởi tạo kho mã cho công việc");
		this.platformRepositories.seed(working, readme, "Khởi tạo kho mã cho công việc");
		this.platformRepositories.shareSeed(intermediary, seed, working);
		this.jdbc.sql("DELETE FROM repo.job_setup WHERE job_id = :job").param("job", this.job).update();
		this.jdbc.sql("""
				INSERT INTO repo.job_setup (id, job_id, product_id, status, seeded, customer_read, default_branch, head_sha,
				    head_read_at, approved_sha, intermediary_github_id, intermediary_name, working_github_id, working_name,
				    intermediary_at, working_at, copied_at, started_at, finished_at)
				VALUES (:id, :job, :product, 'DONE', TRUE, FALSE, :branch, :sha, :now, :sha, :intermediaryId, :intermediary,
				    :workingId, :working, :now, :now, :now, :now, :now)
				""").param("id", UUID.randomUUID()).param("job", this.job).param("product", product)
			.param("branch", seed.branch()).param("sha", seed.sha()).param("intermediaryId", intermediary.id())
			.param("intermediary", intermediary.fullName()).param("workingId", working.id())
			.param("working", working.fullName()).param("now", Timestamp.from(this.clock.instant())).update();
	}

	/**
	 * Story 26.7 (R87; Spike S7 part B): the first handover of a Job that started from the platform's commit. Its range
	 * starts at that commit, which both repositories hold, so the runner copies it, the pull request opens against the
	 * Intermediary's default branch, and the acceptance merges it, as for a Job that copied a Source Repository.
	 */
	@Test
	void theFirstHandoverOfAJobStartedFromThePlatformCommitIsCopiedAndMerged() throws Exception {
		startedFromThePlatformCommit();
		String seed = startSha();
		assertThat(GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "main")).isEqualTo(seed);
		assertThat(GITHUB.head(GitHubStub.ORGANIZATION, this.working, "main")).as("one commit in both").isEqualTo(seed);
		preflight().andExpect(jsonPath("$.problems").value(Matchers.contains("NO_NEW_COMMITS")));
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n",
				"Sửa lỗi", "hung@example.test");
		preflight().andExpect(jsonPath("$.problems").isEmpty()).andExpect(jsonPath("$.commitCount").value(1));

		UUID handover = UUID.fromString(JsonPath.read(handOver(version()).andExpect(status().isAccepted())
			.andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		assertThat(inputs(GITHUB.runs.get(runId(correlation(handover)))))
			.containsEntry("source_repository", GitHubStub.ORGANIZATION + "/" + this.working)
			.containsEntry("target_repository", GitHubStub.ORGANIZATION + "/" + this.intermediary)
			.containsEntry("sha", head)
			.containsEntry("from_sha", seed);
		copyRunSucceeds(handover, head, List.of("src/booking.js"));

		assertThat(GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "handover/" + handover)).isEqualTo(head);
		int pull = pull(handover);
		assertThat(GITHUB.pullHeads.get(this.intermediary)).containsEntry(pull, "handover/" + handover);
		assertThat(milestoneState()).isEqualTo("SUBMITTED");

		fundForRelease();
		accept(handover, version()).andExpect(status().isOk()).andExpect(jsonPath("$.acceptance").value("MERGING"));
		this.worker.runDue(Lane.GITHUB_SHORT);

		assertThat(acceptance(handover)).isEqualTo("DONE");
		assertThat(milestoneState()).isEqualTo("ACCEPTED");
		assertThat(GITHUB.mergedPulls).contains(this.intermediary + "#" + pull);
	}

	/** The form's own hint: GitHub's compare shows the change, so "Gửi bàn giao" never starts a copy. */
	@Test
	void aChangeTheCompareShowsUnderTheWorkflowsFolderIsRefusedOnTheForm() throws Exception {
		GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", ".github/workflows/ci.yml", "on: [push, pull_request]\n",
				"Chạy kiểm thử", "hung@example.test");

		preflight().andExpect(jsonPath("$.problems").value(Matchers.contains("WORKFLOW_FILES_CHANGED")));
		handOver(5).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.reason").value("WORKFLOW_FILES_CHANGED"));
		assertThat(this.jdbc.sql("SELECT count(*) FROM delivery.handover_submission").query(Long.class).single()).isZero();
		assertThat(GITHUB.pullHeads.getOrDefault(this.intermediary, Map.of())).isEmpty();
	}

	/**
	 * FR-32, N-16: GitHub's compare lists 300 files at most, so a workflow change can hide past it. The run reads the
	 * whole range with {@code git diff --quiet} and reports it; the submission is refused and nothing is pushed.
	 */
	@Test
	void aWorkflowChangeHiddenBehind300ListedFilesIsRefusedByTheRunsReport() throws Exception {
		UUID admin = AdministratorTestSupport.create(this.context, "quan.le@vibefix.test", "Lê Quân").accountId();
		Map<String, String> files = padding("pad");
		files.put(".github/workflows/ci.yml", "on: [push, pull_request]\n");
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", files, List.of(), "Chạy kiểm thử",
				"hung@example.test");

		preflight().andExpect(jsonPath("$.problems").isEmpty());
		UUID submission = UUID.fromString(JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		// Story 24.5a: the report wakes the copy, which ends at once, before the run itself completes.
		copyRunReports(submission, true, List.of(".github/workflows/ci.yml"));
		woken();
		awaitSubmission(submission);

		assertThat(submissionState(submission)).isEqualTo("REFUSED:WORKFLOW_FILES_CHANGED");
		assertThat(GITHUB.runs.get(runId(correlation(submission))).get("status")).as("the run had not completed")
			.isNotEqualTo("completed");
		assertThat(this.jdbc.sql("SELECT count(*) FROM delivery.handover WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).isZero();
		assertThat(GITHUB.pullHeads.getOrDefault(this.intermediary, Map.of())).isEmpty();
		assertThat(GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "handover/" + submission)).isNull();
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/handovers/submission").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.state").value("REFUSED"))
			.andExpect(jsonPath("$.reason").value("WORKFLOW_FILES_CHANGED"))
			.andExpect(jsonPath("$.reasonModule").value("delivery"));
		// N-16 is the handover's own content, not the runner going wrong: no Administrator is alerted (R30).
		awaitPublications();
		assertThat(runnerAlerts(admin)).isEmpty();
		assertThat(head).isNotBlank();
	}

	/** FR-32: the Sensitive Changes come from the run's full list, not from the compare's 300. */
	@Test
	void theSensitiveChangesComeFromTheRunsFullList() throws Exception {
		Map<String, String> files = padding("pad");
		files.put("package.json", "{\"name\":\"quan-may\"}\n");
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", files, List.of(), "Dọn dẹp",
				"hung@example.test");
		preflight().andExpect(jsonPath("$.sensitiveChanges").isEmpty());

		UUID submission = UUID.fromString(JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		copyRunSucceeds(submission, head, List.of("-pad/000.txt", "package.json"));

		assertThat(this.jdbc.sql("""
				SELECT path || ' ' || kind FROM delivery.handover_sensitive_change WHERE handover_id = :id ORDER BY position
				""").param("id", submission).query(String.class).list()).containsExactly("package.json DEPENDENCIES");
	}

	/**
	 * FR-25, R28 (Story 23.8b): vibefix scans no team code, so a Code Job's handover carries N-33's Mentor
	 * confirmation at the version in force. One missing or stale answers {@code NOTICE_REQUIRED} and writes
	 * nothing; the one that passes is recorded with the handover, and so is the account that ticked it.
	 */
	@Test
	void theMentorsDutyConfirmationIsRequiredAtItsVersionAndRecordedWithTheHandover() throws Exception {
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n",
				"Sửa lỗi", "hung@example.test");

		handOver(5, null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.reason").value("NOTICE_REQUIRED"));
		handOver(5, "0.9").andExpect(status().isBadRequest()).andExpect(jsonPath("$.reason").value("NOTICE_REQUIRED"));
		assertThat(this.jdbc.sql("SELECT count(*) FROM delivery.handover_submission").query(Long.class).single()).isZero();

		UUID handover = copied(5, head, List.of("src/booking.js"));

		assertThat(this.jdbc.sql("""
				SELECT team_code_notice_version || ' ' || (team_code_account_id = :mentor)
				    || ' ' || (team_code_confirmed_at IS NOT NULL)
				FROM delivery.handover WHERE id = :id
				""").param("mentor", this.hung).param("id", handover).query(String.class).single())
			.isEqualTo(TEAM_CODE_NOTICE + " true true");
	}

	/**
	 * UX-DR115, AD-46 (Story 23.8b): while the runner copies, the Mentor and the Crew read the run's own state on
	 * JOB-5, with no run link, and the Customer is told nothing until the pull request is open.
	 */
	@Test
	void theCopysRunStateIsReadByTheTeamAndNeverByTheCustomer() throws Exception {
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n",
				"Sửa lỗi", "hung@example.test");
		UUID submission = UUID.fromString(JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andExpect(jsonPath("$.runStatus").doesNotExist())
			.andReturn().getResponse().getContentAsString(), "$.id"));

		dispatchCopy();

		// Dispatched but not read yet: the row shows no state, which the status row reads as "Đang chờ GitHub".
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/handovers/submission").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.state").value("PENDING"))
			.andExpect(jsonPath("$.number").value(1))
			.andExpect(jsonPath("$.runStatus").doesNotExist());
		// Story 24.5a: a clean report wakes the copy, which reads its run, still queued, and waits for it again.
		copyRunReports(submission, false, List.of("src/booking.js"));
		woken();

		this.mvc.perform(get("/api/v1/boards/" + this.job + "/handovers/submission").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.state").value("PENDING"))
			.andExpect(jsonPath("$.runStatus").value("QUEUED"))
			.andExpect(jsonPath("$.runConclusion").doesNotExist());
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/handovers/submission").with(as(this.vy, Role.STUDENT)))
			.andExpect(jsonPath("$.runStatus").value("QUEUED"));
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/handovers/submission").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.reason").value("TEAM_ONLY"));
		UUID correlation = correlation(submission);
		assertThat(nextAttempt(submission)).as("it waits for the run, its backstop the correlation's end of life")
			.isEqualTo(dispatchedAt(submission).plus(vn.vibefix.github.ActionsRuns.CORRELATION_LIFETIME));

		GITHUB.copyCommit(GitHubStub.ORGANIZATION, this.working, head, this.intermediary, "handover/" + submission);
		GITHUB.completeRun(runId(correlation), "success");
		runCompleted(correlation);
		awaitSubmission(submission);

		this.mvc.perform(get("/api/v1/boards/" + this.job + "/handovers/submission").with(as(this.vy, Role.STUDENT)))
			.andExpect(jsonPath("$.state").value("DONE"))
			.andExpect(jsonPath("$.runStatus").value("COMPLETED"))
			.andExpect(jsonPath("$.runConclusion").value("success"));
	}

	/**
	 * FR-32 (Story 23.8b): "Chi tiết kỹ thuật" links the pull request's changes and the {@code handover/{id}}
	 * branch in the Intermediary, with their domain, for the Customer and for the team alike; the Customer's own
	 * line tells them to accept the read invitation first, which the SPA adds.
	 */
	@Test
	void theReportLinksThePullRequestsChangesAndTheHandoverBranch() throws Exception {
		UUID handover = handedOver();
		String intermediary = "https://github.com/" + GitHubStub.ORGANIZATION + "/" + this.intermediary;

		for (UUID reader : List.of(this.lan, this.hung, this.vy)) {
			Role role = reader.equals(this.lan) ? Role.CUSTOMER : reader.equals(this.hung) ? Role.MENTOR : Role.STUDENT;
			this.mvc.perform(get("/api/v1/handovers/" + handover).with(as(reader, role)))
				.andExpect(jsonPath("$.code.diff.url").value(intermediary + "/pull/" + pull(handover) + "/files"))
				.andExpect(jsonPath("$.code.diff.domain").value("github.com"))
				.andExpect(jsonPath("$.code.branch.url").value(intermediary + "/tree/handover/" + handover))
				.andExpect(jsonPath("$.code.branch.domain").value("github.com"));
		}
	}

	/** A run that failed after its attempts, and one the exchange refused, each end the submission with its reason. */
	@Test
	void aFailedRunEndsTheSubmissionWithItsReasonAndNoHandover() throws Exception {
		UUID admin = AdministratorTestSupport.create(this.context, "quan.le@vibefix.test", "Lê Quân").accountId();
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n",
				"Sửa lỗi", "hung@example.test");
		UUID submission = UUID.fromString(JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andReturn().getResponse().getContentAsString(), "$.id"));

		for (int attempt = 1; attempt <= 8 && "PENDING".equals(submissionState(submission)); attempt++) {
			dispatchCopy();
			GITHUB.completeRun(runId(correlation(submission)), "failure");
			runCompleted(correlation(submission));
			this.clock.advance(Duration.ofHours(1));
		}
		awaitPublications();

		assertThat(submissionState(submission)).isEqualTo("REFUSED:RUN_FAILED");
		// R30, AD-46: every Administrator hears it once, with the Milestone and the run's own page on GitHub.
		assertThat(runnerAlerts(admin)).containsExactly("1 RUN_FAILED true");
		assertThat(this.jdbc.sql("SELECT count(*) FROM delivery.handover WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).isZero();
		assertThat(this.jdbc.sql("""
				SELECT status FROM operations.external_operation WHERE type = 'repo.handover_copy'
				    AND payload ->> 'submissionId' = :id
				""").param("id", submission.toString()).query(String.class).single()).as("FR-64").isEqualTo("FAILED");
		assertThat(head).isNotBlank();
		// The Mentor sends it again once the runner works.
		preflight().andExpect(jsonPath("$.problems").isEmpty());
	}

	/** A push to Working after the submission changes nothing: the run copies exactly the Handover Commit. */
	@Test
	void theRunCopiesTheCommitTheMentorSentEvenAfterAPush() throws Exception {
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n",
				"Sửa lỗi", "hung@example.test");
		UUID submission = UUID.fromString(JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = 'later';\n",
				"Sửa thêm", "hung@example.test");

		copyRunSucceeds(submission, head, List.of("src/booking.js"));

		assertThat(handoverCommit(submission)).isEqualTo(head);
		assertThat(GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "handover/" + submission)).isEqualTo(head);
	}

	/** M2 refused at the end of the copy: the submission ends with its reason and the pull request is closed again. */
	@Test
	void whenM2RefusesTheSubmissionEndsAndThePullRequestIsClosedAgain() throws Exception {
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n",
				"Sửa lỗi", "hung@example.test");
		UUID submission = UUID.fromString(JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		// The Job's version moved while the runner copied, so M2 answers STALE.
		this.jdbc.sql("UPDATE job.job SET version = version + 1 WHERE id = :id").param("id", this.job).update();

		copyRunSucceeds(submission, head, List.of("src/booking.js"));

		assertThat(submissionState(submission)).isEqualTo("REFUSED:STATE_CHANGED");
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/handovers/submission").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.reason").value("STATE_CHANGED"))
			// M2's own reason, which the screen reads in job's catalogue, not delivery's.
			.andExpect(jsonPath("$.reasonModule").value("job"));
		assertThat(this.jdbc.sql("SELECT count(*) FROM delivery.handover WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).isZero();
		assertThat(GITHUB.pullHeads.get(this.intermediary)).hasSize(1);
		int pull = GITHUB.pullHeads.get(this.intermediary).keySet().iterator().next();
		assertThat(GITHUB.closedPulls).contains(this.intermediary + "#" + pull);
	}

	/** A report vibefix refuses is no report: the run fails, and the handover is never recorded from a part list. */
	@Test
	void aSecondReportOfOneRunIsARefusedReplay() throws Exception {
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n",
				"Sửa lỗi", "hung@example.test");
		UUID submission = UUID.fromString(JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		UUID correlation = correlation(submission);
		exchangeIdToken(correlation);

		report(correlation, false, List.of("src/booking.js")).andExpect(status().isNoContent());
		report(correlation, true, List.of(".github/workflows/ci.yml")).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.reason").value("REPLAY"));

		GITHUB.copyCommit(GitHubStub.ORGANIZATION, this.working, head, this.intermediary, "handover/" + submission);
		GITHUB.completeRun(runId(correlation), "success");
		runCompleted(correlation);
		awaitHandover(submission);
		assertThat(this.jdbc.sql("""
				SELECT path FROM delivery.handover_sensitive_change WHERE handover_id = :id
				""").param("id", submission).query(String.class).list()).as("the first report decides").isEmpty();
	}

	@Test
	void noWorkflowsFolderAtEitherEndIsAllowed() throws Exception {
		// Setup copied a commit without the folder.
		startAt(GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", Map.of(), List.of(".github/workflows"),
				"Bỏ thư mục cấu hình", "hung@example.test"));
		GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n", "Sửa lỗi",
				"hung@example.test");

		preflight().andExpect(jsonPath("$.problems").isEmpty());
		handOver(5).andExpect(status().isAccepted());
	}

	@Test
	void whenGitHubCannotReadTheRangeTheRepositoryIsUnreadableAndNothingIsSubmitted() throws Exception {
		GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n", "Sửa lỗi",
				"hung@example.test");

		GITHUB.unavailable.add("GET /repos/" + GitHubStub.ORGANIZATION + "/" + this.working + "/compare/");
		try {
			preflight().andExpect(jsonPath("$.problems").value(Matchers.contains("REPOSITORY_UNREADABLE")));
			handOver(5).andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.reason").value("REPOSITORY_UNREADABLE"));
		}
		finally {
			GITHUB.unavailable.remove("GET /repos/" + GitHubStub.ORGANIZATION + "/" + this.working + "/compare/");
		}
		assertThat(this.jdbc.sql("SELECT count(*) FROM delivery.handover_submission").query(Long.class).single()).isZero();
		assertThat(GITHUB.pullHeads.getOrDefault(this.intermediary, Map.of())).isEmpty();
		preflight().andExpect(jsonPath("$.problems").isEmpty());
	}

	/**
	 * Story 24.2: a submission sent before this story holds in its draft the notes on the Work Items that were not
	 * done ({@code itemNotes}, Story 23.8a). The record no longer has that field, and the draft is read back from
	 * JSONB when the copy ends, so a field the record lost must not fail that read: the handover would be lost
	 * together with the run that carried it, and the Milestone would sit in Funded with its commits already pushed.
	 */
	@Test
	void aSubmissionSentBeforeTheBoardWasRetiredIsStillRecordedWhenItsCopyEnds() throws Exception {
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js",
				"export const free = true;\n", "Sửa lỗi", "hung@example.test");
		UUID submission = UUID.fromString(JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andReturn()
			.getResponse()
			.getContentAsString(), "$.id"));
		this.jdbc.sql("""
				UPDATE delivery.handover_submission
				SET draft = jsonb_set(draft, '{itemNotes}', CAST(:notes AS JSONB), true)
				WHERE id = :id
				""")
			.param("notes", "[{\"workItemId\": \"" + UUID.randomUUID() + "\", \"key\": \"SDB-7\","
					+ " \"title\": \"Sửa trang đặt bàn\", \"note\": \"Chưa làm kịp giai đoạn này\"}]")
			.param("id", submission)
			.update();

		dispatchCopy();
		copyRunSucceeds(submission, head, List.of("src/booking.js"));

		assertThat(handoverStatus(submission)).as("the handover was recorded from the legacy draft").isEqualTo("SUBMITTED");
		assertThat(this.jdbc.sql("""
				SELECT met || ' ' || note FROM delivery.handover_criterion WHERE handover_id = :id
				""").param("id", submission).query(String.class).single())
			.as("the Mentor's own marks came through the read")
			.isEqualTo("true Đạt: không còn đặt trùng.");
	}

	/** One copy at a time: a second "Gửi bàn giao" while the runner copies is refused. */
	@Test
	void aSecondHandoverWhileTheRunnerCopiesIsRefused() throws Exception {
		GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n", "Sửa lỗi",
				"hung@example.test");
		handOver(5).andExpect(status().isAccepted());

		preflight().andExpect(jsonPath("$.problems").value(Matchers.contains("HANDOVER_COPYING")));
		handOver(5).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.reason").value("HANDOVER_COPYING"));
	}

	/**
	 * The workflow's new-branch guard refuses every later run once {@code handover/{id}} exists, so a run that
	 * pushed and then failed is not copied again: the next attempt reads the branch back and carries on.
	 */
	@Test
	void aRunThatPushedAndThenFailedReachesThePullRequestOnTheNextAttempt() throws Exception {
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js",
				"export const free = true;\n", "Sửa lỗi", "hung@example.test");
		UUID submission = UUID.fromString(JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		UUID first = correlation(submission);
		copyRunReports(submission, false, List.of("src/booking.js"));
		GITHUB.copyCommit(GitHubStub.ORGANIZATION, this.working, head, this.intermediary, "handover/" + submission);
		// The run pushed, then its own read-back step failed, so GitHub shows it failed.
		GITHUB.completeRun(runId(first), "failure");
		runCompleted(first);
		assertThat(submissionState(submission)).as("the attempt is spent, not refused").isEqualTo("PENDING");

		this.clock.advance(Duration.ofMinutes(5));
		this.worker.runDue(Lane.GITHUB_LONG);
		awaitSubmission(submission);

		assertThat(correlation(submission)).as("no second run was dispatched").isEqualTo(first);
		assertThat(submissionState(submission)).isEqualTo("DONE");
		assertThat(GITHUB.pullHeads.get(this.intermediary)).containsEntry(pull(submission), "handover/" + submission);
		assertThat(handoverCommit(submission)).isEqualTo(head);
	}

	/** AD-46: a run that says success but left another commit on the branch opens nothing and records nothing. */
	@Test
	void aSuccessfulRunWhoseBranchHoldsAnotherCommitIsNotReadBack() throws Exception {
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js",
				"export const free = true;\n", "Sửa lỗi", "hung@example.test");
		String other = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js",
				"export const free = 'other';\n", "Sửa thêm", "hung@example.test");
		UUID submission = UUID.fromString(JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		copyRunReports(submission, false, List.of("src/booking.js"));
		// The run pushed another commit than the Handover Commit, so the read-back differs.
		GITHUB.copyCommit(GitHubStub.ORGANIZATION, this.working, head, this.intermediary, "handover/" + submission);
		GITHUB.completeRun(runId(correlation(submission)), "success");
		runCompleted(correlation(submission));

		assertThat(other).isNotEqualTo(head);
		assertThat(handoverCommitOf(submission)).as("the Mentor sent the later head").isEqualTo(other);
		assertThat(runConclusion(submission)).isEqualTo("not_read_back");
		assertThat(submissionState(submission)).isEqualTo("PENDING");
		assertThat(GITHUB.pullHeads.getOrDefault(this.intermediary, Map.of())).isEmpty();
		assertThat(this.jdbc.sql("SELECT count(*) FROM delivery.handover WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).isZero();
	}

	/**
	 * Story 24.5a: a copy whose run completed but whose delivery never came (the webhooks not set up, or the delivery
	 * lost) is read once when its one {@code repo.actions_run_timeout} Deadline comes, and resolves as if it had.
	 */
	@Test
	void aCompletedCopyWhoseEventNeverCameResolvesAtItsDeadline() throws Exception {
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js",
				"export const free = true;\n", "Sửa lỗi", "hung@example.test");
		UUID submission = UUID.fromString(JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		UUID correlation = correlation(submission);
		java.time.Instant due = dispatchedAt(submission).plus(vn.vibefix.github.ActionsRuns.RUN_TIMEOUT);
		assertThat(timeouts(correlation)).as("one, not pausable, of the Job, at the run's own timeout")
			.containsExactly("PENDING " + this.job + " repo.handover_copy false " + due);
		copyRunReports(submission, false, List.of("src/booking.js"));
		woken();
		GITHUB.copyCommit(GitHubStub.ORGANIZATION, this.working, head, this.intermediary, "handover/" + submission);
		GITHUB.completeRun(runId(correlation), "success");

		this.clock.setInstant(due);
		this.poller.runDue();
		assertThat(timeouts(correlation)).singleElement().asString().startsWith("FIRED ");
		this.worker.runDue(Lane.GITHUB_LONG);
		awaitSubmission(submission);

		assertThat(submissionState(submission)).isEqualTo("DONE");
		assertThat(runConclusion(submission)).isEqualTo("success");
	}

	/**
	 * Story 24.5a: a copy whose run is still unfinished when its Deadline comes reads it once and gives it up: the
	 * correlation closed, so it can never exchange, and the run cancelled.
	 */
	@Test
	void aCopyWhoseRunIsStillOutAtItsDeadlineIsClosedAndCancelled() throws Exception {
		GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n",
				"Sửa lỗi", "hung@example.test");
		UUID submission = UUID.fromString(JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		UUID correlation = correlation(submission);
		long run = runId(correlation);
		GITHUB.startRun(run);

		this.clock.setInstant(dispatchedAt(submission).plus(vn.vibefix.github.ActionsRuns.RUN_TIMEOUT));
		this.poller.runDue();
		assertThat(timeouts(correlation)).singleElement().asString().startsWith("FIRED ");
		this.worker.runDue(Lane.GITHUB_LONG);
		awaitPublications();

		assertThat(runConclusion(submission)).isEqualTo("timed_out");
		assertThat(this.runs.correlation(correlation).orElseThrow().status()).as("closed")
			.isEqualTo(vn.vibefix.github.ActionsRuns.Status.EXPIRED);
		assertThat(GITHUB.seen).as("and its run cancelled").anyMatch(request -> request.method().equals("POST")
				&& request.path().equals("/repos/" + GitHubStub.ORGANIZATION + "/" + RUNNER + "/actions/runs/" + run + "/cancel"));
		assertThat(GITHUB.runs.get(run).get("conclusion")).isEqualTo("cancelled");
		assertThat(submissionState(submission)).as("the lane tries again").isEqualTo("PENDING");
	}

	/** A correlation the exchange refused ends the submission: a second run would be refused the same way. */
	@Test
	void aCorrelationTheExchangeRefusesEndsTheSubmission() throws Exception {
		UUID admin = AdministratorTestSupport.create(this.context, "quan.le@vibefix.test", "Lê Quân").accountId();
		GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n",
				"Sửa lỗi", "hung@example.test");
		UUID submission = UUID.fromString(JsonPath.read(handOver(5).andExpect(status().isAccepted())
			.andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		UUID correlation = correlation(submission);
		// The run's ID token names another runner than the correlation's target, as a forged one would.
		this.mvc
			.perform(ActionsExchangeSupport.exchange(
					ActionsExchangeSupport.idToken(GITHUB, this.clock.instant(), runId(correlation), RUNNER_ID + 1),
					correlation, address()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.reason").value("REPOSITORY"));
		// Story 24.5a: the refusal wakes the copy; the refused run's completion names no correlation.
		GITHUB.completeRun(runId(correlation), "failure");
		runCompleted(correlation);
		awaitSubmission(submission);

		assertThat(submissionState(submission)).isEqualTo("REFUSED:EXCHANGE_REFUSED");
		assertThat(GITHUB.pullHeads.getOrDefault(this.intermediary, Map.of())).isEmpty();
		assertThat(GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "handover/" + submission)).isNull();
		// R30, AD-46: a run that never got its token is the runner going wrong, so every Administrator hears it.
		awaitPublications();
		assertThat(runnerAlerts(admin)).containsExactly("1 EXCHANGE_REFUSED true");
	}

	/** FR-32: a run that pushed but reported no readable list records no handover and opens no pull request. */
	@Test
	void aRunWithNoReadableReportEndsTheSubmissionAndOpensNoPullRequest() throws Exception {
		UUID admin = AdministratorTestSupport.create(this.context, "quan.le@vibefix.test", "Lê Quân").accountId();
		for (boolean corrupt : new boolean[] { false, true }) {
			String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js",
					"export const free = " + corrupt + ";\n", "Sửa lỗi", "hung@example.test");
			UUID submission = UUID.fromString(JsonPath.read(handOver(version()).andExpect(status().isAccepted())
				.andReturn().getResponse().getContentAsString(), "$.id"));
			dispatchCopy();
			UUID correlation = correlation(submission);
			if (corrupt) {
				// A report that was taken whole and no longer reads back: its stored bytes are not gzip any more.
				copyRunReports(submission, false, List.of("src/booking.js"));
				this.jdbc.sql("DELETE FROM github.exchange_report WHERE correlation_id = :id")
					.param("id", correlation)
					.update();
				this.jdbc.sql("""
						INSERT INTO github.exchange_report (correlation_id, workflows_changed, paths_gzip, path_count,
						    reported_at)
						VALUES (:id, FALSE, :bytes, 1, now())
						""").param("id", correlation).param("bytes", new byte[] { 1, 2, 3 }).update();
			}
			else {
				exchangeIdToken(correlation);
			}
			GITHUB.copyCommit(GitHubStub.ORGANIZATION, this.working, head, this.intermediary, "handover/" + submission);
			GITHUB.completeRun(runId(correlation), "success");
			runCompleted(correlation);
			awaitSubmission(submission);

			assertThat(submissionState(submission)).as("corrupt: %s", corrupt).isEqualTo("REFUSED:PATH_LIST_UNREADABLE");
			assertThat(this.jdbc.sql("SELECT count(*) FROM delivery.handover WHERE id = :id").param("id", submission)
				.query(Long.class).single()).isZero();
			// A list that does not read back is read before the pull request, so none was opened to close.
			assertThat(GITHUB.pullHeads.getOrDefault(this.intermediary, Map.of())).as("corrupt: %s", corrupt).isEmpty();
		}
		// R30, AD-46: both runs brought back no readable list, which is the runner going wrong: one alert each.
		awaitPublications();
		assertThat(runnerAlerts(admin)).containsExactly("1 PATH_LIST_UNREADABLE true", "1 PATH_LIST_UNREADABLE true");
	}

	/**
	 * The partial unique index is what keeps a second copy of one Milestone out, now that no busy marker does
	 * (AD-46): a submission the preflight did not see, as a race would leave it, is refused rather than a 500.
	 */
	@Test
	void aSecondSubmissionOfOneMilestoneIsRefusedByItsIndex() throws Exception {
		GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n",
				"Sửa lỗi", "hung@example.test");
		// A pending submission of this Milestone under another Job, which copying(jobId) does not see.
		this.jdbc.sql("""
				INSERT INTO delivery.handover_submission (id, job_id, product_id, milestone_id, milestone_number,
				    mentor_account_id, customer_account_id, job_version, range_start, handover_commit, draft, status, created_at)
				VALUES (:id, :job, :product, :milestone, 1, :mentor, :customer, 5, :from, :commit, '{}'::JSONB, 'PENDING', now())
				""")
			.param("id", UUID.randomUUID())
			.param("job", UUID.randomUUID())
			.param("product", UUID.randomUUID())
			.param("milestone", this.milestone)
			.param("mentor", this.hung)
			.param("customer", this.lan)
			.param("from", "1f".repeat(20))
			.param("commit", "2e".repeat(20))
			.update();

		handOver(5).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.reason").value("HANDOVER_COPYING"));

		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM delivery.handover_submission WHERE job_id = :job
				""").param("job", this.job).query(Long.class).single()).as("nothing was written").isZero();
	}

	/** 300 files whose paths sort before {@code .github}, so GitHub's compare lists them and stops. */
	private static Map<String, String> padding(String content) {
		Map<String, String> files = new LinkedHashMap<>();
		for (int file = 0; file < 300; file++) {
			files.put("-pad/%03d.txt".formatted(file), content + " " + file + "\n");
		}
		return files;
	}

	/** The range starts at {@code sha}, as if Setup had copied that commit. */
	private void startAt(String sha) {
		this.jdbc.sql("UPDATE repo.job_setup SET approved_sha = :sha WHERE job_id = :job").param("sha", sha).param("job", this.job)
			.update();
	}

	/** Where the Job's first handover range starts: the commit Setup copied. */
	private String startSha() {
		return this.jdbc.sql("SELECT approved_sha FROM repo.job_setup WHERE job_id = :job").param("job", this.job)
			.query(String.class).single();
	}

	/**
	 * Story 24.3 (D3, FR-32): with no preview, the reason comes with at least one "Bản ghi / video" link, which takes
	 * the place of the recording's own field; a document link is not a recording, and a recording without a reason
	 * is no reason. Only the preview is ever checked.
	 */
	@Test
	void aBugFixNeedsAPreviewThatRespondsOrAReasonWithAVideoLink() throws Exception {
		GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = true;\n", "Sửa lỗi",
				"hung@example.test");
		preflight().andExpect(jsonPath("$.previewRequired").value(true));
		String video = link("VIDEO", "https://www.loom.com/share/abc", "Quay lại thao tác đặt bàn");
		String document = link("DOCUMENT", "https://docs.google.com/document/d/huong-dan", "Hướng dẫn thử");

		handOverWith("").andExpect(status().isBadRequest()).andExpect(jsonPath("$.reason").value("PREVIEW_REQUIRED"));
		handOverWith(",\"previewUrl\":\"http://so-dat-ban.vercel.app\"").andExpect(status().isBadRequest());
		handOverWith(",\"previewUrl\":\"https://a.vercel.app\",\"noPreviewReason\":\"Không có máy chủ thử\",\"links\":["
				+ video + "]")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("PREVIEW_OR_RECORDING"));
		handOverWith(",\"noPreviewReason\":\"Không có máy chủ thử\",\"links\":[" + document + "," + document + "]")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("RECORDING_REASON_MISSING"));
		handOverWith(",\"links\":[" + video + "]").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("PREVIEW_REQUIRED"));
		String dead = "https://dead-" + UUID.randomUUID() + ".vercel.app";
		this.previews.unreachable(dead);
		this.mvc.perform(post("/api/v1/boards/" + this.job + "/handovers/preview-check").with(as(this.hung, Role.MENTOR))
			.with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"url\":\"" + dead + "\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.reachable").value(false))
			.andExpect(jsonPath("$.domain").value(dead.substring("https://".length())));
		handOverWith(",\"previewUrl\":\"" + dead + "\"").andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("PREVIEW_UNREACHABLE"));
		assertThat(GITHUB.pullHeads.getOrDefault(this.intermediary, Map.of())).as("nothing pinned").isEmpty();

		List<String> uploads = new java.util.ArrayList<>();
		for (int image = 0; image < 6; image++) {
			uploads.add(upload());
		}
		preflight().andExpect(jsonPath("$.screenshots.length()").value(6));
		String reason = ",\"noPreviewReason\":\"Ứng dụng chỉ chạy trên máy của quán\",\"links\":[" + video + "]";
		// Decision 5: the sixth image reaches the rule that names why, not the request's own size limit.
		handOverWith(reason + ",\"screenshotIds\":[\"" + String.join("\",\"", uploads) + "\"]")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("TOO_MANY_SCREENSHOTS"));
		String first = uploads.get(0);
		String second = uploads.get(1);
		UUID submission = UUID.fromString(JsonPath.read(
				handOverWith(reason + ",\"screenshotIds\":[\"" + second + "\",\"" + first + "\"]")
					.andExpect(status().isAccepted())
					.andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		copyRunSucceeds(submission, GITHUB.head(GitHubStub.ORGANIZATION, this.working, "main"), List.of("src/booking.js"));
		this.mvc.perform(get("/api/v1/files/" + first).with(as(this.lan, Role.CUSTOMER))).andExpect(status().isOk());
		UUID outsider = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.mvc.perform(get("/api/v1/files/" + first).with(as(outsider, Role.CUSTOMER))).andExpect(status().isNotFound());
		preflight().andExpect(jsonPath("$.screenshots.length()").value(4));
		this.mvc.perform(get("/api/v1/handovers/" + submission).with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.preview.preview").doesNotExist())
			.andExpect(jsonPath("$.preview.recording").doesNotExist())
			.andExpect(jsonPath("$.preview.noPreviewReason").value("Ứng dụng chỉ chạy trên máy của quán"))
			.andExpect(jsonPath("$.links.length()").value(1))
			.andExpect(jsonPath("$.links[0].kind").value("VIDEO"))
			.andExpect(jsonPath("$.links[0].label").value("Quay lại thao tác đặt bàn"))
			.andExpect(jsonPath("$.links[0].url").value("https://www.loom.com/share/abc"))
			.andExpect(jsonPath("$.links[0].domain").value("www.loom.com"))
			.andExpect(jsonPath("$.screenshots[0].fileId").value(second))
			.andExpect(jsonPath("$.screenshots.length()").value(2));
		assertThat(this.previews.checked).as("no link is ever requested, the recording's no more than any")
			.doesNotContain("https://www.loom.com/share/abc", "https://docs.google.com/document/d/huong-dan");
	}

	/**
	 * Story 24.3 (D3, FR-32, AD-32): a Code Job's handover carries its preview, its images and its links side by side.
	 * The links reach the report in the Mentor's order, each with its kind, label, URL and the domain read from its
	 * text, and the preview is the only URL the handover ever checks.
	 */
	@Test
	void aHandoverCarriesItsLinksInOrderAndChecksOnlyThePreview() throws Exception {
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js",
				"export const free = true;\n", "Sửa lỗi", "hung@example.test");
		List<String> images = List.of(upload(), upload(), upload());
		String preview = "https://so-dat-ban-" + UUID.randomUUID() + ".vercel.app";
		this.previews.checked.clear();

		UUID submission = UUID.fromString(JsonPath.read(handOverWith(",\"previewUrl\":\"" + preview + "\",\"links\":["
				+ link("DOCUMENT", "https://docs.google.com/document/d/ghi-chu", "Ghi chú phát hành") + ","
				+ link("VIDEO", "https://youtu.be/dat-ban-nhanh", "Video thao tác") + ","
				+ link("DOCUMENT", "https://www.notion.so/huong-dan-thu", "Hướng dẫn thử") + "],\"screenshotIds\":[\""
				+ String.join("\",\"", images) + "\"]")
			.andExpect(status().isAccepted())
			.andReturn()
			.getResponse()
			.getContentAsString(), "$.id"));
		dispatchCopy();
		copyRunSucceeds(submission, head, List.of("src/booking.js"));

		// FR-33: the Customer, the Mentor and the active Crew each read every link.
		for (Map.Entry<UUID, Role> reader : Map.of(this.lan, Role.CUSTOMER, this.hung, Role.MENTOR, this.vy, Role.STUDENT)
			.entrySet()) {
			this.mvc.perform(get("/api/v1/handovers/" + submission).with(as(reader.getKey(), reader.getValue())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.preview.preview.url").value(preview))
				.andExpect(jsonPath("$.links[*].kind").value(Matchers.contains("DOCUMENT", "VIDEO", "DOCUMENT")))
				.andExpect(jsonPath("$.links[*].label")
					.value(Matchers.contains("Ghi chú phát hành", "Video thao tác", "Hướng dẫn thử")))
				.andExpect(jsonPath("$.links[*].url").value(Matchers.contains("https://docs.google.com/document/d/ghi-chu",
						"https://youtu.be/dat-ban-nhanh", "https://www.notion.so/huong-dan-thu")))
				.andExpect(jsonPath("$.links[*].domain")
					.value(Matchers.contains("docs.google.com", "youtu.be", "www.notion.so")))
				.andExpect(jsonPath("$.screenshots.length()").value(3));
		}
		assertThat(this.previews.checked).as("the preview is the one URL a handover ever requests").containsOnly(preview);
	}

	/** One link of "Gửi bàn giao", as the form sends it. */
	private static String link(String kind, String url, String label) {
		return "{\"kind\":\"" + kind + "\",\"url\":\"" + url + "\",\"label\":\"" + label + "\"}";
	}

	@Test
	void anUploadIsTheMentorsAloneUntilAHandoverCarriesIt() throws Exception {
		String upload = upload();
		this.mvc.perform(get("/api/v1/files/" + upload).with(as(this.hung, Role.MENTOR))).andExpect(status().isOk());
		this.mvc.perform(get("/api/v1/files/" + upload).with(as(this.lan, Role.CUSTOMER))).andExpect(status().isNotFound());
		this.mvc.perform(delete("/api/v1/boards/" + this.job + "/handovers/screenshots/" + upload).with(as(this.hung, Role.MENTOR))
			.with(csrf())).andExpect(status().isNoContent());
		this.mvc.perform(get("/api/v1/files/" + upload).with(as(this.hung, Role.MENTOR))).andExpect(status().isNotFound());
	}

	private String upload() throws Exception {
		byte[] png;
		try (var in = getClass().getResourceAsStream("/authz/bodies/upload.png")) {
			png = java.util.Objects.requireNonNull(in).readAllBytes();
		}
		String body = this.mvc.perform(multipart("/api/v1/boards/" + this.job + "/handovers/screenshots")
			.file(new MockMultipartFile("file", "dat-ban.png", "image/png", png)).with(as(this.hung, Role.MENTOR)).with(csrf()))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.fileId");
	}

	private ResultActions handOverWith(String evidence) throws Exception {
		return this.mvc.perform(post("/api/v1/boards/" + this.job + "/handovers").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"milestoneId\":\"" + this.milestone + "\",\"version\":5,\"criteria\":[{\"criterionId\":\"" + this.criterion
					+ "\",\"met\":true,\"note\":\"Đạt.\"}],\"teamCodeNoticeVersion\":\"" + TEAM_CODE_NOTICE + "\"" + evidence
					+ "}"));
	}

	/**
	 * Story 25.5 (FR-32, FR-86, AD-11, AD-47 exceptions 1 and 2): in a Self-mentored Code Job a Crew member hands over,
	 * and N-33 is their own confirmation. The Customer's return closes the handover's pull request with their reason as
	 * a code block, so nothing in it is a mention or markup on GitHub, keeps the branch, and alerts no Administrator.
	 */
	@Test
	void aMemberOfASelfMentoredJobHandsOverAndAReturnClosesThePullRequestWithItsReason() throws Exception {
		UUID admin = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương").accountId();
		this.jdbc.sql("""
				UPDATE job.job SET self_mentored = TRUE, self_mentored_notice_version = '1.0',
				    mentor_account_id = customer_account_id, selected_application_id = NULL WHERE id = :id
				""").param("id", this.job).update();
		this.mvc.perform(post("/api/v1/boards/" + this.job + "/handovers/preview-check").with(as(this.lan, Role.CUSTOMER))
			.with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"url\":\"https://so-dat-ban-gd1.vercel.app\"}"))
			.andExpect(status().isForbidden()).andExpect(jsonPath("$.reason").value("TEAM_ONLY"));
		this.maker = this.vy;
		this.makerRole = Role.STUDENT;

		UUID handover = handedOver();
		int pull = pull(handover);

		assertThat(this.jdbc.sql("SELECT mentor_account_id = :vy AND team_code_account_id = :vy FROM delivery.handover WHERE id = :id")
			.param("vy", this.vy).param("id", handover).query(Boolean.class).single())
			.as("the member handed over and confirmed N-33").isTrue();
		this.mvc.perform(get("/api/v1/handovers/" + handover).with(as(this.lan, Role.CUSTOMER))).andExpect(status().isOk())
			.andExpect(jsonPath("$.mentorName").value("Trần Thảo Vy"))
			.andExpect(jsonPath("$.byMember").value(true))
			.andExpect(jsonPath("$.code.teamCodeConfirmedAt").exists())
			.andExpect(jsonPath("$.decision.returnsLeft").value(2));
		String first = "Chưa chạy được: @octocat xem lại";
		String second = "# thiếu bước 2";
		String reason = first + '\n' + second;
		this.mvc.perform(post("/api/v1/handovers/" + handover + "/return").with(as(this.lan, Role.CUSTOMER)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"version\":" + version() + ",\"reason\":\"" + first + "\\n" + second + "\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("VOIDED"))
			.andExpect(jsonPath("$.returned.reason").value(reason));

		assertThat(milestoneState()).as("M3: back to where it was handed over from").isEqualTo("FUNDED");
		closePullRequests(handover);
		assertThat(GITHUB.closedPulls).contains(this.intermediary + "#" + pull);
		assertThat(GITHUB.pullTitles.get(this.intermediary + "#" + pull)).isEqualTo(PULL_TITLE + " (lần 1)");
		assertThat(GITHUB.pullComments.get(this.intermediary + "#" + pull)).singleElement()
			.satisfies(comment -> assertThat(comment).startsWith(HandoverPullCloses.returnComment(handover, reason))
				.contains("    " + first + '\n' + "    " + second + '\n')
				.contains("handover/" + handover)
				.contains("<!-- vibefix:handover-closed:" + handover + " -->"));
		assertThat(GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "handover/" + handover)).isNotNull();
		assertThat(notifications("job.handover_returned", this.vy)).isOne();
		assertThat(notifications("repo.acceptance_head_moved", admin)).as("a return alerts no Administrator").isZero();
		assertThat(notifications("job.handover_voided", this.lan)).isZero();
	}

	/**
	 * R72 with AD-29 and AD-5: a Self-mentored Code Job's handover whose members all left has no split party, so nothing
	 * is merged for it. "Nghiệm thu giai đoạn" is refused before the merge is requested and Auto-acceptance ends
	 * without one, because a merge is not taken back and M5 would be refused after it.
	 */
	@Test
	void aSelfMentoredHandoverWithNoMemberLeftIsNeverMerged() throws Exception {
		selfMentored();
		UUID handover = handedOver();
		fundForRelease();
		this.clock.setInstant(this.clock.instant().plus(Duration.ofMinutes(1)));
		vyLeaves();

		accept(handover, version()).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("NO_SPLIT_PARTY"));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/busy").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.busy").value(false));
		assertThat(mergeRequests(handover)).as("no acceptance and no merge operation").isZero();

		Instant due = ((Timestamp) autoAcceptance(handover).get("due_at")).toInstant();
		this.clock.setInstant(due.plus(Duration.ofMinutes(1)));
		this.poller.runDue();
		this.worker.runDue(Lane.GITHUB_SHORT);

		assertThat(autoAcceptance(handover)).containsEntry("status", "OBSOLETE");
		assertThat(mergeRequests(handover)).isZero();
		assertThat(GITHUB.mergedPulls).doesNotContain(this.intermediary + "#" + pull(handover));
		assertThat(milestoneState()).isEqualTo("SUBMITTED");
		assertThat(releases()).isZero();
	}

	/**
	 * R72: while the acceptance merges the Handover Commit, a member of a Self-mentored Job cannot leave, so the merge
	 * is followed by its release to the members the Customer accepted for.
	 */
	@Test
	void noMemberOfASelfMentoredJobLeavesWhileTheAcceptanceMerges() throws Exception {
		selfMentored();
		UUID handover = handedOver();
		fundForRelease();
		accept(handover, version()).andExpect(status().isOk()).andExpect(jsonPath("$.acceptance").value("MERGING"));

		this.mvc.perform(post("/api/v1/jobs/" + this.job + "/crew/leave").with(as(this.vy, Role.STUDENT)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(jsonPath("$.code").value("JOB_BUSY"));

		this.worker.runDue(Lane.GITHUB_SHORT);

		assertThat(acceptance(handover)).isEqualTo("DONE");
		assertThat(milestoneState()).isEqualTo("ACCEPTED");
		assertThat(releases()).isOne();
		assertThat(this.jdbc.sql("""
				SELECT p.party_account_id FROM job.milestone_split_party p JOIN job.milestone_split s ON s.id = p.split_id
				WHERE s.milestone_id = :id
				""").param("id", this.milestone).query(UUID.class).list()).containsExactly(this.vy);
	}

	/**
	 * R72: a merge that failed may have merged on GitHub all the same, and the daily read-back then accepts for the members
	 * who are there. So no member leaves before that read-back; once it shows the pull request unmerged, the acceptance
	 * took no effect and the member leaves as before.
	 */
	@Test
	void noMemberOfASelfMentoredJobLeavesUntilAFailedMergeIsReadBack() throws Exception {
		selfMentored();
		UUID handover = handedOver();
		fundForRelease();
		accept(handover, version()).andExpect(status().isOk());
		mergeFails(handover);
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/busy").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.busy").value(false));

		vyAsksToLeave().andExpect(jsonPath("$.code").value("JOB_BUSY"));

		this.acceptanceMerges.reconcile();

		assertThat(acceptance(handover)).isEqualTo("FAILED");
		assertThat(milestoneState()).isEqualTo("SUBMITTED");
		vyAsksToLeave().andExpect(status().isNoContent());
	}

	/** R72: the failed merge had merged, and the read-back pays the member who could not leave meanwhile. */
	@Test
	void aFailedMergeThatHadMergedIsPaidToTheMemberWhoCouldNotLeave() throws Exception {
		selfMentored();
		UUID handover = handedOver();
		fundForRelease();
		accept(handover, version()).andExpect(status().isOk());
		mergeFails(handover);
		GITHUB.mergedPulls.add(this.intermediary + "#" + pull(handover));

		vyAsksToLeave().andExpect(jsonPath("$.code").value("JOB_BUSY"));

		// The Intermediary's refs cannot be read: the pull request's own answer is all the read-back needs (third
		// review, finding 1), so a merge GitHub shows is never held back by a second read.
		String refs = "GET /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary + "/git/matching-refs";
		GITHUB.unavailable.add(refs);
		try {
			this.acceptanceMerges.reconcile();
		}
		finally {
			GITHUB.unavailable.remove(refs);
		}

		assertThat(acceptance(handover)).isEqualTo("DONE");
		assertThat(milestoneState()).isEqualTo("ACCEPTED");
		assertThat(releases()).isOne();
		assertThat(this.jdbc.sql("""
				SELECT p.party_account_id FROM job.milestone_split_party p JOIN job.milestone_split s ON s.id = p.split_id
				WHERE s.milestone_id = :id
				""").param("id", this.milestone).query(UUID.class).list()).containsExactly(this.vy);
		// Story 26.7 (re-review, finding 2): the merge's own call never recorded it, so the read that found it merged
		// does. Without the record the Job would read as holding no accepted code: no self-download, no download
		// reminder, and a Job with no closing choice would end at once.
		String commit = this.jdbc.sql("SELECT handover_commit FROM delivery.handover WHERE id = :id").param("id", handover)
			.query(String.class).single();
		assertThat(this.jdbc.sql("SELECT handover_sha FROM repo.handover_merge WHERE job_id = :job AND pull_number = :pull")
			.param("job", this.job).param("pull", pull(handover)).query(String.class).list()).containsExactly(commit);
		// The head after the merge is the merge commit GitHub names on the pull request, not the Handover Commit: here the
		// stub was told the pull request is merged with no merge of its own, so it names its default branch's head.
		String head = GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "main");
		assertThat(head).isNotEqualTo(commit);
		assertThat(this.jdbc.sql("SELECT head_after FROM repo.handover_merge WHERE job_id = :job AND pull_number = :pull")
			.param("job", this.job).param("pull", pull(handover)).query(String.class).single()).isEqualTo(head);
	}

	/**
	 * Story 26.7 (second review, finding 2; third review, finding 1): GitHub merged the pull request, but the read right
	 * after the merge failed, so that attempt recorded nothing. The retry finds it merged, records it from the pull
	 * request's own answer (its merge commit and GitHub's time) with no other read of GitHub, and the acceptance goes on.
	 */
	@Test
	void aMergeWhoseReadBackFailedIsRecordedByTheRetryThatFindsItMerged() throws Exception {
		UUID handover = handedOver();
		fundForRelease();
		int pull = pull(handover);
		String read = "GET /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary + "/pulls/" + pull;
		GITHUB.beforeAnswer = request -> {
			if (request.method().equals("PUT") && request.path().endsWith("/pulls/" + pull + "/merge")) {
				// GitHub merges, and stops answering reads of this pull request.
				GITHUB.unavailable.add(read);
			}
		};
		try {
			accept(handover, version()).andExpect(status().isOk());
			this.worker.runDue(Lane.GITHUB_SHORT);
		}
		finally {
			GITHUB.beforeAnswer = request -> {
			};
			GITHUB.unavailable.remove(read);
		}
		assertThat(GITHUB.mergedPulls).as("GitHub merged it").contains(this.intermediary + "#" + pull);
		assertThat(acceptance(handover)).as("the attempt could not read its merge back").isEqualTo("MERGING");
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.handover_merge WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).as("and recorded nothing").isZero();

		String refs = "GET /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary + "/git/matching-refs";
		GITHUB.unavailable.add(refs);
		try {
			this.jdbc.sql("""
					UPDATE operations.external_operation SET next_attempt_at = :now
					WHERE type = 'delivery.acceptance_merge' AND status = 'PENDING' AND payload ->> 'handoverId' = :handover
					""").param("now", Timestamp.from(this.clock.instant())).param("handover", handover.toString()).update();
			this.worker.runDue(Lane.GITHUB_SHORT);
		}
		finally {
			GITHUB.unavailable.remove(refs);
		}

		assertThat(acceptance(handover)).isEqualTo("DONE");
		assertThat(milestoneState()).isEqualTo("ACCEPTED");
		String commit = this.jdbc.sql("SELECT handover_commit FROM delivery.handover WHERE id = :id").param("id", handover)
			.query(String.class).single();
		assertThat(this.jdbc.sql("""
				SELECT handover_sha || ' ' || head_after || ' ' || to_char(merged_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"')
				FROM repo.handover_merge WHERE job_id = :job AND pull_number = :pull
				""").param("job", this.job).param("pull", pull).query(String.class).list())
			.as("the Handover Commit, the merge commit GitHub names, and GitHub's own time")
			.containsExactly(commit + " " + GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "main") + " "
					+ GitHubStub.MERGED_AT);
	}

	/**
	 * R72: the hold is the Submitted Milestone's. M7 and M8 take a Milestone out of Submitted without touching its
	 * handover, and nothing is held for it afterwards, also when the failed merge is never read back as unmerged. The
	 * state is set by SQL to test that alone: in the product M7 from Submitted ends the Job too, and the path a member
	 * can leave after is M8 with the Job going on, which this does not walk.
	 */
	@Test
	void aFailedMergeHoldsNoMemberOnceItsMilestoneIsNoLongerSubmitted() throws Exception {
		selfMentored();
		UUID handover = handedOver();
		fundForRelease();
		accept(handover, version()).andExpect(status().isOk());
		mergeFails(handover);
		GITHUB.mergedPulls.add(this.intermediary + "#" + pull(handover));
		vyAsksToLeave().andExpect(jsonPath("$.code").value("JOB_BUSY"));

		// The Milestone out of Submitted, its handover row as it was.
		this.jdbc.sql("UPDATE job.milestone SET state = 'CANCELLED' WHERE id = :id").param("id", this.milestone).update();
		this.acceptanceMerges.reconcile();

		assertThat(acceptance(handover)).as("M5 is refused for a Milestone that is not Submitted").isEqualTo("FAILED");
		vyAsksToLeave().andExpect(status().isNoContent());
	}

	/** R72: the Customer's next decision on the handover ends the hold of a failed merge. */
	@Test
	void aRevisionAfterAFailedMergeEndsTheHold() throws Exception {
		selfMentored();
		UUID handover = handedOver();
		fundForRelease();
		accept(handover, version()).andExpect(status().isOk());
		mergeFails(handover);
		vyAsksToLeave().andExpect(jsonPath("$.code").value("JOB_BUSY"));

		requestRevision(handover).andExpect(status().isOk());

		vyAsksToLeave().andExpect(status().isNoContent());
	}

	/** R72: only a member is held; anyone else gets the leave's own answer. */
	@Test
	void aFailedMergeAnswersNobodyButAMemberWithBusy() throws Exception {
		selfMentored();
		UUID handover = handedOver();
		fundForRelease();
		accept(handover, version()).andExpect(status().isOk());
		mergeFails(handover);

		this.mvc.perform(post("/api/v1/jobs/" + this.job + "/crew/leave").with(as(this.lan, Role.CUSTOMER)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isNotFound());
	}

	/** A normal Job's member leaves whatever an acceptance does: the hold is the mode's (R72). */
	@Test
	void inANormalJobAMemberLeavesAfterAFailedMerge() throws Exception {
		UUID handover = handedOver();
		fundForRelease();
		accept(handover, version()).andExpect(status().isOk());
		mergeFails(handover);

		vyAsksToLeave().andExpect(status().isNoContent());
	}

	/** GitHub refuses every attempt of the handover's acceptance merge: the acceptance ends {@code FAILED}. */
	private void mergeFails(UUID handover) {
		String prefix = "PUT /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary + "/pulls";
		GITHUB.unavailable.add(prefix);
		try {
			for (int attempt = 0; attempt < 8; attempt++) {
				this.jdbc.sql("""
						UPDATE operations.external_operation SET next_attempt_at = :now
						WHERE type = 'delivery.acceptance_merge' AND status = 'PENDING' AND payload ->> 'handoverId' = :handover
						""").param("now", Timestamp.from(this.clock.instant())).param("handover", handover.toString()).update();
				this.worker.runDue(Lane.GITHUB_SHORT);
			}
			org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).until(() -> "FAILED".equals(acceptance(handover)));
		}
		finally {
			GITHUB.unavailable.remove(prefix);
		}
	}

	private ResultActions vyAsksToLeave() throws Exception {
		return this.mvc.perform(post("/api/v1/jobs/" + this.job + "/crew/leave").with(as(this.vy, Role.STUDENT)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{}"));
	}

	/**
	 * A Dispute's settlement takes the Milestone out of Submitted and leaves its handover and its pull request as they
	 * were, and the Job may go on. Nothing is merged for that handover afterwards, by the Customer or by
	 * Auto-acceptance: a merge is not taken back, and M5 would be refused after it. The Milestone's state is set by
	 * SQL, as M8 leaves it.
	 */
	@Test
	void aHandoverWhoseMilestoneWasSettledIsNeverMerged() throws Exception {
		UUID handover = handedOver();
		fundForRelease();
		this.jdbc.sql("UPDATE job.milestone SET state = 'SETTLED', settled_at = :now WHERE id = :id")
			.param("now", Timestamp.from(this.clock.instant()))
			.param("id", this.milestone)
			.update();

		accept(handover, version()).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("HANDOVER_DECIDED"));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/busy").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.busy").value(false));
		assertThat(mergeRequests(handover)).as("no acceptance and no merge operation").isZero();

		// The Deadline ends also while the acceptance of another Milestone holds the marker: it is not armed again.
		Instant due = ((Timestamp) autoAcceptance(handover).get("due_at")).toInstant();
		this.clock.setInstant(due.plus(Duration.ofMinutes(1)));
		this.jdbc.sql("""
				UPDATE job.job SET busy_operation_key = 'test:busy', busy_purpose = 'ACCEPTANCE', busy_subject = 'test',
				    busy_since = :now WHERE id = :id
				""").param("now", Timestamp.from(this.clock.instant())).param("id", this.job).update();
		this.poller.runDue();
		this.worker.runDue(Lane.GITHUB_SHORT);

		assertThat(autoAcceptance(handover)).containsEntry("status", "OBSOLETE");
		assertThat(mergeRequests(handover)).isZero();
		assertThat(GITHUB.mergedPulls).doesNotContain(this.intermediary + "#" + pull(handover));
	}

	/**
	 * The merge operation asks again before the merge, which is not taken back. The busy marker keeps a Milestone where
	 * it is, so the state here is set by SQL: it stands for a merge that was queued before the request's own check
	 * existed.
	 */
	@Test
	void aQueuedMergeIsNotDoneOnceItsMilestoneIsNoLongerSubmitted() throws Exception {
		UUID handover = handedOver();
		fundForRelease();
		accept(handover, version()).andExpect(status().isOk()).andExpect(jsonPath("$.acceptance").value("MERGING"));
		this.jdbc.sql("UPDATE job.milestone SET state = 'SETTLED', settled_at = :now WHERE id = :id")
			.param("now", Timestamp.from(this.clock.instant()))
			.param("id", this.milestone)
			.update();

		this.worker.runDue(Lane.GITHUB_SHORT);

		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).until(() -> "FAILED".equals(acceptance(handover)));
		assertThat(GITHUB.mergedPulls).doesNotContain(this.intermediary + "#" + pull(handover));
		assertThat(mergeOperation(handover)).isEqualTo("OBSOLETE MILESTONE_MOVED_ON");
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/busy").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.busy").value(false));
		assertThat(releases()).isZero();
	}

	/** The Job becomes Self-mentored: Vy, its one member, hands over. */
	private void selfMentored() {
		this.jdbc.sql("""
				UPDATE job.job SET self_mentored = TRUE, self_mentored_notice_version = '1.0',
				    mentor_account_id = customer_account_id, selected_application_id = NULL WHERE id = :id
				""").param("id", this.job).update();
		this.maker = this.vy;
		this.makerRole = Role.STUDENT;
	}

	/** Vy's Crew row as a leave releases it. */
	private void vyLeaves() {
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				UPDATE job.crew_row SET status = 'RELEASED', released_at = :now, released_reason = 'LEFT', window_end = :now
				WHERE job_id = :job AND member_account_id = :member
				""").param("now", now).param("job", this.job).param("member", this.vy).update();
	}

	/** The acceptances recorded and the merges requested for the handover. */
	private long mergeRequests(UUID handover) {
		return this.jdbc.sql("""
				SELECT (SELECT count(*) FROM delivery.handover_acceptance WHERE handover_id = :id)
				    + (SELECT count(*) FROM operations.external_operation
				        WHERE type = 'delivery.acceptance_merge' AND payload ->> 'handoverId' = :text)
				""").param("id", handover).param("text", handover.toString()).query(Long.class).single();
	}

	@Test
	void aPushToWorkingVoidsNothingAndOnlyAMovedHandoverBranchVoidsItAtAcceptance() throws Exception {
		UUID admin = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương").accountId();
		UUID handover = handedOver();
		int pull = pull(handover);
		Instant checkBy = ((Timestamp) autoAcceptance(handover).get("due_at")).toInstant();

		GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = false;\n",
				"Sửa thêm sau khi bàn giao", "hung@example.test");
		preflight();

		// D9: the team keeps working while the Customer reviews; nothing is read or voided.
		assertThat(milestoneState()).isEqualTo("SUBMITTED");
		assertThat(handoverStatus(handover)).isEqualTo("SUBMITTED");
		assertThat(autoAcceptance(handover)).containsEntry("status", "PENDING");

		// FR-33: only the handover branch no longer at the Handover Commit makes the merge answer 409.
		voidAtAcceptance(handover);

		assertThat(GITHUB.mergedPulls).doesNotContain(this.intermediary + "#" + pull);
		assertThat(milestoneState()).as("M3: back to where it was handed over from").isEqualTo("FUNDED");
		assertThat(acceptance(handover)).isEqualTo("VOIDED");
		assertThat(releases()).isZero();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/busy").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.busy").value(false));
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).until(() -> openTodos("delivery.hand_over", this.hung) == 1);
		assertThat(openTodos("delivery.review_handover", this.lan)).isZero();
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM notification.notification WHERE type = 'job.handover_voided' AND account_id IN (:lan, :hung)
				""").param("lan", this.lan).param("hung", this.hung).query(Long.class).single()).isEqualTo(2);
		assertThat(this.jdbc.sql("""
				SELECT (params ->> 'n') || ' ' || (params ->> 'job') FROM notification.notification
				WHERE type = 'repo.acceptance_head_moved' AND account_id = :admin
				""").param("admin", admin).query(String.class).list()).containsExactly("1 Sửa lỗi đặt bàn");

		// R26: the voided handover's pull request is closed with M3's comment and its round; the branch stays.
		closePullRequests(handover);
		assertThat(GITHUB.closedPulls).contains(this.intermediary + "#" + pull);
		assertThat(GITHUB.pullTitles.get(this.intermediary + "#" + pull)).isEqualTo(PULL_TITLE + " (lần 1)");
		assertThat(GITHUB.pullComments.get(this.intermediary + "#" + pull)).singleElement()
			.satisfies(comment -> assertThat(comment).startsWith(HandoverPullCloses.voidComment(handover))
				.contains("handover/" + handover)
				.contains("<!-- vibefix:handover-closed:" + handover + " -->"));
		assertThat(GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "handover/" + handover)).isNotNull();

		// The Customer's decision on the voided handover is stale, shown inline (UX-DR26).
		this.mvc.perform(get("/api/v1/handovers/" + handover).with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.status").value("VOIDED"));
		accept(handover, version()).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("STALE"))
			.andExpect(jsonPath("$.reason").value("HANDOVER_VOIDED"));
		// Its Auto-acceptance ends at its time through the generation check.
		this.clock.setInstant(checkBy.plus(Duration.ofMinutes(1)));
		this.poller.runDue();
		assertThat(autoAcceptance(handover)).containsEntry("status", "OBSOLETE");
		assertThat(milestoneState()).isEqualTo("FUNDED");
	}

	/** Auto-acceptance merges as the Customer's acceptance would, so its 409 applies M3 the same way (FR-35). */
	@Test
	void anAutoAcceptanceWhoseHandoverBranchMovedVoidsTheHandover() throws Exception {
		UUID admin = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương").accountId();
		UUID handover = handedOver();
		moveHandoverBranch(handover);
		Instant due = ((Timestamp) autoAcceptance(handover).get("due_at")).toInstant();
		this.clock.setInstant(due.plus(Duration.ofMinutes(1)));
		this.poller.runDue();
		assertThat(autoAcceptance(handover)).containsEntry("status", "FIRED");
		assertThat(acceptance(handover)).isEqualTo("MERGING");

		this.worker.runDue(Lane.GITHUB_SHORT);

		assertThat(acceptance(handover)).isEqualTo("VOIDED");
		assertThat(milestoneState()).isEqualTo("FUNDED");
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).until(() -> "VOIDED".equals(handoverStatus(handover)));
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM notification.notification WHERE type = 'repo.acceptance_head_moved' AND account_id = :admin
				""").param("admin", admin).query(Long.class).single()).isOne();
		closePullRequests(handover);
		assertThat(GITHUB.pullTitles.get(this.intermediary + "#" + pull(handover))).endsWith(" (lần 1)");
	}

	/**
	 * A Dispute froze the Job between the merge's frozen check and M3: M3, the alert, and the void's notices all roll
	 * back, and the merge waits for the thaw without using an attempt.
	 */
	@Test
	void a409WhileTheJobFrozeIsTriedAgainAfterTheThaw() throws Exception {
		UUID admin = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương").accountId();
		UUID handover = handedOver();
		int pull = pull(handover);
		moveHandoverBranch(handover);
		accept(handover, version()).andExpect(status().isOk());
		java.util.concurrent.atomic.AtomicBoolean froze = new java.util.concurrent.atomic.AtomicBoolean();
		GITHUB.beforeAnswer = request -> {
			if ("PUT".equals(request.method()) && request.path().endsWith("/pulls/" + pull + "/merge")
					&& froze.compareAndSet(false, true)) {
				this.freezes.freeze(this.job);
			}
		};
		try {
			this.worker.runDue(Lane.GITHUB_SHORT);
		}
		finally {
			GITHUB.beforeAnswer = request -> {
			};
		}

		assertThat(froze).isTrue();
		assertThat(acceptance(handover)).as("nothing resolved").isEqualTo("MERGING");
		assertThat(milestoneState()).isEqualTo("SUBMITTED");
		assertThat(handoverStatus(handover)).isEqualTo("SUBMITTED");
		assertThat(this.jdbc.sql("SELECT busy_operation_key IS NOT NULL FROM job.job WHERE id = :id").param("id", this.job)
			.query(Boolean.class).single()).as("the marker is still the merge's").isTrue();
		awaitPublications();
		assertThat(notifications("repo.acceptance_head_moved", admin)).as("the alert rolled back").isZero();
		assertThat(notifications("job.handover_voided", this.lan) + notifications("job.handover_voided", this.hung)).isZero();
		assertThat(closeOperation(handover)).as("no M3, so nothing to close").isNull();
		// Deferred while frozen: no attempt used, the next one after the frozen wait.
		assertThat(this.jdbc.sql("""
				SELECT status || ' ' || attempt_count FROM operations.external_operation
				WHERE type = 'delivery.acceptance_merge' AND payload ->> 'handoverId' = :handover AND next_attempt_at = :due
				""").param("handover", handover.toString())
			.param("due", Timestamp.from(this.clock.instant().plus(AcceptanceMergeOperation.FROZEN_WAIT)))
			.query(String.class).list()).containsExactly("PENDING 0");

		// Still frozen at that time: it waits again.
		this.clock.advance(AcceptanceMergeOperation.FROZEN_WAIT.plusMinutes(1));
		this.worker.runDue(Lane.GITHUB_SHORT);
		assertThat(acceptance(handover)).isEqualTo("MERGING");
		assertThat(milestoneState()).isEqualTo("SUBMITTED");

		this.freezes.unfreeze(this.job);
		this.clock.advance(AcceptanceMergeOperation.FROZEN_WAIT.plusMinutes(1));
		this.worker.runDue(Lane.GITHUB_SHORT);

		assertThat(acceptance(handover)).isEqualTo("VOIDED");
		assertThat(milestoneState()).isEqualTo("FUNDED");
		assertThat(mergeOperation(handover)).isEqualTo("ABORTED HEAD_MOVED");
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).until(() -> "VOIDED".equals(handoverStatus(handover)));
		assertThat(notifications("repo.acceptance_head_moved", admin)).isOne();
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).until(() -> closeOperation(handover) != null);
		awaitPublications();
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM operations.external_operation
				WHERE type = 'delivery.handover_pull_close' AND payload ->> 'handoverId' = :handover
				""").param("handover", handover.toString()).query(Long.class).single()).isOne();
	}

	/**
	 * Only GitHub's 409 means the handover branch moved: a merge GitHub refuses as not mergeable (405) or invalid
	 * (422) is a failed merge as built, never M3.
	 */
	@Test
	void aMergeRefusedWithAnythingButA409IsNoMovedHead() throws Exception {
		UUID admin = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương").accountId();
		UUID handover = handedOver();
		accept(handover, version()).andExpect(status().isOk());
		for (int refusal : new int[] { 405, 422 }) {
			GITHUB.mergeRefusals.put(this.intermediary, refusal);
			try {
				this.clock.advance(Duration.ofHours(1));
				this.worker.runDue(Lane.GITHUB_SHORT);
			}
			finally {
				GITHUB.mergeRefusals.remove(this.intermediary);
			}
			assertThat(mergeOperation(handover)).as("HTTP %d", refusal).isEqualTo("PENDING GITHUB_UNAVAILABLE");
			assertThat(acceptance(handover)).isEqualTo("MERGING");
			assertThat(handoverStatus(handover)).isEqualTo("SUBMITTED");
			assertThat(milestoneState()).isEqualTo("SUBMITTED");
		}
		awaitPublications();
		assertThat(notifications("repo.acceptance_head_moved", admin)).isZero();
		assertThat(notifications("job.handover_voided", this.lan)).isZero();
		assertThat(closeOperation(handover)).isNull();
	}

	/** Each round's pull request gets its own round: the second revision adds "(lần 2)", the first keeps "(lần 1)". */
	@Test
	void eachClosedPullRequestCarriesItsOwnRound() throws Exception {
		UUID first = handedOver();
		requestRevision(first).andExpect(status().isOk());
		closePullRequests(first);
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js",
				"export const free = 'again';\n", "Sửa theo yêu cầu", "hung@example.test");
		preflight();
		UUID second = copied(version(), head, List.of("src/booking.js"));
		requestRevision(second).andExpect(status().isOk());
		closePullRequests(second);

		assertThat(pull(second)).isNotEqualTo(pull(first));
		assertThat(GITHUB.pullTitles.get(this.intermediary + "#" + pull(second))).isEqualTo(PULL_TITLE + " (lần 2)");
		assertThat(GITHUB.pullTitles.get(this.intermediary + "#" + pull(first))).isEqualTo(PULL_TITLE + " (lần 1)");
		assertThat(GITHUB.closedPulls).contains(this.intermediary + "#" + pull(first), this.intermediary + "#" + pull(second));
	}

	/** A default branch GitHub does not show is unreadable, never the commit Setup copied. */
	@Test
	void aMissingDefaultBranchMakesTheRepositoryUnreadable() throws Exception {
		this.jdbc.sql("UPDATE repo.job_setup SET default_branch = 'khong-co' WHERE job_id = :job").param("job", this.job)
			.update();

		preflight().andExpect(jsonPath("$.problems").value(Matchers.contains("REPOSITORY_UNREADABLE")));
	}

	/**
	 * FR-87, AD-48 (Story 25.1): a revision requested two days after the due date gives the Milestone a rework due
	 * date five days on; the three sides are told, the move is audited with its cause, a new pair of Deadlines waits for
	 * the new date, and the progress page shows the date in force beside the agreed one.
	 */
	@Test
	void aRevisionAfterTheDueDateGivesTheMilestoneAReworkDueDate() throws Exception {
		due(LocalDate.parse("2026-11-20"));
		UUID handover = handedOver();
		// 01:30 on 22/11 in Vietnam, and still 21/11 in UTC: the rework days count from the Vietnam day.
		this.clock.setInstant(Instant.parse("2026-11-21T18:30:00Z"));
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/progress").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].dueOn").value("2026-11-20"))
			.andExpect(jsonPath("$.milestones[0].agreedDueOn").doesNotExist());
		this.mvc.perform(get("/api/v1/handovers/" + handover).with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.decision.reworkDueOn").value("2026-11-27"));

		requestRevision(handover).andExpect(status().isOk());

		assertThat(dueOn()).isEqualTo(LocalDate.parse("2026-11-27"));
		assertThat(pendingDueDeadlines("2026-11-27")).isEqualTo(2);
		assertThat(dueMoves("job.milestone_due_moved.revision")).isOne();
		awaitPublications();
		assertThat(notifications("job.milestone_rework_due", this.lan)).isOne();
		assertThat(notifications("job.milestone_rework_due", this.hung)).isOne();
		assertThat(notifications("job.milestone_rework_due", this.vy)).isOne();
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/progress").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].state").value("REVISION_REQUESTED"))
			.andExpect(jsonPath("$.milestones[0].dueOn").value("2026-11-27"))
			.andExpect(jsonPath("$.milestones[0].agreedDueOn").value("2026-11-20"));
		// The Mentor's hand-over to-do, reopened by the same request, is due by the date in force, not the agreed one.
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).until(() -> openTodos("delivery.hand_over", this.hung) == 1);
		assertThat(this.jdbc.sql("""
				SELECT deadline_at FROM notification.todo
				WHERE todo_key = 'delivery.hand_over' AND account_id = :id AND closed_at IS NULL
				""").param("id", this.hung).query((rs, n) -> rs.getTimestamp("deadline_at").toInstant()).single())
			.isEqualTo(Instant.parse("2026-11-27T17:00:00Z"));

		// The rework due date passes with no new handover: flagged again, as for the original date (FR-68), and not
		// one second before the end of that day in Vietnam.
		this.clock.setInstant(Instant.parse("2026-11-27T16:59:59Z"));
		this.poller.runDue();
		assertThat(this.jdbc.sql("SELECT overdue_since IS NULL FROM job.milestone WHERE id = :id")
			.param("id", this.milestone)
			.query(Boolean.class)
			.single()).isTrue();
		this.clock.setInstant(Instant.parse("2026-11-27T17:00:01Z"));
		this.poller.runDue();
		assertThat(this.jdbc.sql("SELECT overdue_since IS NOT NULL FROM job.milestone WHERE id = :id")
			.param("id", this.milestone)
			.query(Boolean.class)
			.single()).isTrue();
	}

	/**
	 * FR-87: a revision requested when the rework days end on the due date itself moves nothing (15/11 plus 5 days is
	 * 20/11, which is not later), and the dialog is offered no "new" date.
	 */
	@Test
	void aRevisionWhoseReworkDaysEndOnTheDueDateMovesNothing() throws Exception {
		due(LocalDate.parse("2026-11-20"));
		UUID handover = handedOver();
		this.clock.setInstant(Instant.parse("2026-11-15T03:00:00Z"));
		this.mvc.perform(get("/api/v1/handovers/" + handover).with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.decision.revisionAllowed").value(true))
			.andExpect(jsonPath("$.decision.reworkDueOn").doesNotExist());

		requestRevision(handover).andExpect(status().isOk());

		assertThat(dueOn()).isEqualTo(LocalDate.parse("2026-11-20"));
		assertThat(dueMoves("job.milestone_due_moved.%")).isZero();
		awaitPublications();
		assertThat(notifications("job.milestone_rework_due", this.hung)).isZero();
	}

	/**
	 * FR-87, FR-62, AD-48: the first handover decides "on time". It came 34 hours after the due date ended, so it is 2
	 * days late; the rework that follows moves the due date and the second handover meets it, and the Milestone is
	 * still late.
	 */
	@Test
	void aLateFirstHandoverStaysLateAfterAReworkAndASecondHandover() throws Exception {
		due(LocalDate.parse("2026-01-03"));
		UUID first = handedOver();
		assertThat(firstDaysLate()).isEqualTo(2);
		// FR-87 (Story 25.1 part 3): the handover keeps its own days late, and every reader of the report sees them.
		assertThat(daysLate(first)).isEqualTo(2);
		for (Map.Entry<UUID, Role> reader : Map.of(this.lan, Role.CUSTOMER, this.hung, Role.MENTOR, this.vy, Role.STUDENT)
			.entrySet()) {
			this.mvc.perform(get("/api/v1/handovers/" + first).with(as(reader.getKey(), reader.getValue())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.daysLate").value(2));
		}
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/progress").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].state").value("SUBMITTED"))
			.andExpect(jsonPath("$.milestones[0].daysLate").value(2));

		requestRevision(first).andExpect(status().isOk());
		assertThat(dueOn()).isEqualTo(LocalDate.parse("2026-01-10"));
		// Sent back, the Milestone has no current handover to be late.
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/progress").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].daysLate").doesNotExist());
		closePullRequests(first);
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js",
				"export const free = 'again';\n", "Sửa theo yêu cầu", "hung@example.test");
		preflight();
		UUID second = copied(version(), head, List.of("src/booking.js"));

		assertThat(milestoneState()).isEqualTo("SUBMITTED");
		assertThat(firstDaysLate()).as("the second handover meets 10/01, and the Milestone is still late").isEqualTo(2);
		assertThat(daysLate(second)).as("the second handover is on time on its own row").isZero();
		assertThat(daysLate(first)).as("the first handover's figure never changes").isEqualTo(2);
		this.mvc.perform(get("/api/v1/handovers/" + second).with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.daysLate").value(0));
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/progress").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].daysLate").value(0));
	}

	/**
	 * FR-87 (Story 25.1 part 3): "Gửi bàn giao" at 23:58 on the due date, and the runner finishes the copy at 00:01.
	 * The overdue check ran in between and flagged the Milestone, but the handover counts from when it was sent: it
	 * is on time, on its own row and in the Milestone's on-time record.
	 */
	@Test
	void aHandoverSentBeforeTheDueDateEndedIsOnTimeHoweverLongItsCopyTakes() throws Exception {
		due(LocalDate.parse("2026-01-05"));
		this.clock.setInstant(Instant.parse("2026-01-05T16:58:00Z"));
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js",
				"export const free = true;\n", "Sửa lỗi", "hung@example.test");
		preflight();
		UUID submission = UUID.fromString(JsonPath.read(handOver(version())
			.andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		this.clock.setInstant(Instant.parse("2026-01-05T17:01:00Z"));

		copyRunSucceeds(submission, head, List.of("src/booking.js"));

		assertThat(milestoneState()).isEqualTo("SUBMITTED");
		assertThat(daysLate(submission)).isZero();
		assertThat(firstDaysLate()).isZero();
		// AD-29, the money check's M-09: the Milestone keeps the send, which a Self-mentored Job reads as the latest time
		// a member may have joined to be a split party, apart from the time M2 applied.
		assertThat(milestoneTime("handover_sent_at")).isEqualTo(Instant.parse("2026-01-05T16:58:00Z"));
		assertThat(milestoneTime("submitted_at")).as("M2 applied after the copy").isAfter(Instant.parse("2026-01-05T17:00:00Z"));
	}

	private Instant milestoneTime(String column) {
		return this.jdbc.sql("SELECT " + column + " FROM job.milestone WHERE id = :id").param("id", this.milestone)
			.query((rs, n) -> rs.getTimestamp(1).toInstant()).single();
	}

	/** FR-87: the Job's own copy of {@code REWORK_DAYS} decides, never today's setting (AD-7). */
	@Test
	void theReworkDueDateRunsByTheJobsCopiedRule() throws Exception {
		due(LocalDate.parse("2026-11-20"));
		this.jdbc.sql("UPDATE job.job SET rules = rules || '{\"REWORK_DAYS\": 3}'::jsonb WHERE id = :id")
			.param("id", this.job)
			.update();
		this.jdbc.sql("UPDATE settings.rule_value SET value = 30 WHERE rule_key = 'REWORK_DAYS'").update();
		UUID handover = handedOver();
		this.clock.setInstant(Instant.parse("2026-11-19T03:00:00Z"));

		requestRevision(handover).andExpect(status().isOk());

		assertThat(dueOn()).isEqualTo(LocalDate.parse("2026-11-22"));
	}

	/** FR-87: a voided handover (M3) sets the rework due date the same way, with its own cause. */
	@Test
	void aVoidedHandoverGivesTheMilestoneAReworkDueDate() throws Exception {
		due(LocalDate.parse("2026-11-20"));
		UUID handover = handedOver();
		this.clock.setInstant(Instant.parse("2026-11-22T03:00:00Z"));

		voidAtAcceptance(handover);

		assertThat(milestoneState()).isEqualTo("FUNDED");
		assertThat(dueOn()).isEqualTo(LocalDate.parse("2026-11-27"));
		assertThat(pendingDueDeadlines("2026-11-27")).isEqualTo(2);
		assertThat(dueMoves("job.milestone_due_moved.void")).isOne();
		awaitPublications();
		assertThat(notifications("job.milestone_rework_due", this.lan)).isOne();
		assertThat(notifications("job.milestone_rework_due", this.vy)).isOne();
	}

	@Test
	void aRevisionClosesTheOlderPullRequestWithItsCommentAndRoundAndKeepsItsBranch() throws Exception {
		UUID handover = handedOver();
		int pull = pull(handover);

		requestRevision(handover).andExpect(status().isOk());
		closePullRequests(handover);

		assertThat(milestoneState()).isEqualTo("REVISION_REQUESTED");
		assertThat(GITHUB.closedPulls).contains(this.intermediary + "#" + pull);
		assertThat(GITHUB.pullTitles.get(this.intermediary + "#" + pull)).isEqualTo(PULL_TITLE + " (lần 1)");
		assertThat(GITHUB.pullComments.get(this.intermediary + "#" + pull)).singleElement()
			.satisfies(comment -> assertThat(comment).startsWith(HandoverPullCloses.revisionComment(handover))
				.contains("<!-- vibefix:handover-closed:" + handover + " -->"));
		assertThat(GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "handover/" + handover)).as("kept as evidence")
			.isEqualTo(handoverCommit(handover));
		assertThat(closeOperation(handover)).isEqualTo("SUCCEEDED");
	}

	@Test
	void aRetriedCloseCommentsOnceAndAddsTheRoundOnce() throws Exception {
		UUID handover = handedOver();
		int pull = pull(handover);
		requestRevision(handover).andExpect(status().isOk());
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).until(() -> closeOperation(handover) != null);
		String patch = "PATCH /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary + "/pulls/";
		GITHUB.unavailable.add(patch);
		try {
			this.worker.runDue(Lane.GITHUB_SHORT);
		}
		finally {
			GITHUB.unavailable.remove(patch);
		}
		assertThat(GITHUB.pullComments.get(this.intermediary + "#" + pull)).hasSize(1);
		assertThat(GITHUB.closedPulls).doesNotContain(this.intermediary + "#" + pull);
		assertThat(closeOperation(handover)).isEqualTo("PENDING");

		this.clock.advance(Duration.ofMinutes(1));
		this.worker.runDue(Lane.GITHUB_SHORT);

		assertThat(GITHUB.pullComments.get(this.intermediary + "#" + pull)).as("the marker found the first comment").hasSize(1);
		assertThat(GITHUB.closedPulls).contains(this.intermediary + "#" + pull);
		assertThat(GITHUB.pullTitles.get(this.intermediary + "#" + pull)).isEqualTo(PULL_TITLE + " (lần 1)");
		assertThat(closeOperation(handover)).isEqualTo("SUCCEEDED");
	}

	@Test
	void aPullRequestGitHubShowsMergedIsLeftAsItIs() throws Exception {
		UUID handover = handedOver();
		int pull = pull(handover);
		GITHUB.mergedPulls.add(this.intermediary + "#" + pull);

		requestRevision(handover).andExpect(status().isOk());
		closePullRequests(handover);

		assertThat(closeOperation(handover)).isEqualTo("SUCCEEDED");
		assertThat(GITHUB.pullComments.getOrDefault(this.intermediary + "#" + pull, List.of())).isEmpty();
		assertThat(GITHUB.closedPulls).doesNotContain(this.intermediary + "#" + pull);
		assertThat(GITHUB.pullTitles.get(this.intermediary + "#" + pull)).isEqualTo(PULL_TITLE);
	}

	@Test
	void acceptingMergesExactlyTheHandoverCommitAndOnlyThenReleasesTheMilestone() throws Exception {
		UUID handover = handedOver();
		fundForRelease();
		String commit = this.jdbc.sql("SELECT handover_commit FROM delivery.handover WHERE id = :id").param("id", handover)
			.query(String.class).single();
		long version = version();

		accept(handover, version).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("SUBMITTED"))
			.andExpect(jsonPath("$.acceptance").value("MERGING"))
			.andExpect(jsonPath("$.decision").doesNotExist());
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/busy").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.busy").value(true))
			.andExpect(jsonPath("$.purpose").value("ACCEPTANCE"))
			.andExpect(jsonPath("$.milestone").value(1));
		accept(handover, version).andExpect(jsonPath("$.code").value("JOB_BUSY"));
		assertThat(milestoneState()).as("nothing is accepted before the merge").isEqualTo("SUBMITTED");
		assertThat(releases()).isZero();

		this.worker.runDue(Lane.GITHUB_SHORT);

		int pull = this.jdbc.sql("SELECT pull_number FROM delivery.handover WHERE id = :id").param("id", handover)
			.query(Integer.class).single();
		assertThat(GITHUB.mergedPulls).contains(this.intermediary + "#" + pull);
		assertThat(GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "main")).isEqualTo(commit);
		assertThat(milestoneState()).isEqualTo("ACCEPTED");
		assertThat(releases()).isOne();
		this.mvc.perform(get("/api/v1/handovers/" + handover).with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.status").value("ACCEPTED"))
			.andExpect(jsonPath("$.checks[0].met").value(true))
			.andExpect(jsonPath("$.acceptance").doesNotExist());
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/busy").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.busy").value(false));
		assertThat(acceptance(handover)).isEqualTo("DONE");
		assertThat(this.jdbc.sql("SELECT decided_by FROM delivery.handover WHERE id = :id").param("id", handover)
			.query(UUID.class).single()).isEqualTo(this.lan);
	}

	/** D9: the merge names the Handover Commit and never reads the Working head, so the team's push is no 409. */
	@Test
	void aPushToWorkingDuringTheAcceptanceMergesTheHandoverAsHandedOver() throws Exception {
		UUID handover = handedOver();
		fundForRelease();
		String commit = handoverCommit(handover);
		accept(handover, version()).andExpect(status().isOk());
		GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js", "export const free = false;\n",
				"Sửa thêm trong lúc nghiệm thu", "hung@example.test");
		GITHUB.seen.clear();

		this.worker.runDue(Lane.GITHUB_SHORT);

		assertThat(GITHUB.mergedPulls).contains(this.intermediary + "#" + pull(handover));
		assertThat(GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "main")).isEqualTo(commit);
		assertThat(milestoneState()).isEqualTo("ACCEPTED");
		assertThat(releases()).isOne();
		assertThat(acceptance(handover)).isEqualTo("DONE");
		assertThat(List.copyOf(GITHUB.seen)).as("the Working Repository is not read at acceptance")
			.noneMatch(request -> request.path().contains("/" + this.working + "/"));
		assertThat(List.copyOf(GITHUB.seen)).filteredOn(request -> "PUT".equals(request.method()))
			.singleElement()
			.satisfies(merge -> {
				assertThat(merge.body().path("sha").asString()).isEqualTo(commit);
				assertThat(merge.body().path("merge_method").asString()).isEqualTo("merge");
			});
	}

	@Test
	void whenGitHubCannotMergeTheAcceptanceFailsAndTheMilestoneWaitsForTheCustomer() throws Exception {
		UUID handover = handedOver();
		fundForRelease();
		long version = version();
		accept(handover, version).andExpect(status().isOk());
		String prefix = "PUT /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary + "/pulls";
		GITHUB.unavailable.add(prefix);
		try {
			for (int attempt = 0; attempt < 8; attempt++) {
				this.jdbc.sql("""
						UPDATE operations.external_operation SET next_attempt_at = :now
						WHERE type = 'delivery.acceptance_merge' AND status = 'PENDING' AND payload ->> 'handoverId' = :handover
						""").param("now", Timestamp.from(this.clock.instant())).param("handover", handover.toString()).update();
				this.worker.runDue(Lane.GITHUB_SHORT);
			}
			assertThat(this.jdbc.sql("""
					SELECT status FROM operations.external_operation
					WHERE type = 'delivery.acceptance_merge' AND payload ->> 'handoverId' = :handover
					""").param("handover", handover.toString()).query(String.class).single()).isEqualTo("FAILED");
			org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).until(() -> "FAILED".equals(acceptance(handover)));
		}
		finally {
			GITHUB.unavailable.remove(prefix);
		}
		assertThat(milestoneState()).isEqualTo("SUBMITTED");
		assertThat(releases()).isZero();
		this.mvc.perform(get("/api/v1/handovers/" + handover).with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.status").value("SUBMITTED"))
			.andExpect(jsonPath("$.acceptance").value("FAILED"))
			.andExpect(jsonPath("$.decision").exists());
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/busy").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.busy").value(false));

		// The Customer tries again once GitHub answers.
		accept(handover, version).andExpect(status().isOk()).andExpect(jsonPath("$.acceptance").value("MERGING"));
		this.worker.runDue(Lane.GITHUB_SHORT);
		assertThat(milestoneState()).isEqualTo("ACCEPTED");
		assertThat(releases()).isOne();
	}

	/** A-02: no refusal from the busy marker, no rollback and no pushed due time; the merge waits for the thaw. */
	@Test
	void anAutoAcceptanceRacingADisputePausesWithItsTrueRemainingTimeAndMergesAfterTheThaw() throws Exception {
		UUID handover = handedOver();
		fundForRelease();
		Map<String, Object> deadline = autoAcceptance(handover);
		Instant due = ((Timestamp) deadline.get("due_at")).toInstant();
		this.clock.setInstant(due.minus(Duration.ofHours(12)));
		this.poller.runDue();

		this.clock.setInstant(due);
		DisputeTestSupport.openRacingThePoller(this.context, this.job, this.lan, (UUID) deadline.get("id"),
				due.minus(Duration.ofHours(1)));
		this.clock.setInstant(due.plus(Duration.ofMinutes(1)));
		this.poller.runDue();

		assertThat(autoAcceptance(handover)).as("no rollback loop").containsEntry("status", "PAUSED")
			.containsEntry("remaining_ms", Duration.ofHours(1).toMillis());
		assertThat(this.jdbc.sql("SELECT busy_operation_key IS NULL FROM job.job WHERE id = :id").param("id", this.job)
			.query(Boolean.class).single()).as("nothing reserved").isTrue();
		assertThat(this.jdbc.sql("SELECT count(*) FROM delivery.handover_acceptance WHERE handover_id = :id")
			.param("id", handover).query(Long.class).single()).isZero();
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM operations.external_operation WHERE type = 'delivery.acceptance_merge'
				    AND payload ->> 'handoverId' = :handover
				""").param("handover", handover.toString()).query(Long.class).single()).isZero();

		this.clock.advance(Duration.ofDays(1));
		this.transactions.executeWithoutResult(status -> {
			this.freezes.unfreeze(this.job);
			this.deadlines.unfreeze(this.job);
		});
		assertThat(autoAcceptance(handover)).containsEntry("status", "PENDING")
			.containsEntry("due_at", Timestamp.from(this.clock.instant().plus(Duration.ofHours(1))));
		this.clock.advance(Duration.ofHours(1));
		this.poller.runDue();

		assertThat(autoAcceptance(handover)).containsEntry("status", "FIRED");
		assertThat(acceptance(handover)).isEqualTo("MERGING");
		assertThat(milestoneState()).as("nothing is accepted before the merge").isEqualTo("SUBMITTED");
		this.worker.runDue(Lane.GITHUB_SHORT);
		assertThat(milestoneState()).isEqualTo("ACCEPTED");
		assertThat(releases()).isOne();
	}

	private Map<String, Object> autoAcceptance(UUID handover) {
		return this.jdbc.sql("SELECT * FROM timers.deadline WHERE subject_id = :id AND kind = 'delivery.auto_acceptance'")
			.param("id", handover).query().singleRow();
	}

	/** The handover of one commit, copied on the runner and recorded. */
	private UUID handedOver() throws Exception {
		String head = GITHUB.push(GitHubStub.ORGANIZATION, this.working, "main", "src/booking.js",
				"export const free = true;\n", "Sửa lỗi", "hung@example.test");
		preflight();
		return copied(version(), head, List.of("src/booking.js"));
	}

	/** "Gửi bàn giao" and the whole copy on the runner: the handover's ID, which is its submission's. */
	private UUID copied(long version, String head, List<String> paths) throws Exception {
		UUID submission = UUID.fromString(JsonPath.read(handOver(version)
			.andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString(), "$.id"));
		dispatchCopy();
		copyRunSucceeds(submission, head, paths);
		return submission;
	}

	/** The copy operation's first attempt: it dispatches the run on the runner. */
	private void dispatchCopy() {
		this.worker.runDue(Lane.GITHUB_LONG);
	}

	/**
	 * Story 24.5a: the Platform App delivers the run's {@code workflow_run} as the stub shows it now, signed with its
	 * secret, for its installation; the copy it wakes then runs its next attempt.
	 */
	private void runCompleted(UUID correlation) throws Exception {
		this.mvc.perform(ActionsExchangeSupport.workflowRun(GITHUB, runId(correlation), 123456, GitHubStub.INSTALLATION,
				PLATFORM_SECRET)).andExpect(status().isAccepted());
		woken();
	}

	/** The copy's next attempt, once what woke it (a report, a refusal, the run's completion) reached it. */
	private void woken() {
		awaitPublications();
		this.worker.runDue(Lane.GITHUB_LONG);
		awaitPublications();
	}

	/** When the submission's copy runs next. */
	private java.time.Instant nextAttempt(UUID submission) {
		return this.jdbc.sql("""
				SELECT next_attempt_at FROM operations.external_operation
				WHERE operation_key = (SELECT operation_key FROM repo.handover_copy WHERE submission_id = :id)
				""").param("id", submission).query(Timestamp.class).single().toInstant();
	}

	private java.time.Instant dispatchedAt(UUID submission) {
		return this.jdbc.sql("SELECT dispatched_at FROM repo.handover_copy WHERE submission_id = :id")
			.param("id", submission).query(Timestamp.class).single().toInstant();
	}

	/**
	 * The {@code repo.actions_run_timeout} Deadlines of the correlation (Story 24.5a), each as its status, Job,
	 * generation, whether it is pausable, and its due time while pending.
	 */
	private List<String> timeouts(UUID correlation) {
		return this.jdbc.sql("""
				SELECT status, job_id, generation, pausable, due_at FROM timers.deadline
				WHERE kind = 'repo.actions_run_timeout' AND subject_id = :correlation ORDER BY created_at
				""")
			.param("correlation", correlation)
			.query((rs, n) -> rs.getString("status") + " " + rs.getObject("job_id") + " " + rs.getString("generation") + " "
					+ rs.getBoolean("pausable") + " "
					+ (rs.getTimestamp("due_at") == null ? "-" : rs.getTimestamp("due_at").toInstant()))
			.list();
	}

	/**
	 * What the copy run on the runner does, and the stub does not: its ID token exchanged, its path report posted,
	 * the Handover Commit pushed to {@code handover/{id}}, and the run concluded. Then the operation reads it, opens
	 * the pull request, and {@code delivery} records the handover.
	 */
	private void copyRunSucceeds(UUID submission, String head, List<String> paths) throws Exception {
		copyRunReports(submission, false, paths);
		GITHUB.copyCommit(GitHubStub.ORGANIZATION, this.working, head, this.intermediary, "handover/" + submission);
		GITHUB.completeRun(runId(correlation(submission)), "success");
		runCompleted(correlation(submission));
		awaitSubmission(submission);
	}

	/** The run exchanges its ID token and posts its path report. */
	private void copyRunReports(UUID submission, boolean workflowsChanged, List<String> paths) throws Exception {
		UUID correlation = correlation(submission);
		exchangeIdToken(correlation);
		report(correlation, workflowsChanged, paths).andExpect(status().isNoContent());
	}

	private void exchangeIdToken(UUID correlation) throws Exception {
		this.mvc
			.perform(ActionsExchangeSupport.exchange(
					ActionsExchangeSupport.idToken(GITHUB, this.clock.instant(), runId(correlation), RUNNER_ID), correlation,
					address()))
			.andExpect(status().isOk());
	}

	private ResultActions report(UUID correlation, boolean workflowsChanged, List<String> paths) throws Exception {
		return this.mvc.perform(ActionsExchangeSupport.report(
				ActionsExchangeSupport.idToken(GITHUB, this.clock.instant(), runId(correlation), RUNNER_ID), correlation,
				workflowsChanged, paths, address()));
	}

	/**
	 * AD-34: the exchange's abuse limits count per client address and per minute, in memory for the whole test
	 * JVM, while every test starts at the same instant. Each call comes from an address of its own, and the minute
	 * moves on, so one test's runs never use up another's budget.
	 */
	private String address() {
		this.clock.advance(Duration.ofSeconds(61));
		return "198.51.100." + (ADDRESSES.incrementAndGet() % 250 + 1);
	}

	/** The exchange correlation of the run dispatched last for the submission. */
	private UUID correlation(UUID submission) {
		return this.jdbc.sql("SELECT correlation_id FROM repo.handover_copy WHERE submission_id = :id")
			.param("id", submission)
			.query(UUID.class)
			.single();
	}

	private long runId(UUID correlation) {
		Long id = this.runs.correlation(correlation).orElseThrow().runId();
		assertThat(id).as("the run was found").isNotNull();
		return id;
	}

	/** The submission's state, with its reason when it was refused. */
	private String submissionState(UUID submission) {
		return this.jdbc.sql("""
				SELECT status || coalesce(':' || reason, '') FROM delivery.handover_submission WHERE id = :id
				""").param("id", submission).query(String.class).single();
	}

	private void awaitSubmission(UUID submission) {
		org.awaitility.Awaitility.await()
			.atMost(Duration.ofSeconds(15))
			.until(() -> !"PENDING".equals(submissionState(submission)));
	}

	private void awaitHandover(UUID submission) {
		org.awaitility.Awaitility.await()
			.atMost(Duration.ofSeconds(15))
			.until(() -> this.jdbc.sql("SELECT count(*) FROM delivery.handover WHERE id = :id").param("id", submission)
				.query(Long.class).single() == 1);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> inputs(Map<String, Object> run) {
		return (Map<String, Object>) run.get("inputs");
	}

	/** Someone writes to {@code handover/{id}} in the Intermediary, so it no longer holds the Handover Commit. */
	private void moveHandoverBranch(UUID handover) throws Exception {
		GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "handover/" + handover, "src/booking.js",
				"export const free = 'moved';\n", "Đổi nhánh bàn giao", "operator@example.test");
	}

	/** The handover branch moved, then the Customer accepts: the merge answers 409 and M3 voids the handover. */
	private void voidAtAcceptance(UUID handover) throws Exception {
		moveHandoverBranch(handover);
		accept(handover, version()).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_SHORT);
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).until(() -> "VOIDED".equals(handoverStatus(handover)));
	}

	/** Gives the world's Milestone a due date in force, as M1 would have from the Agreement. */
	private void due(LocalDate dueOn) {
		this.jdbc.sql("UPDATE job.milestone SET due_on = :due WHERE id = :id").param("due", dueOn).param("id", this.milestone)
			.update();
	}

	private LocalDate dueOn() {
		return this.jdbc.sql("SELECT due_on FROM job.milestone WHERE id = :id")
			.param("id", this.milestone)
			.query(LocalDate.class)
			.single();
	}

	/** How many days late the Milestone's first handover was, as M2 recorded it once (FR-87). */
	private int firstDaysLate() {
		return this.jdbc.sql("SELECT first_days_late FROM job.milestone WHERE id = :id")
			.param("id", this.milestone)
			.query(Integer.class)
			.single();
	}

	/** The days late {@code delivery} stored with the handover (FR-87). */
	private int daysLate(UUID handover) {
		return this.jdbc.sql("SELECT days_late FROM delivery.handover WHERE id = :id")
			.param("id", handover)
			.query(Integer.class)
			.single();
	}

	/** The due-soon and overdue Deadlines waiting for the Milestone's due date {@code generation}. */
	private long pendingDueDeadlines(String generation) {
		return this.jdbc.sql("""
				SELECT count(*) FROM timers.deadline WHERE subject_id = :id AND generation = :generation AND status = 'PENDING'
				  AND kind IN ('job.milestone_due_soon', 'job.milestone_overdue')
				""").param("id", this.milestone).param("generation", generation).query(Long.class).single();
	}

	/** The Audit Log's entries for a due-date move of the world's Job (FR-63). */
	private long dueMoves(String action) {
		return this.jdbc.sql("SELECT count(*) FROM audit.audit_entry WHERE job_id = :job AND action LIKE :action")
			.param("job", this.job)
			.param("action", action)
			.query(Long.class)
			.single();
	}

	/** Waits for the close that M3 or M4 requested, then runs it. */
	private void closePullRequests(UUID handover) {
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).until(() -> closeOperation(handover) != null);
		this.worker.runDue(Lane.GITHUB_SHORT);
	}

	private ResultActions requestRevision(UUID handover) throws Exception {
		return this.mvc.perform(post("/api/v1/handovers/" + handover + "/revision").with(as(this.lan, Role.CUSTOMER)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"version\":" + version() + ",\"checks\":[{\"criterionId\":\"" + this.criterion
					+ "\",\"met\":false,\"comment\":\"Vẫn đặt trùng khi hai người bấm cùng lúc.\"}]}"));
	}

	/** The close operation's status, or {@code null} before it is requested. */
	private String closeOperation(UUID handover) {
		return this.jdbc.sql("""
				SELECT status FROM operations.external_operation
				WHERE type = 'delivery.handover_pull_close' AND payload ->> 'handoverId' = :handover
				""").param("handover", handover.toString()).query(String.class).optional().orElse(null);
	}

	/** Waits until every listener of the events published so far has run. */
	private void awaitPublications() {
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15))
			.until(() -> this.jdbc.sql("SELECT count(*) FROM platform.event_publication WHERE completion_date IS NULL")
				.query(Long.class)
				.single() == 0);
	}

	private long notifications(String type, UUID account) {
		return this.jdbc.sql("SELECT count(*) FROM notification.notification WHERE type = :type AND account_id = :account")
			.param("type", type).param("account", account).query(Long.class).single();
	}

	/**
	 * The {@code github.runner_run_failed} alerts one Administrator got (R30, AD-46), each as its Milestone, its
	 * reason, and whether it names the run's own page on GitHub.
	 */
	private List<String> runnerAlerts(UUID admin) {
		return this.jdbc.sql("""
				SELECT (params ->> 'n') || ' ' || (params ->> 'reason') || ' ' || (params ->> 'run' LIKE 'http%')
				FROM notification.notification WHERE type = 'github.runner_run_failed' AND account_id = :admin
				""").param("admin", admin).query(String.class).list();
	}

	/** The acceptance merge's status and its last error code. */
	private String mergeOperation(UUID handover) {
		return this.jdbc.sql("""
				SELECT status || ' ' || coalesce(error_code, '-') FROM operations.external_operation
				WHERE type = 'delivery.acceptance_merge' AND payload ->> 'handoverId' = :handover
				""").param("handover", handover.toString()).query(String.class).single();
	}

	private int pull(UUID handover) {
		return this.jdbc.sql("SELECT pull_number FROM delivery.handover WHERE id = :id").param("id", handover)
			.query(Integer.class).single();
	}

	/** The Handover Commit the submission carries, before any handover row exists. */
	private String handoverCommitOf(UUID submission) {
		return this.jdbc.sql("SELECT handover_commit FROM delivery.handover_submission WHERE id = :id")
			.param("id", submission)
			.query(String.class)
			.single();
	}

	/** What the copy last read of its run. */
	private String runConclusion(UUID submission) {
		return this.jdbc.sql("SELECT run_conclusion FROM repo.handover_copy WHERE submission_id = :id")
			.param("id", submission)
			.query(String.class)
			.single();
	}

	private String handoverCommit(UUID handover) {
		return this.jdbc.sql("SELECT handover_commit FROM delivery.handover WHERE id = :id").param("id", handover)
			.query(String.class).single();
	}

	private String handoverStatus(UUID handover) {
		return this.jdbc.sql("SELECT status FROM delivery.handover WHERE id = :id").param("id", handover).query(String.class)
			.single();
	}

	/** The Milestone's funding in the ledger. */
	private void fundForRelease() {
		UUID product = this.jdbc.sql("SELECT product_id FROM job.job WHERE id = :id").param("id", this.job).query(UUID.class)
			.single();
		this.jdbc.sql("""
				INSERT INTO payment.ledger_account (milestone_id, job_id, product_id, created_at) VALUES (:id, :job, :product, now())
				""").param("id", this.milestone).param("job", this.job).param("product", product).update();
		this.jdbc.sql("""
				INSERT INTO payment.ledger_entry (id, operation_key, entry_type, bucket, job_id, product_id, milestone_id, amount_vnd,
				    vnp_transaction_no, created_at)
				VALUES (:id, :key, 'FUND', 'MILESTONE', :job, :product, :milestone, 1500000, :no, now())
				""").param("id", UUID.randomUUID()).param("key", "FUND:" + UUID.randomUUID()).param("job", this.job)
			.param("product", product).param("milestone", this.milestone)
			.param("no", String.valueOf(REPOSITORY_IDS.incrementAndGet() * 7919)).update();
	}

	private ResultActions accept(UUID handover, long version) throws Exception {
		return this.mvc.perform(post("/api/v1/handovers/" + handover + "/accept").with(as(this.lan, Role.CUSTOMER)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"version\":" + version + ",\"checks\":[{\"criterionId\":\"" + this.criterion + "\",\"met\":true}]}"));
	}

	private long version() {
		return this.jdbc.sql("SELECT version FROM job.job WHERE id = :id").param("id", this.job).query(Long.class).single();
	}

	private String milestoneState() {
		return this.jdbc.sql("SELECT state FROM job.milestone WHERE id = :id").param("id", this.milestone).query(String.class)
			.single();
	}

	private long releases() {
		return this.jdbc.sql("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'RELEASE_POOLED' AND job_id = :job")
			.param("job", this.job).query(Long.class).single();
	}

	private String acceptance(UUID handover) {
		return this.jdbc.sql("""
				SELECT status FROM delivery.handover_acceptance WHERE handover_id = :id ORDER BY seq DESC LIMIT 1
				""").param("id", handover).query(String.class).single();
	}

	private long openTodos(String key, UUID account) {
		return this.jdbc.sql("SELECT count(*) FROM notification.todo WHERE todo_key = :key AND account_id = :id AND closed_at IS NULL")
			.param("key", key).param("id", account).query(Long.class).single();
	}

	private ResultActions preflight() throws Exception {
		return this.mvc.perform(get("/api/v1/boards/" + this.job + "/handovers/preflight").param("milestoneId",
				this.milestone.toString()).with(as(this.maker, this.makerRole)));
	}

	private ResultActions handOver(long version) throws Exception {
		return handOver(version, TEAM_CODE_NOTICE);
	}

	/** "Gửi bàn giao" naming N-33's version as the form sent it (Story 23.8b); {@code null} leaves it out. */
	private ResultActions handOver(long version, String notice) throws Exception {
		return this.mvc.perform(post("/api/v1/boards/" + this.job + "/handovers").with(as(this.maker, this.makerRole)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"milestoneId\":\"" + this.milestone + "\",\"version\":" + version + ",\"criteria\":[{\"criterionId\":\""
					+ this.criterion + "\",\"met\":true,\"note\":\"Đạt: không còn đặt trùng.\"}],"
					+ (notice == null ? "" : "\"teamCodeNoticeVersion\":\"" + notice + "\",")
					+ "\"previewUrl\":\"https://so-dat-ban-gd1.vercel.app\"}"));
	}

	private RequestPostProcessor as(UUID account, Role role) {
		return IdentityTestSupport.signedIn(this.sessions, account, role, this.clock.instant());
	}

}
