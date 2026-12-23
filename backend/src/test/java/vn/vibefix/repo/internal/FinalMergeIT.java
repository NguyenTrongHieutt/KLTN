package vn.vibefix.repo.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import vn.vibefix.github.ActionsRuns;
import vn.vibefix.github.internal.ActionsExchangeSupport;
import vn.vibefix.github.internal.GitHubStub;
import vn.vibefix.github.internal.TestKeys;
import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.job.JobCompletion;
import vn.vibefix.operations.ExternalOperations;
import vn.vibefix.operations.Lane;
import vn.vibefix.operations.OperationRequest;
import vn.vibefix.operations.internal.OperationWorker;
import vn.vibefix.repo.internal.JobGrants.Grant;
import vn.vibefix.support.IntegrationTest;

/**
 * Story 23.9a (FR-37, AD-5, AD-11, AD-44, AD-46, R1, D7, SG-9, SG-19): a Code Job in Closing gets its Final Merge
 * check -- the Source Repository read again through the Customer's Source App, every team grant revoked, J9's guard,
 * the whole Job's Sensitive Changes, and the two {@code .github/workflows/} trees. The Customer confirms N-18, and
 * one run of the published {@code vibefix.yml} on their own GitHub Actions pushes the Intermediary's merge commit to
 * a new {@code vibefix/final-{jobId}} branch. vibefix reads that branch back, applies J9 and tells both sides; the
 * Customer merges the branch themselves on GitHub. vibefix opens no pull request and writes nothing in the Customer's
 * repository. A workflow-file difference, an existing branch, Actions' quota or a failed run names its reason.
 * GitHub and git hosting are {@link GitHubStub}; the stub runs no workflow, so a test pushes what the run would.
 * <p>
 * Story 23.10a (FR-38, D10) adds the closing choice's second path: "Tôi đã tự tải / clone từ GitHub" records the code
 * receipt and applies J9 with {@code SELF_DOWNLOAD}. It is open beside a Final Merge that is out or that failed with
 * its reason -- a receipt that lands first wins and leaves the run {@code Obsolete} -- and refused once the branch
 * reads back. The Mentor reads the choice and its outcome, never the Customer's own actions.
 * <p>
 * Story 23.10c retired the ZIP Fallback: a refusal records its reason, releases the marker and leaves the row
 * {@code REQUESTED}, so the Job stays in Closing under the FR-37 deadline and the self-download stays offered --
 * the Final Merge, though, is never offered again. Nothing builds, stores or announces a ZIP anywhere.
 * <p>
 * Story 24.5b: J8's row waits on the team's revocation with no check requested, and the read-back of the last team
 * grant requests it, both under the closing choice's row lock, so neither order loses it. A check that defers records
 * what it waits for and when it looks again, which only the Customer's view shows, and their reads never wake it.
 */
class FinalMergeIT extends IntegrationTest {

	private static final Path DIRECTORY;

	private static final GitHubStub GITHUB;

	private static final AtomicLong IDS = new AtomicLong(770000);

	/** The Source App's webhook secret (Story 24.5a), fake and built at run time. */
	private static final byte[] SOURCE_SECRET;

	static {
		try {
			DIRECTORY = Files.createTempDirectory("final-merge-it-");
			GITHUB = new GitHubStub(Files.createDirectories(DIRECTORY.resolve("git")));
			SOURCE_SECRET = ActionsExchangeSupport.webhookSecret(DIRECTORY.resolve("source-webhook-secret"));
			// AD-46: the runner the organization read-back requires (Story 23.3).
			GITHUB.runner("vibefix-runner");
			// Story 23.4: the stub stands in for GitHub Actions' OIDC issuer, whose ID tokens a run exchanges.
			ActionsExchangeSupport.issue(GITHUB);
			Files.writeString(DIRECTORY.resolve("app-key"), TestKeys.pkcs1());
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
	private TransactionTemplate transactions;

	@Autowired
	private FinalMergeAuthorizations authorizations;

	@Autowired
	private ActionsRuns runs;

	@Autowired
	private JobCompletion completion;

	@Autowired
	private vn.vibefix.timers.internal.DeadlinePoller deadlines;

	@Autowired
	private FinalMerges merges;

	@Autowired
	private CodeReceipts receipts;

	@Autowired
	private org.springframework.context.ApplicationContext context;

	@Autowired
	private Revocations revocations;

	@Autowired
	private JobGrants grants;

	@Autowired
	private ExternalOperations operations;

	private UUID lan;

	private UUID hung;

	private UUID job;

	private String owner;

	private String name;

	private long repository;

	private long ownerId;

	private String intermediary;

	private long intermediaryId;

	private String handed;

	private long workingId;

	private String working;

	@DynamicPropertySource
	static void github(DynamicPropertyRegistry registry) {
		registry.add("vibefix.github.api-url", () -> GITHUB.apiUrl().toString());
		registry.add("vibefix.github.git-url", () -> GITHUB.gitUrl().toString());
		registry.add("vibefix.github.platform-app.id", () -> "123456");
		registry.add("vibefix.github.platform-app.installation-id", () -> String.valueOf(GitHubStub.INSTALLATION));
		registry.add("vibefix.github.platform-app.key-file", () -> DIRECTORY.resolve("app-key").toString());
		registry.add("vibefix.github.runner-repository", () -> "vibefix-runner");
		// Story 23.5: the Source checks, the dispatch and the branch read-back go through the Customer's Source App.
		registry.add("vibefix.github.source-app.id", () -> "2222");
		registry.add("vibefix.github.source-app.key-file", () -> DIRECTORY.resolve("app-key").toString());
		// Story 24.5a: the Source App's webhook, which tells the Final Merge that its run completed.
		registry.add("vibefix.github.source-app.webhook-secret-file",
				() -> DIRECTORY.resolve("source-webhook-secret").toString());
		// Story 23.4: the run reaches the exchange through the dev stack's tunnel.
		registry.add("vibefix.github.exchange.public-url", () -> "https://exchange.example.test");
		registry.add("vibefix.github.exchange.issuer", () -> GITHUB.apiUrl().toString());
	}

	@AfterAll
	static void stop() {
		GITHUB.close();
	}

	@BeforeEach
	void aClosingCodeJobWithOneMergedHandover() throws Exception {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.hung = IdentityTestSupport.insertAccount(this.jdbc, Role.MENTOR, null);
		long id = IDS.incrementAndGet();
		// The Customer's own repository: GitHub shows them as its owner and administrator.
		this.ownerId = this.jdbc.sql("SELECT github_user_id FROM identity.account WHERE id = :id").param("id", this.lan)
			.query(Long.class)
			.single();
		this.owner = "quan-may-" + id;
		this.name = "so-dat-ban";
		this.repository = id;
		GITHUB.source(this.owner, this.name);
		GITHUB.publish(this.owner, this.name, this.repository, this.ownerId, true, true);
		// The Customer's Source App on exactly the Source Repository, and the published vibefix.yml on its default
		// branch, which the dispatch needs there (Story 23.5); the Intermediary is copied from it, so both trees hold
		// the same workflow files.
		GITHUB.installSource(this.owner, this.name, this.repository, this.ownerId);
		GITHUB.push(this.owner, this.name, "main", ".github/workflows/vibefix.yml",
				GitHubStub.published(GitHubStub.CUSTOMER_WORKFLOW));
		GITHUB.sourceFiles.put(this.owner + "/" + this.name + ":.github/workflows/vibefix.yml",
				GitHubStub.published(GitHubStub.CUSTOMER_WORKFLOW));
		String approved = GITHUB.head(this.owner, this.name, "main");
		this.intermediary = "job-" + id + "-intermediary";
		this.intermediaryId = GITHUB.platformRepository(this.intermediary, this.owner, this.name);
		this.workingId = GITHUB.platformRepository("job-" + id + "-working", GitHubStub.ORGANIZATION, this.intermediary);
		this.working = GitHubStub.ORGANIZATION + "/job-" + id + "-working";
		// One accepted handover, merged into the Intermediary default branch by repo.
		this.handed = GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", "package.json",
				"{\"name\":\"quan-may\"}\n", "Bàn giao Giai đoạn 1", "hung@example.test");

		UUID product = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ đặt bàn Quán Mây', 'Đặt bàn.', ARRAY['LOVABLE'], :github, :name, 'User', 'main',
				    '1.0', '1.0', '1.0', now(), now())
				""").param("id", product).param("owner", this.lan).param("github", this.repository)
			.param("name", this.owner + "/" + this.name).update();
		this.job = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, mentor_account_id,
				    selected_application_id, selected_at, version, created_at, updated_at, closing_at)
				VALUES (:id, :product, :owner, 'CLOSING', 'Sửa lỗi đặt bàn', 'Lỗi', 'Đúng', 'Khách', ARRAY['BUG_FIX'],
				    'UNDER_2M', DATE '2026-12-01', '{}'::jsonb, 14, :now, :now, :mentor, :application, :now, 8, :now, :now, :now)
				""").param("id", this.job).param("product", product).param("owner", this.lan).param("mentor", this.hung)
			.param("application", UUID.randomUUID()).param("now", now).update();
		this.jdbc.sql("""
				INSERT INTO repo.job_setup (id, job_id, product_id, status, source_full_name, default_branch, head_sha,
				    head_read_at, approved_sha, confirmed_at, intermediary_github_id, intermediary_name, working_github_id,
				    working_name, checked_at, intermediary_at, working_at, copied_at, started_at, finished_at)
				VALUES (:id, :job, :product, 'DONE', :source, 'main', :sha, :now, :sha, :now, :intermediaryId, :intermediary,
				    :workingId, :working, :now, :now, :now, :now, :now, :now)
				""").param("id", UUID.randomUUID()).param("job", this.job).param("product", product)
			.param("source", this.owner + "/" + this.name).param("sha", approved)
			.param("intermediaryId", this.intermediaryId)
			.param("intermediary", GitHubStub.ORGANIZATION + "/" + this.intermediary).param("workingId", this.workingId)
			.param("working", this.working).param("now", now).update();
		this.jdbc.sql("""
				INSERT INTO repo.handover_merge (job_id, pull_number, handover_sha, head_after, merged_at)
				VALUES (:job, 1, :sha, :sha, :now)
				""").param("job", this.job).param("sha", this.handed).param("now", now).update();

		this.authorizations.open(this.job);
	}

	@Test
	void theCheckThenTheRunPushesTheBranchWhichIsReadBackAndTheJobCloses() throws Exception {
		check();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.status").value("REQUESTED"))
			.andExpect(jsonPath("$.merge.status").value("READY"))
			.andExpect(jsonPath("$.merge.sensitive[0].path").value("package.json"))
			.andExpect(jsonPath("$.merge.sensitive[0].kind").value("DEPENDENCIES"))
			.andExpect(jsonPath("$.merge.workflows").isEmpty())
			.andExpect(jsonPath("$.merge.run").doesNotExist());
		confirm(false).andExpect(status().isBadRequest());
		confirm(true).andExpect(status().isAccepted()).andExpect(jsonPath("$.merge.status").value("CONFIRMED"));
		assertThat(this.jdbc.sql("SELECT busy_purpose FROM job.job WHERE id = :id").param("id", this.job).query(String.class)
			.single()).isEqualTo("FINAL_MERGE");
		assertThat(openTodos()).isZero();
		confirm(true).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("FINAL_MERGE_CONFIRMED"));

		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(mergeStatus()).isEqualTo("RUNNING");
		UUID correlation = correlation();
		ActionsRuns.Correlation recorded = this.runs.correlation(correlation).orElseThrow();
		assertThat(recorded.operation()).isEqualTo(ActionsRuns.Operation.FINAL_MERGE);
		assertThat(recorded.repositoryId()).as("the run is in the Customer's own repository").isEqualTo(this.repository);
		assertThat(recorded.grant()).as("Contents read on the Intermediary alone (AD-44, NFR-5)")
			.containsExactly(this.intermediaryId);
		assertThat(recorded.confirmedHeadSha()).as("the SHA check is the copy's alone (AD-44)").isNull();
		assertThat(GITHUB.runs.get(runId()).get("inputs")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
			.containsEntry("operation", "final-merge")
			.containsEntry("sha", this.handed)
			.containsEntry("branch", "vibefix/final-" + this.job)
			.containsEntry("intermediary", GitHubStub.ORGANIZATION + "/" + this.intermediary)
			.doesNotContainKey("working");

		runPushesTheBranch();

		assertThat(mergeStatus()).isEqualTo("DONE");
		assertThat(authorizationStatus()).isEqualTo("USED");
		assertThat(jobState()).isEqualTo("CLOSED");
		assertThat(released()).as("the marker is released").isTrue();
		assertThat(GITHUB.head(this.owner, this.name, "vibefix/final-" + this.job)).as("the branch the Customer merges")
			.isEqualTo(this.handed);
		assertThat(GITHUB.head(this.owner, this.name, "main")).as("vibefix merges nothing itself")
			.isNotEqualTo(this.handed);
		assertThat(GITHUB.sourcePulls.getOrDefault(this.owner + "/" + this.name, Map.of()))
			.as("vibefix opens no pull request in a Customer repository")
			.isEmpty();
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM notification.notification WHERE type = 'repo.final_branch_ready'
				    AND account_id IN (:lan, :hung)
				""").param("lan", this.lan).param("hung", this.hung).query(Long.class).single()).isEqualTo(2);
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.status").value("USED"))
			.andExpect(jsonPath("$.merge.status").value("DONE"))
			.andExpect(jsonPath("$.merge.branch").value("vibefix/final-" + this.job))
			.andExpect(jsonPath("$.merge.run.state").value("COMPLETED"))
			.andExpect(jsonPath("$.merge.run.conclusion").value("success"))
			.andExpect(jsonPath("$.merge.run.htmlUrl").value(GITHUB.runs.get(runId()).get("html_url")))
			.andExpect(jsonPath("$.merge.branchUrl")
				.value("https://github.com/" + this.owner + "/" + this.name + "/tree/vibefix/final-" + this.job))
			.andExpect(jsonPath("$.merge.compareUrl").value("https://github.com/" + this.owner + "/" + this.name
					+ "/compare/main...vibefix/final-" + this.job + "?expand=1"));
	}

	/**
	 * deferred-work 626: a run's own token can never push a file under {@code .github/workflows/}, so a difference
	 * between the Source Repository's tree and the accepted code's replaces N-18's checkbox and nothing is dispatched.
	 */
	@Test
	void aWorkflowFileThatDiffersBlocksTheRunAndNamesItsReason() throws Exception {
		GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", ".github/workflows/ci.yml",
				"on: push\njobs: {}\n", "Bàn giao Giai đoạn 2", "hung@example.test");
		String head = GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "main");
		// The runtime role may not update repo.handover_merge, so the second handover's merge is a row of its own.
		this.jdbc.sql("""
				INSERT INTO repo.handover_merge (job_id, pull_number, handover_sha, head_after, merged_at)
				VALUES (:job, 2, :sha, :sha, :now)
				""").param("job", this.job).param("sha", head).param("now", Timestamp.from(this.clock.instant())).update();

		check();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.merge.status").value("READY"))
			.andExpect(jsonPath("$.merge.workflows[0]").value(".github/workflows/ci.yml"));
		confirm(true).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("WORKFLOW_FILES_CHANGED"));
		assertThat(sourceRuns()).as("no minute of the Customer's Actions is spent").isEmpty();
		assertThat(authorizationStatus()).as("the choice is still the Customer's").isEqualTo("REQUESTED");
	}

	/** A push vibefix never observed: the branch is read before each dispatch, so J9 follows without a second run. */
	@Test
	void aBranchAlreadyAtTheMergeCommitFinishesWithoutASecondRun() throws Exception {
		check();
		confirm(true).andExpect(status().isAccepted());
		GITHUB.pushCommit(GitHubStub.ORGANIZATION, this.intermediary, this.handed, this.owner, this.name,
				"vibefix/final-" + this.job);

		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(mergeStatus()).isEqualTo("DONE");
		assertThat(jobState()).isEqualTo("CLOSED");
		assertThat(sourceRuns()).as("nothing was dispatched").isEmpty();
	}

	/** Story 23.10c: a refusal is final for the merge, and leaves the closing choice and its deadline running. */
	@Test
	void aBranchAtAnotherCommitRefusesTheFinalMergeAndLeavesTheChoiceOpen() throws Exception {
		check();
		confirm(true).andExpect(status().isAccepted());
		GITHUB.pushCommit(GitHubStub.ORGANIZATION, this.intermediary, firstCommit(), this.owner, this.name,
				"vibefix/final-" + this.job);

		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(mergeStatus()).isEqualTo("REFUSED");
		assertThat(refusal()).isEqualTo("BRANCH_EXISTS");
		assertThat(released()).isTrue();
		assertThat(sourceRuns()).isEmpty();
		assertThat(this.jdbc.sql("SELECT status FROM operations.external_operation WHERE type = 'repo.final_merge'")
			.query(String.class).single()).isEqualTo("ABORTED");
		awaitListeners();
		assertThat(authorizationStatus()).as("the row stays open, so the FR-37 deadline still ends the Job")
			.isEqualTo("REQUESTED");
		assertThat(endReason()).isNull();
		assertThat(jobState()).isEqualTo("CLOSING");
		assertThat(openTodos()).as("the closing choice is the Customer's again").isOne();
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM audit.audit_entry WHERE action = 'repo.final_merge_refused' AND job_id = :job
				""").param("job", this.job).query(Long.class).single()).as("and the refusal is audited").isOne();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.merge.refusal").value("BRANCH_EXISTS"))
			.andExpect(jsonPath("$.merge.sensitive[0].path").value("package.json"))
			.andExpect(jsonPath("$.choice.finalMerge").value(false))
			.andExpect(jsonPath("$.choice.selfDownload").value(true));
	}

	/** R20: a run Actions' quota stopped names its reason at once, with the closing choice still open. */
	@Test
	void aRunActionsQuotaStoppedEndsTheFinalMergeWithItsReason() throws Exception {
		check();
		confirm(true).andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		GITHUB.failBeforeAnyJob(runId());

		runCompleted();

		assertThat(mergeStatus()).isEqualTo("REFUSED");
		assertThat(refusal()).isEqualTo("ACTIONS_QUOTA");
		assertThat(released()).isTrue();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.merge.refusal").value("ACTIONS_QUOTA"))
			.andExpect(jsonPath("$.merge.run.conclusion").value("failure"))
			.andExpect(jsonPath("$.merge.branchUrl").doesNotExist());
	}

	/**
	 * AD-44: a run vibefix's exchange refused pushes nothing, and a second would be refused the same way, so the
	 * Final Merge is refused {@code EXCHANGE_REFUSED} and the closing choice stays open with that reason.
	 */
	@Test
	void anExchangeRefusalRefusesTheFinalMergeAndLeavesTheChoiceOpen() throws Exception {
		check();
		confirm(true).andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		// A run someone else started: its ID token is refused, so no token ever reaches it (Story 23.4).
		GITHUB.runs.get(runId()).put("triggering_actor", Map.of("login", "mallory", "type", "User"));
		exchange().andExpect(status().isForbidden()).andExpect(jsonPath("$.reason").value("RUN"));
		// Story 24.5a: the refusal itself wakes the Final Merge.
		awaitListeners();

		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(mergeStatus()).isEqualTo("REFUSED");
		assertThat(refusal()).isEqualTo("EXCHANGE_REFUSED");
		assertThat(released()).isTrue();
		assertThat(this.jdbc.sql("SELECT status FROM operations.external_operation WHERE type = 'repo.final_merge'")
			.query(String.class).single()).isEqualTo("ABORTED");
		awaitListeners();
		assertThat(authorizationStatus()).isEqualTo("REQUESTED");
		assertThat(jobState()).isEqualTo("CLOSING");
	}

	/**
	 * AD-46: a run still out after {@link ActionsRuns#RUN_TIMEOUT} is given up -- its correlation closed, so it can
	 * never exchange, and its run cancelled -- and another is dispatched under a new correlation. Story 24.5a: nothing
	 * reads it before; its {@code repo.actions_run_timeout} Deadline wakes the Final Merge, which reads it once.
	 */
	@Test
	void aRunThatDoesNotCompleteWithinItsTimeoutIsClosedCancelledAndDispatchedAgain() throws Exception {
		check();
		confirm(true).andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		UUID first = correlation();
		long firstRun = runId();
		GITHUB.startRun(firstRun);
		assertThat(nextAttempt()).as("no interval re-read: it waits for its backstop")
			.isEqualTo(dispatchedAt().plus(ActionsRuns.CORRELATION_LIFETIME));
		this.mvc.perform(delivery()).andExpect(status().isAccepted());
		awaitListeners();
		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).as("a run in progress wakes nothing").isZero();

		this.clock.advance(ActionsRuns.RUN_TIMEOUT);
		this.deadlines.runDue();
		assertThat(timeout(first)).isEqualTo("FIRED");
		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(runStatus()).as("read once, still in progress").isEqualTo("IN_PROGRESS");
		assertThat(runConclusion()).isEqualTo(FinalMergeOperation.TIMED_OUT);
		assertThat(this.jdbc.sql("""
				SELECT status || ':' || error_code FROM operations.external_operation WHERE type = 'repo.final_merge'
				""").query(String.class).single()).isEqualTo("PENDING:RUN_FAILED");
		assertThat(this.runs.correlation(first).orElseThrow().status()).as("closed")
			.isEqualTo(ActionsRuns.Status.EXPIRED);
		assertThat(GITHUB.seen).as("and its run cancelled").anyMatch(request -> request.method().equals("POST")
				&& request.path().equals("/repos/" + this.owner + "/" + this.name + "/actions/runs/" + firstRun + "/cancel"));
		exchange(first, firstRun).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.reason").value("CORRELATION"));

		this.clock.advance(FinalMergeOperation.POLICY.delayAfter(1).plusSeconds(1));
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(correlation()).as("a second run, under its own correlation").isNotEqualTo(first);
		runPushesTheBranch();

		assertThat(mergeStatus()).isEqualTo("DONE");
	}

	/** A run that succeeded but whose branch does not read back is spent: another is dispatched, and that one reads. */
	@Test
	void aSuccessfulRunWhoseBranchDoesNotReadBackIsDispatchedAgain() throws Exception {
		check();
		confirm(true).andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		UUID first = correlation();
		// The run concluded success and pushed nothing: the branch is not there.
		GITHUB.completeRun(runId(), "success");

		runCompleted();

		assertThat(runConclusion()).isEqualTo(FinalMergeOperation.NOT_READ_BACK);
		assertThat(mergeStatus()).as("not done: nothing was read back").isEqualTo("RUNNING");
		assertThat(this.jdbc.sql("""
				SELECT status || ':' || error_code FROM operations.external_operation WHERE type = 'repo.final_merge'
				""").query(String.class).single()).isEqualTo("PENDING:RUN_FAILED");
		assertThat(jobState()).isEqualTo("CLOSING");

		this.clock.advance(FinalMergeOperation.POLICY.delayAfter(1).plusSeconds(1));
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(correlation()).isNotEqualTo(first);
		runPushesTheBranch();

		assertThat(mergeStatus()).isEqualTo("DONE");
	}

	/**
	 * AD-6: once the attempts run out the Final Merge is refused for good -- the step that cannot be undone. A run
	 * still queued is given up with it, so it can never exchange and push afterwards, and a vibefix-side code is
	 * stored as {@code RUN_FAILED}, the only reason the closure section can word. The Job stays in Closing under its
	 * deadline, with the self-download offered (Story 23.10c).
	 */
	@Test
	void theAttemptsRunningOutRefusesTheFinalMergeAndGivesUpTheRunStillQueued() throws Exception {
		check();
		confirm(true).andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		UUID correlation = correlation();
		long run = runId();
		// GitHub stops answering the Source read, so every later attempt fails before it looks at the run.
		GITHUB.unavailable.add("GET /repos/" + this.owner + "/" + this.name);
		try {
			// Story 24.5a: nothing reads the queued run on an interval; its Deadline wakes the Final Merge.
			this.clock.advance(ActionsRuns.RUN_TIMEOUT);
			this.deadlines.runDue();
			assertThat(timeout(correlation)).isEqualTo("FIRED");
			for (int attempt = 1; attempt <= FinalMergeOperation.POLICY.maxAttempts(); attempt++) {
				this.clock.advance(FinalMergeOperation.POLICY.delayAfter(attempt).plusSeconds(1));
				this.worker.runDue(Lane.GITHUB_LONG);
			}
		}
		finally {
			GITHUB.unavailable.clear();
		}
		awaitListeners();

		assertThat(this.jdbc.sql("""
				SELECT status || ':' || error_code FROM operations.external_operation WHERE type = 'repo.final_merge'
				""").query(String.class).single()).isEqualTo("FAILED:GITHUB_HTTP_502");
		assertThat(mergeStatus()).isEqualTo("REFUSED");
		assertThat(refusal()).as("the closure section words only its own reasons").isEqualTo("RUN_FAILED");
		assertThat(released()).as("the marker is released").isTrue();
		assertThat(this.runs.correlation(correlation).orElseThrow().status()).as("the queued run is given up")
			.isEqualTo(ActionsRuns.Status.EXPIRED);
		assertThat(GITHUB.seen).as("and cancelled, so it never pushes after the refusal")
			.anyMatch(request -> request.method().equals("POST")
					&& request.path().equals("/repos/" + this.owner + "/" + this.name + "/actions/runs/" + run + "/cancel"));
		assertThat(authorizationStatus()).isEqualTo("REQUESTED");
		assertThat(jobState()).isEqualTo("CLOSING");
	}

	/** A run that failed for another reason is dispatched again under a new correlation (AD-6). */
	@Test
	void aFailedRunIsDispatchedAgainUnderANewCorrelation() throws Exception {
		check();
		confirm(true).andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		UUID first = correlation();
		GITHUB.completeRun(runId(), "failure");
		runCompleted();

		assertThat(mergeStatus()).as("still running: the lane tries again").isEqualTo("RUNNING");
		this.clock.advance(FinalMergeOperation.POLICY.delayAfter(1).plusSeconds(1));
		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(correlation()).as("a second run, under its own correlation").isNotEqualTo(first);
		runPushesTheBranch();
		assertThat(mergeStatus()).isEqualTo("DONE");
	}

	/** Story 9.4 (AD-28): an open Dispute pauses the dispatch; nothing runs on the Customer's Actions meanwhile. */
	@Test
	void anOpenDisputePausesTheDispatch() throws Exception {
		check();
		confirm(true).andExpect(status().isAccepted());
		this.jdbc.sql("UPDATE job.job SET frozen_at = :now WHERE id = :id").param("now", Timestamp.from(this.clock.instant()))
			.param("id", this.job).update();

		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(mergeStatus()).isEqualTo("CONFIRMED");
		assertThat(sourceRuns()).isEmpty();
		assertThat(this.jdbc.sql("SELECT status FROM operations.external_operation WHERE type = 'repo.final_merge'")
			.query(String.class).single()).isEqualTo("PENDING");

		this.jdbc.sql("UPDATE job.job SET frozen_at = NULL WHERE id = :id").param("id", this.job).update();
		this.clock.advance(FinalMergeOperation.FROZEN_WAIT.plusMinutes(1));
		this.worker.runDue(Lane.GITHUB_LONG);
		runPushesTheBranch();

		assertThat(mergeStatus()).isEqualTo("DONE");
	}

	/**
	 * Story 23.10a (FR-38, D10): the closing choice's second path. "Tôi đã tự tải / clone từ GitHub" records the code
	 * receipt, spends the choice and closes the Job with no ZIP of any kind; confirming again says so.
	 */
	@Test
	void theCustomerMayConfirmTheyHaveTheCodeThemselvesUntilTheBranchIsReadBack() throws Exception {
		// Story 26.8: the Intermediary's link is for a Customer who reads it on GitHub ("Xem mã trên GitHub" on and
		// accepted), which this one does.
		this.jdbc.sql("""
				INSERT INTO repo.job_grant (id, job_id, product_id, account_id, role, github_login, repository_github_id,
				    repository_name, crew_change, status, accepted_at, created_at)
				SELECT :id, :job, product_id, :customer, 'CUSTOMER', 'lan', :repository, :name, false, 'ACCEPTED', now(), now()
				FROM job.job WHERE id = :job
				""").param("id", UUID.randomUUID()).param("job", this.job).param("customer", this.lan)
			.param("repository", this.intermediaryId).param("name", GitHubStub.ORGANIZATION + "/" + this.intermediary)
			.update();
		check();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.audience").value("CUSTOMER"))
			.andExpect(jsonPath("$.choice.finalMerge").value(true))
			.andExpect(jsonPath("$.choice.selfDownload").value(true))
			.andExpect(jsonPath("$.choice.intermediaryUrl")
				.value("https://github.com/" + GitHubStub.ORGANIZATION + "/" + this.intermediary))
			.andExpect(jsonPath("$.outcome").doesNotExist());

		receipt(8).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("USED"))
			.andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"))
			.andExpect(jsonPath("$.receipt.confirmedBy").value(this.lan.toString()))
			.andExpect(jsonPath("$.choice.finalMerge").value(false))
			.andExpect(jsonPath("$.choice.selfDownload").value(false));

		assertThat(this.jdbc.sql("SELECT confirmed_by FROM repo.code_receipt WHERE job_id = :job").param("job", this.job)
			.query(UUID.class).single()).isEqualTo(this.lan);
		assertThat(authorizationStatus()).isEqualTo("USED");
		assertThat(jobState()).isEqualTo("CLOSED");
		assertThat(openTodos()).isZero();
		awaitListeners();
		receipt(9).andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("CODE_RECEIPT_RECORDED"));
	}

	/** AD-23: the Job's version is checked, after what is already settled. */
	@Test
	void aReceiptOnAnotherVersionIsStale() throws Exception {
		check();

		receipt(7).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STALE"));

		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.code_receipt WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).isZero();
	}

	/**
	 * Story 23.10a: choosing one path does not close the other. A receipt that lands while the run is out wins: the
	 * marker goes with it, J9 applies, and the run then finds its marker gone and ends {@code Obsolete}.
	 */
	@Test
	void aReceiptDuringTheRunWinsAndTheRunEndsObsolete() throws Exception {
		check();
		confirm(true).andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("RUNNING");

		receipt(8).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"));

		assertThat(jobState()).isEqualTo("CLOSED");
		assertThat(released()).as("the Final Merge's marker went with the receipt").isTrue();
		// Story 24.5a: nothing reads the run meanwhile; at its backstop at the latest the attempt finds the marker gone.
		this.clock.advance(ActionsRuns.CORRELATION_LIFETIME);
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(this.jdbc.sql("""
				SELECT status || ':' || error_code FROM operations.external_operation WHERE type = 'repo.final_merge'
				""").query(String.class).single()).isEqualTo("OBSOLETE:NOT_CONFIRMED");
	}

	/** R20, D10: a Final Merge that failed with its reason leaves the self-download open, and it closes the Job. */
	@Test
	void aReceiptAfterAFailedFinalMergeStillCloses() throws Exception {
		check();
		confirm(true).andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		GITHUB.failBeforeAnyJob(runId());
		runCompleted();
		awaitListeners();
		assertThat(refusal()).isEqualTo("ACTIONS_QUOTA");

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.choice.finalMerge").value(false))
			.andExpect(jsonPath("$.choice.selfDownload").value(true));
		// The refusal left the row open (Story 23.10c), so the Job is still Closing and the receipt is what ends it.
		receipt(version()).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"));

		assertThat(jobState()).isEqualTo("CLOSED");
		assertThat(authorizationStatus()).isEqualTo("USED");
		assertThat(this.jdbc.sql("SELECT confirmed_by FROM repo.code_receipt WHERE job_id = :job").param("job", this.job)
			.query(UUID.class).single()).isEqualTo(this.lan);
	}

	/** The branch was read back: the code is in the Customer's project already, so there is nothing left to receive. */
	@Test
	void aFinalMergeReadBackRefusesTheReceipt() throws Exception {
		check();
		confirm(true).andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		runPushesTheBranch();
		assertThat(mergeStatus()).isEqualTo("DONE");

		receipt(9).andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("FINAL_MERGE_DONE"));

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.outcome").value("MERGED"))
			.andExpect(jsonPath("$.choice.selfDownload").value(false));
	}

	/**
	 * The check reads the Customer's own repository and spends their Actions, so only their own read starts it: a
	 * Mentor who opens JOB-1 first reads the choice and starts nothing.
	 */
	@Test
	void theMentorsReadStartsNoCheck() throws Exception {
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.hung, Role.MENTOR)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("MENTOR"));

		assertThat(mergeStatus()).as("no Final Merge row of its own").isEqualTo("NONE");
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM operations.external_operation WHERE type = 'repo.final_merge_check'
				""").query(Long.class).single()).isZero();
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM audit.audit_entry WHERE action = 'repo.final_merge_check_requested' AND job_id = :job
				""").param("job", this.job).query(Long.class).single()).isZero();
	}

	/** EXPERIENCE.md's closure section: the Mentor reads the choice and its outcome, never the Customer's actions. */
	@Test
	void theMentorReadsTheChoiceAndItsOutcomeOnly() throws Exception {
		check();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.hung, Role.MENTOR)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("MENTOR"))
			.andExpect(jsonPath("$.choice.selfDownload").value(true))
			.andExpect(jsonPath("$.choice.intermediaryUrl").doesNotExist())
			.andExpect(jsonPath("$.merge").doesNotExist())
			.andExpect(jsonPath("$.receipt").doesNotExist());

		receipt(8).andExpect(status().isOk());

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"))
			.andExpect(jsonPath("$.receipt").doesNotExist());
	}

	@Test
	void aHeadThatMovedOutsideTheHandoversFailsTheGuard() throws Exception {
		GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", "extra.txt", "x\n");
		check();

		assertThat(mergeStatus()).isEqualTo("REFUSED");
		assertThat(refusal()).isEqualTo("J9_GUARD");
	}

	/** Story 24.5b: an access not yet revoked makes the row wait on the revocation, and no check is requested. */
	@Test
	void anAccessNotYetRevokedMakesTheCheckWait() throws Exception {
		teamGrant(this.hung, "MENTOR", "INVITING");
		check();

		assertThat(mergeStatus()).isEqualTo("CHECKING");
		assertThat(waitingFor()).isEqualTo("REVOCATION");
		assertThat(checkOperations()).as("nothing looks before the revocation reads back").isZero();
	}

	/**
	 * Story 24.5b, the usual J8: the team's revocation starts in the same moment, so prepare finds both grants still
	 * revoking. The row waits on the revocation with no check requested and no time, the Customer's card says so, and
	 * their read every few seconds requests nothing. The Mentor's view carries no wait.
	 */
	@Test
	void j8WithTheTeamStillRevokingWaitsOnTheRevocationWithNoCheck() throws Exception {
		teamGrant(this.hung, "MENTOR", "REVOKING");
		teamGrant(crewMember(), "CREW", "REVOKING");

		this.merges.prepare(this.job);

		assertThat(mergeStatus()).isEqualTo("CHECKING");
		assertThat(waitingFor()).isEqualTo("REVOCATION");
		assertThat(nextCheckAt()).isNull();
		assertThat(checkOperations()).isZero();
		assertThat(checkRequests()).isZero();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.merge.status").value("CHECKING"))
			.andExpect(jsonPath("$.merge.wait.reason").value("REVOCATION"))
			.andExpect(jsonPath("$.merge.wait.nextCheckAt").doesNotExist());
		assertThat(checkOperations()).as("the Customer's read requests nothing either").isZero();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.hung, Role.MENTOR)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.merge").doesNotExist());
	}

	/**
	 * Story 24.5b: the first of two read-backs requests nothing; the last one -- here through the revocation's own
	 * operation on GitHub -- requests the check in its own transaction and clears the wait, and the check reaches
	 * {@code READY} at once, with no ten-minute wait.
	 */
	@Test
	void theLastTeamReadBackRequestsTheCheckWhichIsReadyAtOnce() throws Exception {
		UUID mentor = teamGrant(this.hung, "MENTOR", "REVOKING");
		UUID crew = teamGrant(crewMember(), "CREW", "REVOKING");
		this.merges.prepare(this.job);

		this.revocations.revoked(grant(mentor));

		assertThat(checkOperations()).as("not the last read-back").isZero();
		assertThat(waitingFor()).isEqualTo("REVOCATION");

		this.transactions.executeWithoutResult(status -> this.operations
			.request(new OperationRequest(Revocations.REVOKE, crew, Map.of("grantId", crew.toString()), null, null, 0)));
		this.worker.runDue(Lane.GITHUB_SHORT);

		assertThat(grantStatus(crew)).isEqualTo("REVOKED");
		assertThat(waitingFor()).isNull();
		assertThat(nextCheckAt()).isNull();
		assertThat(checkStatus()).isEqualTo("PENDING");
		assertThat(checkRequests()).isOne();
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("READY");
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.merge.status").value("READY"))
			.andExpect(jsonPath("$.merge.wait").doesNotExist());
		awaitListeners();
	}

	/** Story 24.5b: a J8 whose team grants all read back already requests the check at once, as before. */
	@Test
	void j8WithEveryTeamGrantAlreadyRevokedRequestsTheCheckAtOnce() throws Exception {
		teamGrant(this.hung, "MENTOR", "REVOKED");

		this.merges.prepare(this.job);

		assertThat(waitingFor()).isNull();
		assertThat(checkStatus()).isEqualTo("PENDING");
		assertThat(checkRequests()).isOne();
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("READY");
	}

	/**
	 * Story 24.5b: J8's prepare locks first and finds the grant still revoking; the read-back of that last grant,
	 * which waited on the lock, then reads the waiting row and requests the check. Exactly one request.
	 */
	@Test
	void aReadBackThatWaitedOnJ8sLockRequestsTheCheckOnce() throws Exception {
		UUID mentor = teamGrant(this.hung, "MENTOR", "REVOKING");
		Grant grant = grant(mentor);
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger holder = new AtomicInteger();
		CompletableFuture<Void> j8 = CompletableFuture.runAsync(() -> this.transactions.executeWithoutResult(status -> {
			this.merges.prepare(this.job);
			holder.set(backend());
			locked.countDown();
			await(release);
		}));
		assertThat(locked.await(15, TimeUnit.SECONDS)).isTrue();
		CompletableFuture<Void> readBack = CompletableFuture.runAsync(() -> this.revocations.revoked(grant));
		awaitBlockedBy(holder.get());
		release.countDown();
		j8.get(15, TimeUnit.SECONDS);
		readBack.get(15, TimeUnit.SECONDS);

		assertThat(checkOperations()).isOne();
		assertThat(checkRequests()).as("from the read-back, which locked second").isOne();
		assertThat(waitingFor()).isNull();
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("READY");
		awaitListeners();
	}

	/**
	 * Story 24.5b: the last read-back locks first and finds no Final Merge yet; J8's prepare, which waited on the lock,
	 * then reads the grant revoked and requests the check itself. Exactly one request.
	 */
	@Test
	void j8ThatWaitedOnTheReadBacksLockRequestsTheCheckOnce() throws Exception {
		UUID mentor = teamGrant(this.hung, "MENTOR", "REVOKING");
		Grant grant = grant(mentor);
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger holder = new AtomicInteger();
		CompletableFuture<Void> readBack = CompletableFuture
			.runAsync(() -> this.transactions.executeWithoutResult(status -> {
				this.revocations.revoked(grant);
				holder.set(backend());
				locked.countDown();
				await(release);
			}));
		assertThat(locked.await(15, TimeUnit.SECONDS)).isTrue();
		CompletableFuture<Void> j8 = CompletableFuture.runAsync(() -> this.merges.prepare(this.job));
		awaitBlockedBy(holder.get());
		release.countDown();
		readBack.get(15, TimeUnit.SECONDS);
		j8.get(15, TimeUnit.SECONDS);

		assertThat(checkOperations()).isOne();
		assertThat(checkRequests()).as("from J8's prepare, which locked second").isOne();
		assertThat(waitingFor()).isNull();
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("READY");
		awaitListeners();
	}

	/**
	 * Story 24.5b: a re-check that still finds an access not yet revoked defers ten minutes, as before, and records the
	 * wait with its time; the Customer's reads leave it alone, and the read-back of that grant wakes it at once.
	 */
	@Test
	void aRecheckThatFindsAnAccessNotYetRevokedWaitsUntilTheReadBackWakesIt() throws Exception {
		this.merges.prepare(this.job);
		assertThat(checkStatus()).as("nothing to wait for yet").isEqualTo("PENDING");
		UUID mentor = teamGrant(this.hung, "MENTOR", "REVOKING");

		this.worker.runDue(Lane.GITHUB_LONG);

		Instant at = this.clock.instant().plus(FinalMergeCheckOperation.SHORT_WAIT);
		assertThat(mergeStatus()).isEqualTo("CHECKING");
		assertThat(waitingFor()).isEqualTo("REVOCATION");
		assertThat(nextCheckAt()).isEqualTo(at);
		assertThat(checkNextAttempt()).isEqualTo(at);
		this.clock.advance(Duration.ofSeconds(5));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.merge.wait.reason").value("REVOCATION"))
			.andExpect(jsonPath("$.merge.wait.nextCheckAt").value(at.toString()));
		assertThat(checkNextAttempt()).as("still revoking: the read wakes nothing").isEqualTo(at);

		this.revocations.revoked(grant(mentor));

		assertThat(waitingFor()).isNull();
		assertThat(checkNextAttempt()).as("woken").isEqualTo(this.clock.instant());
		assertThat(checkRequests()).isEqualTo(2);
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("READY");
		awaitListeners();
	}

	/**
	 * Story 24.5b: a frozen Job defers the check ten minutes, and the row says it waits for the dispute. Once the dispute
	 * ends, the re-check at that time is {@code READY} and waits for nothing.
	 */
	@Test
	void aFrozenJobMakesTheCheckWaitForTheDispute() throws Exception {
		Instant at = freezeAndCheck();

		this.jdbc.sql("UPDATE job.job SET frozen_at = NULL WHERE id = :id").param("id", this.job).update();
		this.clock.advance(FinalMergeCheckOperation.SHORT_WAIT);
		assertThat(this.clock.instant()).isAfter(at);
		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(mergeStatus()).isEqualTo("READY");
		assertThat(waitingFor()).isNull();
		assertThat(nextCheckAt()).isNull();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.merge.status").value("READY"))
			.andExpect(jsonPath("$.merge.wait").doesNotExist());
	}

	/** Story 24.5b: a re-check after a wait that fails J9's guard is refused, and the refusal waits for nothing. */
	@Test
	void aRecheckAfterAWaitThatFailsTheGuardIsRefusedWithNoWait() throws Exception {
		freezeAndCheck();

		this.jdbc.sql("UPDATE job.job SET frozen_at = NULL WHERE id = :id").param("id", this.job).update();
		GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", "extra.txt", "x\n");
		this.clock.advance(FinalMergeCheckOperation.SHORT_WAIT);
		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(mergeStatus()).isEqualTo("REFUSED");
		assertThat(refusal()).isEqualTo("J9_GUARD");
		assertThat(waitingFor()).isNull();
		assertThat(nextCheckAt()).isNull();
		awaitListeners();
	}

	/**
	 * Story 24.5b: the last read-back commits while the check runs. The check read the grant before that commit, and the
	 * read-back found no wait to clear; the check's own wait, recorded under the lock after the commit, queues it at once.
	 */
	@Test
	void aReadBackThatCommitsWhileTheCheckRunsWakesItAtOnce() throws Exception {
		this.merges.prepare(this.job);
		assertThat(waitingFor()).as("no team grant: queued at once").isNull();
		UUID mentor = teamGrant(this.hung, "MENTOR", "REVOKING");
		Grant grant = grant(mentor);
		long requested = checkRequests();
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger holder = new AtomicInteger();
		CompletableFuture<Void> readBack = CompletableFuture
			.runAsync(() -> this.transactions.executeWithoutResult(status -> {
				this.revocations.revoked(grant);
				holder.set(backend());
				locked.countDown();
				await(release);
			}));
		assertThat(locked.await(15, TimeUnit.SECONDS)).isTrue();
		CompletableFuture<Integer> checking = CompletableFuture.supplyAsync(() -> this.worker.runDue(Lane.GITHUB_LONG));
		awaitBlockedBy(holder.get());
		release.countDown();
		readBack.get(15, TimeUnit.SECONDS);
		checking.get(15, TimeUnit.SECONDS);

		assertThat(waitingFor()).isNull();
		assertThat(checkNextAttempt()).as("the deferral resumes at once").isEqualTo(this.clock.instant());
		assertThat(checkRequests()).isGreaterThan(requested);
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("READY");
		awaitListeners();
	}

	/**
	 * Story 24.5b: while the run is out, the Customer's read of JOB-1 has nothing to queue, so it takes no lock and
	 * never waits on a transaction that holds the Final Merge's row, such as the branch read-back.
	 */
	@Test
	void theCustomersReadDuringTheRunDoesNotWaitOnTheRow() throws Exception {
		check();
		confirm(true).andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("RUNNING");
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		CompletableFuture<Void> writer = CompletableFuture.runAsync(() -> this.transactions.executeWithoutResult(status -> {
			this.jdbc.sql("UPDATE repo.final_merge SET run_status = run_status WHERE job_id = :job")
				.param("job", this.job)
				.update();
			locked.countDown();
			await(release);
		}));
		try {
			assertThat(locked.await(15, TimeUnit.SECONDS)).isTrue();
			RequestPostProcessor customer = as(this.lan, Role.CUSTOMER);
			CompletableFuture<Integer> read = CompletableFuture.supplyAsync(() -> {
				try {
					return this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(customer))
						.andExpect(jsonPath("$.merge.status").value("RUNNING"))
						.andReturn()
						.getResponse()
						.getStatus();
				}
				catch (Exception failed) {
					throw new IllegalStateException(failed);
				}
			});
			assertThat(read.get(10, TimeUnit.SECONDS)).as("answered while the row is held").isEqualTo(200);
		}
		finally {
			release.countDown();
			writer.get(15, TimeUnit.SECONDS);
		}
	}

	/** Story 24.5b: after J10 the closing choice has ended, so a read-back requests nothing (and J10 requests none). */
	@Test
	void aReadBackAfterJ10RequestsNothing() {
		UUID mentor = teamGrant(this.hung, "MENTOR", "REVOKING");
		this.merges.prepare(this.job);
		this.authorizations.endOf(this.job, "CANCELLED");

		this.revocations.revoked(grant(mentor));

		assertThat(grantStatus(mentor)).isEqualTo("REVOKED");
		assertThat(checkOperations()).isZero();
		assertThat(checkRequests()).isZero();
	}

	/** Story 24.5b: a member who leaves an Active Job reads back with no Final Merge to queue: nothing happens. */
	@Test
	void aMidJobRemovalRequestsNothing() {
		this.jdbc.sql("UPDATE job.job SET state = 'ACTIVE', closing_at = NULL WHERE id = :id").param("id", this.job).update();
		UUID crew = teamGrant(crewMember(), "CREW", "REVOKING");

		this.revocations.revoked(grant(crew));

		assertThat(grantStatus(crew)).isEqualTo("REVOKED");
		assertThat(mergeStatus()).isEqualTo("NONE");
		assertThat(checkOperations()).isZero();
	}

	/** Story 23.7 (R5): the Customer's read of the Intermediary lasts until the deletion, so "all revoked" ignores it. */
	@Test
	void theCustomersLiveReadIsNotCountedAmongTheRevokedAccesses() throws Exception {
		this.jdbc.sql("""
				INSERT INTO repo.job_grant (id, job_id, product_id, account_id, role, github_login, repository_github_id,
				    repository_name, crew_change, status, accepted_at, created_at)
				SELECT :id, :job, product_id, :customer, 'CUSTOMER', 'lan', 2, 'x/intermediary', false, 'ACCEPTED', now(), now()
				FROM job.job WHERE id = :job
				""").param("id", UUID.randomUUID()).param("job", this.job).param("customer", this.lan).update();
		check();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.merge.status").value("READY"));
	}

	@Test
	void anUninstalledSourceAppMakesTheCheckWaitForTheCustomerWithNoFallback() throws Exception {
		// The Customer uninstalls the Source App during Closing: they can install it again, so nothing ends.
		Long source = GITHUB.repositoryInstallations.remove((this.owner + "/" + this.name).toLowerCase(java.util.Locale.ROOT));
		assertThat(source).isNotNull();
		GITHUB.mergeInstallations.remove(source);
		check();

		waitsForTheCustomer();
	}

	/** Story 24.5b: once the Customer puts the published file back, the re-check is {@code READY} with no wait. */
	@Test
	void aChangedWorkflowMakesTheCheckWaitForTheCustomerWithNoFallback() throws Exception {
		GITHUB.sourceFiles.put(this.owner + "/" + this.name + ":.github/workflows/vibefix.yml",
				GitHubStub.published(GitHubStub.CUSTOMER_WORKFLOW) + "# changed\n");
		check();

		waitsForTheCustomer();

		GITHUB.sourceFiles.put(this.owner + "/" + this.name + ":.github/workflows/vibefix.yml",
				GitHubStub.published(GitHubStub.CUSTOMER_WORKFLOW));
		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(mergeStatus()).isEqualTo("READY");
		assertThat(waitingFor()).isNull();
		assertThat(nextCheckAt()).isNull();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.merge.status").value("READY"))
			.andExpect(jsonPath("$.merge.wait").doesNotExist());
	}

	@Test
	void aCodeJobClosesOnlyWithItsFinishAndEndsCancelledAfterACancellation() {
		assertThat(jobState()).isEqualTo("CLOSING");
		this.jdbc.sql("""
				INSERT INTO job.cancellation_proposal (id, job_id, scope, reason, proposer, proposer_account_id, status, answer_by,
				    created_at, decided_at)
				VALUES (:id, :job, 'JOB', 'Không cần nữa', 'CUSTOMER', :lan, 'CONFIRMED', now(), now(), now())
				""").param("id", UUID.randomUUID()).param("job", this.job).param("lan", this.lan).update();
		Boolean finished = this.transactions
			.execute(status -> this.completion.finish(this.job, JobCompletion.Finish.UNCONFIRMED, null));
		assertThat(finished).isTrue();
		assertThat(jobState()).isEqualTo("CANCELLED");
	}

	/**
	 * A Source block the Customer can fix: the check waits, the row stays, and nothing is refused. Story 24.5b: the row
	 * says it waits for the Customer and when the check looks again, the card shows both, and the Customer's read every
	 * few seconds leaves the check's next attempt where it was. Once that time has passed, before the worker looks
	 * again, the view shows no wait. The clock is then past the wait.
	 */
	private void waitsForTheCustomer() throws Exception {
		assertThat(mergeStatus()).isEqualTo("CHECKING");
		assertThat(authorizationStatus()).isEqualTo("REQUESTED");
		assertThat(refusal()).isNull();
		assertThat(checkStatus()).isEqualTo("PENDING");
		Instant at = this.clock.instant().plus(FinalMergeCheckOperation.CUSTOMER_WAIT);
		assertThat(waitingFor()).isEqualTo("CUSTOMER");
		assertThat(nextCheckAt()).isEqualTo(at);
		assertThat(checkNextAttempt()).isEqualTo(at);

		this.clock.advance(Duration.ofSeconds(5));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.merge.status").value("CHECKING"))
			.andExpect(jsonPath("$.merge.wait.reason").value("CUSTOMER"))
			.andExpect(jsonPath("$.merge.wait.nextCheckAt").value(at.toString()));

		assertThat(checkNextAttempt()).as("the Customer's read never wakes their own wait").isEqualTo(at);
		assertThat(checkRequests()).isOne();
		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).isZero();

		this.clock.advance(FinalMergeCheckOperation.CUSTOMER_WAIT);
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.merge.status").value("CHECKING"))
			.andExpect(jsonPath("$.merge.wait").doesNotExist());
		assertThat(waitingFor()).as("the row keeps it until the next attempt").isEqualTo("CUSTOMER");
	}

	/** A frozen Job's check, deferred ten minutes for the dispute, which the Customer's reads leave alone. */
	private Instant freezeAndCheck() throws Exception {
		this.jdbc.sql("UPDATE job.job SET frozen_at = :now WHERE id = :id").param("now", Timestamp.from(this.clock.instant()))
			.param("id", this.job).update();

		check();

		Instant at = this.clock.instant().plus(FinalMergeCheckOperation.SHORT_WAIT);
		assertThat(mergeStatus()).isEqualTo("CHECKING");
		assertThat(waitingFor()).isEqualTo("FROZEN");
		assertThat(nextCheckAt()).isEqualTo(at);
		assertThat(checkNextAttempt()).isEqualTo(at);
		this.clock.advance(Duration.ofSeconds(5));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.merge.wait.reason").value("FROZEN"))
			.andExpect(jsonPath("$.merge.wait.nextCheckAt").value(at.toString()));
		assertThat(checkNextAttempt()).as("the Customer's read never wakes a dispute's wait").isEqualTo(at);
		return at;
	}

	// Story 26.8 (R97, R98, FR-38; Spike S7 part C): "Tải mã về máy".

	/**
	 * R97: the Customer asks, the Platform App asks GitHub for the archive of the Intermediary Repository at the commit
	 * the last recorded merge left, with a token narrowed to that repository and Contents read alone, and GitHub's
	 * address is handed back. Nothing is downloaded, no receipt is recorded, the Job does not move, and the request is
	 * audited without the address.
	 */
	@Test
	void theCustomerIsHandedGitHubsAddressOfTheAcceptedCodesArchive() throws Exception {
		// The Intermediary moved on after the recorded merge: the archive is the accepted code, not the branch's head.
		GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", "LATER.md", "after the merge\n", "Later",
				"hung@example.test");
		int before = GITHUB.seen.size();

		download(this.lan, Role.CUSTOMER).andExpect(status().isOk())
			.andExpect(jsonPath("$.url").value(GITHUB.archiveAddress(this.intermediary, this.handed)));

		List<GitHubStub.Seen> asked = List.copyOf(GITHUB.seen).subList(before, GITHUB.seen.size()).stream()
			.filter(request -> request.path().contains("/zipball/")).toList();
		assertThat(asked).hasSize(1);
		assertThat(asked.get(0).method() + " " + asked.get(0).path())
			.isEqualTo("GET /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary + "/zipball/" + this.handed);
		var grant = GITHUB.grantOf(asked.get(0).authorization().substring("Bearer ".length()));
		assertThat(grant.path("repository_ids").toString()).as("narrowed to the Intermediary Repository")
			.isEqualTo("[" + this.intermediaryId + "]");
		assertThat(grant.path("permissions").toString()).as("Contents read, and nothing else")
			.isEqualTo("{\"contents\":\"read\"}");
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.code_receipt WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).as("asking for the address is no receipt").isZero();
		assertThat(jobState()).isEqualTo("CLOSING");
		assertThat(authorizationStatus()).isEqualTo("REQUESTED");
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM audit.audit_entry WHERE action = 'repo.code_download_requested' AND job_id = :job
				""").param("job", this.job).query(Long.class).single()).isOne();
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM audit.audit_entry WHERE job_id = :job AND to_jsonb(audit_entry)::text LIKE '%codeload%'
				""").param("job", this.job).query(Long.class).single()).as("the address is in no audit entry").isZero();
	}

	/** R98: the code stays downloadable after the receipt and after the Job ended, until the repositories are deleted. */
	@Test
	void theDownloadStaysAfterTheReceiptUntilTheRepositoriesAreDeleted() throws Exception {
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.choice.download").value(true));
		receipt(version()).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"))
			.andExpect(jsonPath("$.choice.selfDownload").value(false))
			.andExpect(jsonPath("$.choice.download").value(true));
		assertThat(jobState()).isEqualTo("CLOSED");

		download(this.lan, Role.CUSTOMER).andExpect(status().isOk()).andExpect(jsonPath("$.url").isNotEmpty());

		this.jdbc.sql("UPDATE repo.job_setup SET deleted_at = now() WHERE job_id = :job").param("job", this.job).update();
		download(this.lan, Role.CUSTOMER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("NO_CODE_TO_DOWNLOAD"));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.choice.download").value(false));
	}

	/** The download belongs to Closing and after it, and to a Job that holds accepted code. */
	@Test
	void aRunningJobAndAJobWithNoAcceptedCodeHaveNothingToDownload() throws Exception {
		int before = GITHUB.seen.size();
		this.jdbc.sql("UPDATE job.job SET state = 'ACTIVE', closing_at = NULL WHERE id = :id").param("id", this.job).update();
		download(this.lan, Role.CUSTOMER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("NO_CODE_TO_DOWNLOAD"));

		this.jdbc.sql("UPDATE job.job SET state = 'CLOSING', closing_at = now() WHERE id = :id").param("id", this.job).update();
		this.jdbc.sql("DELETE FROM repo.handover_merge WHERE job_id = :job").param("job", this.job).update();
		download(this.lan, Role.CUSTOMER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("NO_CODE_TO_DOWNLOAD"));

		assertThat(List.copyOf(GITHUB.seen).subList(before, GITHUB.seen.size()).stream()
			.filter(request -> request.path().contains("/zipball/"))).as("GitHub is not asked").isEmpty();
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM audit.audit_entry WHERE action = 'repo.code_download_requested' AND job_id = :job
				""").param("job", this.job).query(Long.class).single()).isZero();
	}

	/** AD-20: the address is the owning Customer's alone. The Mentor finds no command, and reads no such offer. */
	@Test
	void onlyTheCustomerIsHandedTheAddress() throws Exception {
		download(this.hung, Role.MENTOR).andExpect(status().isNotFound());
		UUID other = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		download(other, Role.CUSTOMER).andExpect(status().isNotFound());
		this.mvc.perform(post("/api/v1/jobs/" + this.job + "/code-download").with(csrf()))
			.andExpect(status().isUnauthorized());

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.choice.download").value(false));
	}

	/**
	 * GitHub naming no address is a refusal the Customer can retry, and no request is audited: a refusal, a redirect
	 * with no address, and an address that is neither https nor GitHub's own scheme here.
	 */
	@Test
	void anAnswerThatNamesNoUsableAddressIsRefusedAndNotAudited() throws Exception {
		try {
			GITHUB.archiveRefusal = 502;
			download(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.code").value("GUARD_FAILED"))
				.andExpect(jsonPath("$.reason").value("DOWNLOAD_UNAVAILABLE"))
				.andExpect(jsonPath("$.url").doesNotExist());
			GITHUB.archiveRefusal = null;

			GITHUB.archiveWithoutAddress = true;
			download(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.reason").value("DOWNLOAD_UNAVAILABLE"));
			GITHUB.archiveWithoutAddress = false;

			GITHUB.archiveAddress = "ftp://files.example.test/archive.zip";
			download(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.reason").value("DOWNLOAD_UNAVAILABLE"))
				.andExpect(jsonPath("$.url").doesNotExist());
		}
		finally {
			GITHUB.archiveRefusal = null;
			GITHUB.archiveWithoutAddress = false;
			GITHUB.archiveAddress = null;
		}

		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM audit.audit_entry WHERE action = 'repo.code_download_requested' AND job_id = :job
				""").param("job", this.job).query(Long.class).single()).isZero();
		download(this.lan, Role.CUSTOMER).andExpect(status().isOk());
	}

	/**
	 * Each request spends calls of the Platform App's shared budget on GitHub, so a Job gets ten addresses in ten
	 * minutes. The eleventh is refused with the time to wait, asks GitHub nothing, and the next window starts afresh.
	 */
	@Test
	void aJobIsHandedTenAddressesInTenMinutes() throws Exception {
		for (int request = 0; request < CodeDownloads.PER_JOB; request++) {
			download(this.lan, Role.CUSTOMER).andExpect(status().isOk());
		}
		int before = GITHUB.seen.size();

		download(this.lan, Role.CUSTOMER).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.reason").value("DOWNLOAD_LIMIT"))
			.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().exists("Retry-After"));

		assertThat(List.copyOf(GITHUB.seen).subList(before, GITHUB.seen.size()).stream()
			.filter(request -> request.path().contains("/zipball/"))).as("GitHub is not asked").isEmpty();
		this.clock.advance(CodeDownloads.WINDOW);
		download(this.lan, Role.CUSTOMER).andExpect(status().isOk());
	}

	/** GitHub answers an archive with 302. Another redirect, such as a moved repository's 301, names no archive. */
	@Test
	void aRedirectThatIsNotTheArchivesOwnIsRefused() throws Exception {
		try {
			GITHUB.archiveRedirect = 301;
			download(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.reason").value("DOWNLOAD_UNAVAILABLE"))
				.andExpect(jsonPath("$.url").doesNotExist());
		}
		finally {
			GITHUB.archiveRedirect = 302;
		}
		download(this.lan, Role.CUSTOMER).andExpect(status().isOk());
	}

	/**
	 * First review of Story 26.8: the record of a merge can be lost, and the archive would then be the code from before
	 * that merge. A pull request of the Job's with no recorded merge is read back first; GitHub shows this one merged,
	 * so it is recorded and the archive is taken at the commit it left.
	 */
	@Test
	void theDownloadReadsBackAMergeThatWasNeverRecorded() throws Exception {
		// The fixture's merge, recorded earlier than GitHub says the second one was made.
		this.jdbc.sql("DELETE FROM repo.handover_merge WHERE job_id = :job").param("job", this.job).update();
		this.jdbc.sql("""
				INSERT INTO repo.handover_merge (job_id, pull_number, handover_sha, head_after, merged_at)
				VALUES (:job, 1, :sha, :sha, TIMESTAMPTZ '2026-10-01T00:00:00Z')
				""").param("job", this.job).param("sha", this.handed).update();
		String second = GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", "src/app.js", "console.log(2)\n",
				"Bàn giao Giai đoạn 2", "hung@example.test");
		unrecordedPull(2, second);
		GITHUB.mergedPulls.add(this.intermediary + "#2");

		download(this.lan, Role.CUSTOMER).andExpect(status().isOk())
			.andExpect(jsonPath("$.url").value(GITHUB.archiveAddress(this.intermediary, second)));

		assertThat(this.jdbc.sql("SELECT head_after FROM repo.handover_merge WHERE job_id = :job AND pull_number = 2")
			.param("job", this.job).query(String.class).single()).as("the merge is recorded now").isEqualTo(second);
	}

	/** While GitHub does not say whether a pull request with no record is merged, no address is handed out. */
	@Test
	void noAddressIsHandedOutWhileAnUnrecordedPullRequestCannotBeRead() throws Exception {
		unrecordedPull(2, "c".repeat(40));
		String read = "GET /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary + "/pulls/2";
		GITHUB.unavailable.add(read);
		try {
			download(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.reason").value("DOWNLOAD_UNAVAILABLE"))
				.andExpect(jsonPath("$.url").doesNotExist());
		}
		finally {
			GITHUB.unavailable.remove(read);
		}
		// GitHub answers: the pull request was never merged (a handover that was revised), so the archive is as recorded.
		download(this.lan, Role.CUSTOMER).andExpect(status().isOk())
			.andExpect(jsonPath("$.url").value(GITHUB.archiveAddress(this.intermediary, this.handed)));
	}

	/**
	 * The reviews of Story 26.8: a Job whose only merge was never recorded must not end as holding no code. J8 finds a
	 * pull request nobody read back, so it ends nothing and asks for the read of GitHub. The pull request is merged: it
	 * is recorded, and the closing choice opens with its whole period.
	 */
	@Test
	void aMergeGitHubShowsWithNoRecordOpensTheChoiceInsteadOfEndingTheJobAsNoCode() {
		noRecordAndNoChoice();
		unrecordedPull(1, this.handed);
		GITHUB.mergedPulls.add(this.intermediary + "#1");

		this.transactions.executeWithoutResult(status -> this.receipts.closing(this.job, UUID.randomUUID()));

		assertThat(closingDeadlines()).as("nothing ends the Job before GitHub was read").containsExactly("read-again PENDING");
		assertThat(this.deadlines.runDue()).isZero();
		this.worker.runDue(Lane.GITHUB_SHORT);

		assertThat(jobState()).as("not ended").isEqualTo("CLOSING");
		assertThat(this.jdbc.sql("SELECT handover_sha FROM repo.handover_merge WHERE job_id = :job AND pull_number = 1")
			.param("job", this.job).query(String.class).single()).isEqualTo(this.handed);
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM repo.final_merge_authorization
				WHERE job_id = :job AND status = 'REQUESTED' AND deadline_at IS NOT NULL
				""").param("job", this.job).query(Long.class).single()).isOne();

		// The look a day later finds the choice open and does nothing.
		this.clock.advance(ClosingWithoutChoiceDeadline.READ_AGAIN_AFTER);
		assertThat(this.deadlines.runDue()).isOne();
		assertThat(closingDeadlines()).containsExactly("read-again OBSOLETE");
		assertThat(readBacks()).isOne();
		assertThat(jobState()).isEqualTo("CLOSING");
	}

	/**
	 * The same Job while GitHub does not answer: nothing is concluded and the Job is still Closing, with the read
	 * waiting for its next attempt. Once GitHub shows the pull request unmerged (its handover was revised), that
	 * answer is kept, the Deadline is scheduled, and the Job ends with no code. The Deadline's own run reads nothing.
	 */
	@Test
	void theJobDoesNotEndAsNoCodeOnAGitHubThatDidNotAnswer() {
		noRecordAndNoChoice();
		unrecordedPull(1, this.handed);
		String read = "GET /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary + "/pulls/1";
		GITHUB.unavailable.add(read);
		this.transactions.executeWithoutResult(status -> this.receipts.closing(this.job, UUID.randomUUID()));
		try {
			this.worker.runDue(Lane.GITHUB_SHORT);
		}
		finally {
			GITHUB.unavailable.remove(read);
		}
		assertThat(jobState()).isEqualTo("CLOSING");
		assertThat(closingDeadlines()).as("nothing that ends the Job was scheduled on an answer GitHub did not give")
			.containsExactly("read-again PENDING");
		assertThat(readBackStatus()).as("the read ran, failed, and waits for its next attempt")
			.isEqualTo("PENDING 1 MERGES_NOT_READ_BACK");

		readBackNow();
		this.worker.runDue(Lane.GITHUB_SHORT);

		assertThat(this.jdbc.sql("SELECT unmerged_read_at IS NOT NULL FROM repo.handover_copy WHERE job_id = :job")
			.param("job", this.job).query(Boolean.class).single()).as("GitHub's answer is kept").isTrue();
		assertThat(closingDeadlines()).containsExactly("nothing PENDING", "read-again PENDING");
		int before = GITHUB.seen.size();
		assertThat(this.deadlines.runDue()).isOne();
		assertThat(jobState()).isEqualTo("CLOSED");
		assertThat(List.copyOf(GITHUB.seen).subList(before, GITHUB.seen.size())).as("the Deadline reads nothing of GitHub")
			.isEmpty();
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.handover_merge WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).isZero();
	}

	/**
	 * Second review of Story 26.8: "merged" with no record is not a read. GitHub shows the pull request merged and names
	 * no merge commit, so its merge cannot be recorded: the Job does not end as holding no code, and no archive of the
	 * code from before that merge is handed out.
	 */
	@Test
	void aMergeThatCannotBeRecordedEndsNothingAndHandsOutNoOlderArchive() throws Exception {
		unrecordedPull(2, "c".repeat(40));
		GITHUB.mergedPulls.add(this.intermediary + "#2");
		GITHUB.mergedWithoutCommit.add(this.intermediary + "#2");
		try {
			download(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.reason").value("DOWNLOAD_UNAVAILABLE"))
				.andExpect(jsonPath("$.url").doesNotExist());

			noRecordAndNoChoice();
			this.transactions.executeWithoutResult(status -> this.receipts.closing(this.job, UUID.randomUUID()));
			this.worker.runDue(Lane.GITHUB_SHORT);

			assertThat(jobState()).isEqualTo("CLOSING");
			assertThat(closingDeadlines()).containsExactly("read-again PENDING");
			assertThat(readBackStatus()).isEqualTo("PENDING 1 MERGES_NOT_READ_BACK");
			assertThat(this.jdbc.sql("SELECT count(*) FROM repo.handover_copy WHERE job_id = :job AND unmerged_read_at IS NOT NULL")
				.param("job", this.job).query(Long.class).single()).as("a merged pull request is never kept as unmerged")
				.isZero();
		}
		finally {
			GITHUB.mergedWithoutCommit.remove(this.intermediary + "#2");
		}
	}

	/** A pull request GitHub showed unmerged is asked for once: the next download reads the archive alone. */
	@Test
	void aPullRequestReadUnmergedIsNotReadAgainOnTheNextDownload() throws Exception {
		unrecordedPull(2, "c".repeat(40));
		String pull = "/repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary + "/pulls/2";

		download(this.lan, Role.CUSTOMER).andExpect(status().isOk());
		download(this.lan, Role.CUSTOMER).andExpect(status().isOk());

		assertThat(List.copyOf(GITHUB.seen).stream().filter(request -> request.path().equals(pull))).hasSize(1);
	}

	/**
	 * A Deadline of this kind that was scheduled with no read-back (before Story 26.8, or by hand) ends nothing while a
	 * pull request is unread: it hands the Job to the read of GitHub.
	 */
	@Test
	void aDeadlineThatFindsAnUnreadPullRequestAsksForTheReadBackInsteadOfEndingTheJob() {
		noRecordAndNoChoice();
		unrecordedPull(1, this.handed);
		GITHUB.mergedPulls.add(this.intermediary + "#1");
		this.transactions.executeWithoutResult(status -> this.context.getBean(vn.vibefix.timers.Deadlines.class)
			.schedule(new vn.vibefix.timers.DeadlineRequest(ClosingWithoutChoiceDeadline.KEY, this.job, "nothing", this.job,
					this.clock.instant())));

		assertThat(this.deadlines.runDue()).isOne();

		assertThat(jobState()).isEqualTo("CLOSING");
		assertThat(readBackStatus()).as("asked for, not run yet").isEqualTo("PENDING 0 null");
		assertThat(closingDeadlines()).containsExactly("nothing FIRED", "read-again PENDING");
		this.worker.runDue(Lane.GITHUB_SHORT);
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.handover_merge WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).isOne();
		assertThat(openChoices()).as("the Job is not left with nothing to move it: its choice is open").isOne();
		assertThat(jobState()).isEqualTo("CLOSING");
	}

	/**
	 * Third review of Story 26.8: a read that exhausted its attempts waits for an Administrator's retry, and the Job
	 * must not wait with it. A day after the read was asked for the Job is looked at again: it is still Closing with
	 * an unread pull request, so a new read is asked for, under a key of its own, and this one finds the merge.
	 */
	@Test
	void aReadThatFailedForGoodIsAskedForAgainADayLater() {
		noRecordAndNoChoice();
		unrecordedPull(1, this.handed);
		this.transactions.executeWithoutResult(status -> this.receipts.closing(this.job, UUID.randomUUID()));
		// The first read ran out of attempts while GitHub was away.
		this.jdbc.sql("""
				UPDATE operations.external_operation
				SET status = 'FAILED', attempt_count = 8, error_code = 'MERGES_NOT_READ_BACK', completed_at = :now
				WHERE type = 'repo.closing_read_back' AND payload ->> 'jobId' = :job
				""").param("now", Timestamp.from(this.clock.instant())).param("job", this.job.toString()).update();
		assertThat(this.worker.runDue(Lane.GITHUB_SHORT)).as("a failed read is not run again by itself").isZero();
		assertThat(this.deadlines.runDue()).as("nothing is due before the day is over").isZero();
		assertThat(jobState()).isEqualTo("CLOSING");

		GITHUB.mergedPulls.add(this.intermediary + "#1");
		this.clock.advance(ClosingWithoutChoiceDeadline.READ_AGAIN_AFTER);
		assertThat(this.deadlines.runDue()).isOne();

		assertThat(readBacks()).as("a second read, under the Deadline's own id").isEqualTo(2);
		assertThat(closingDeadlines()).containsExactly("read-again FIRED", "read-again PENDING");
		this.worker.runDue(Lane.GITHUB_SHORT);
		assertThat(openChoices()).isOne();
		assertThat(jobState()).isEqualTo("CLOSING");
	}

	/**
	 * J8 itself, as the transition publishes it, for a Job whose only merge has no record: the listener asks for the
	 * read of GitHub, and the Job gets its closing choice in place of an ending with no code.
	 */
	@Test
	void j8OfAJobWhoseMergeHasNoRecordReadsGitHubAndOpensTheChoice() {
		noRecordAndNoChoice();
		unrecordedPull(1, this.handed);
		GITHUB.mergedPulls.add(this.intermediary + "#1");

		this.transactions.executeWithoutResult(status -> this.context.publishEvent(new vn.vibefix.job.JobTransitioned(
				UUID.randomUUID(), UUID.randomUUID(), this.job, "J8", "USER", "ACTIVE", "CLOSING", 8, 1, Map.of())));
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).until(() -> readBacks() == 1);

		assertThat(closingDeadlines()).containsExactly("read-again PENDING");
		this.worker.runDue(Lane.GITHUB_SHORT);
		assertThat(openChoices()).isOne();
		assertThat(jobState()).isEqualTo("CLOSING");
		assertThat(closingDeadlines()).as("nothing that ends the Job with no code").containsExactly("read-again PENDING");
	}

	/** The Job's open closing choices that have their deadline. */
	private long openChoices() {
		return this.jdbc.sql("""
				SELECT count(*) FROM repo.final_merge_authorization
				WHERE job_id = :job AND status = 'REQUESTED' AND deadline_at IS NOT NULL
				""").param("job", this.job).query(Long.class).single();
	}

	/** How many reads of GitHub were asked for the Job's ending. */
	private long readBacks() {
		return this.jdbc.sql("""
				SELECT count(*) FROM operations.external_operation
				WHERE type = 'repo.closing_read_back' AND payload ->> 'jobId' = :job
				""").param("job", this.job.toString()).query(Long.class).single();
	}

	/**
	 * The Final Merge's check reads back too: J9's guard compares the Intermediary's head with the last recorded merge,
	 * and a merge whose record was lost would refuse it for good.
	 */
	@Test
	void theFinalMergesCheckReadsBackAMergeThatWasNeverRecorded() throws Exception {
		this.jdbc.sql("DELETE FROM repo.handover_merge WHERE job_id = :job").param("job", this.job).update();
		unrecordedPull(1, this.handed);
		GITHUB.mergedPulls.add(this.intermediary + "#1");

		check();

		assertThat(mergeStatus()).as("not refused by J9's guard").isEqualTo("READY");
		assertThat(this.jdbc.sql("SELECT head_after FROM repo.handover_merge WHERE job_id = :job AND pull_number = 1")
			.param("job", this.job).query(String.class).single()).isEqualTo(this.handed);
	}

	/** The Job's Deadlines of the kind that ends a Closing Job with no closing choice, as {@code generation status}. */
	private List<String> closingDeadlines() {
		return this.jdbc.sql("""
				SELECT generation || ' ' || status FROM timers.deadline WHERE kind = 'repo.closing_without_choice' AND job_id = :job
				ORDER BY generation, status
				""").param("job", this.job).query(String.class).list();
	}

	/** The Job's one read-back operation, as {@code status attempts error}. */
	private String readBackStatus() {
		return this.jdbc.sql("""
				SELECT status || ' ' || attempt_count || ' ' || COALESCE(error_code, 'null') FROM operations.external_operation
				WHERE type = 'repo.closing_read_back' AND payload ->> 'jobId' = :job
				""").param("job", this.job.toString()).query(String.class).single();
	}

	/** The Job's read-back operation is due now, as its next attempt would be after the wait. */
	private void readBackNow() {
		this.jdbc.sql("""
				UPDATE operations.external_operation SET next_attempt_at = :now
				WHERE type = 'repo.closing_read_back' AND status = 'PENDING' AND payload ->> 'jobId' = :job
				""").param("now", Timestamp.from(this.clock.instant())).param("job", this.job.toString()).update();
	}

	/** The fixture's Job with its merge unrecorded and no closing choice, as J8 finds a Job whose record was lost. */
	private void noRecordAndNoChoice() {
		this.authorizations.endOf(this.job, "PROPOSAL_ENDED");
		this.jdbc.sql("DELETE FROM repo.final_merge_authorization WHERE job_id = :job").param("job", this.job).update();
		this.jdbc.sql("DELETE FROM repo.handover_merge WHERE job_id = :job").param("job", this.job).update();
	}

	/** A handover's pull request that {@code repo} opened in the Intermediary Repository, with no merge recorded. */
	private void unrecordedPull(int number, String commit) {
		UUID submission = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO repo.handover_copy (operation_key, submission_id, job_id, from_sha, handover_commit, pull_title,
				    pull_body, status, pull_number, requested_at, finished_at)
				VALUES (:key, :submission, :job, :from, :commit, 'Bàn giao', 'Nội dung', 'DONE', :number, now(), now())
				""").param("key", "repo.handover_copy:" + submission).param("submission", submission).param("job", this.job)
			.param("from", "1f".repeat(20)).param("commit", commit).param("number", number).update();
	}

	private ResultActions download(UUID account, Role role) throws Exception {
		return this.mvc.perform(post("/api/v1/jobs/" + this.job + "/code-download").with(as(account, role)).with(csrf()));
	}

	/** The Customer opens JOB-1, which starts the check, and the check runs. */
	private void check() throws Exception {
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk());
		assertThat(mergeStatus()).as("opening JOB-1 in Closing starts the check").isEqualTo("CHECKING");
		this.worker.runDue(Lane.GITHUB_LONG);
	}

	/** What the run on the Customer's Actions leaves behind, since the stub runs no workflow; then the read-back. */
	private void runPushesTheBranch() throws Exception {
		GITHUB.pushCommit(GitHubStub.ORGANIZATION, this.intermediary, this.handed, this.owner, this.name,
				"vibefix/final-" + this.job);
		GITHUB.completeRun(runId(), "success");
		runCompleted();
	}

	/**
	 * Story 24.5a: the Source App delivers the run's {@code workflow_run} as the stub shows it now, signed with its
	 * secret, for the installation the correlation records, at {@code POST /webhooks}.
	 */
	private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder delivery() {
		long installation = this.jdbc.sql("SELECT source_installation_id FROM github.exchange_correlation WHERE id = :id")
			.param("id", correlation())
			.query(Long.class)
			.single();
		return ActionsExchangeSupport.workflowRun(GITHUB, runId(), GitHubStub.SOURCE_APP, installation, SOURCE_SECRET);
	}

	/** The run's completion delivered, which wakes the Final Merge, and its next attempt. */
	private void runCompleted() throws Exception {
		this.mvc.perform(delivery()).andExpect(status().isAccepted());
		awaitListeners();
		this.worker.runDue(Lane.GITHUB_LONG);
	}

	private java.time.Instant dispatchedAt() {
		return this.jdbc.sql("SELECT dispatched_at FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(Timestamp.class).single().toInstant();
	}

	private java.time.Instant nextAttempt() {
		return this.jdbc.sql("SELECT next_attempt_at FROM operations.external_operation WHERE type = 'repo.final_merge'")
			.query(Timestamp.class).single().toInstant();
	}

	/** The status of the {@value ActionsRunWakes#KEY} Deadline of {@code correlation}, its only one. */
	private String timeout(UUID correlation) {
		return this.jdbc.sql("SELECT status FROM timers.deadline WHERE kind = :kind AND subject_id = :id")
			.param("kind", ActionsRunWakes.KEY)
			.param("id", correlation)
			.query(String.class)
			.single();
	}

	/** Every listener of what the worker published has run, so anything one would start is already started. */
	private void awaitListeners() {
		org.awaitility.Awaitility.await()
			.atMost(Duration.ofSeconds(15))
			.until(() -> this.jdbc.sql("SELECT count(*) FROM platform.event_publication WHERE completion_date IS NULL")
				.query(Long.class)
				.single() == 0);
	}

	private ResultActions confirm(boolean agreed) throws Exception {
		return this.mvc.perform(post("/api/v1/jobs/" + this.job + "/final-merge/confirm").with(as(this.lan, Role.CUSTOMER))
			.with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"agreed\":" + agreed + "}"));
	}

	/** "Tôi đã tự tải / clone từ GitHub" on the version the Customer loaded (Story 23.10a). */
	private ResultActions receipt(long version) throws Exception {
		return this.mvc.perform(post("/api/v1/jobs/" + this.job + "/code-receipt").with(as(this.lan, Role.CUSTOMER))
			.with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"confirmed\":true,\"version\":" + version + "}"));
	}

	/** The runs the stub holds for the Customer's own repository. */
	private List<Long> sourceRuns() {
		String full = this.owner + "/" + this.name;
		synchronized (GITHUB.runs) {
			return GITHUB.runs.entrySet()
				.stream()
				.filter(run -> full.equals(run.getValue().get("repository_full_name")))
				.map(Map.Entry::getKey)
				.toList();
		}
	}

	private UUID correlation() {
		return this.jdbc.sql("SELECT correlation_id FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(UUID.class).single();
	}

	private String runStatus() {
		return this.jdbc.sql("SELECT run_status FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(String.class).single();
	}

	private String runConclusion() {
		return this.jdbc.sql("SELECT run_conclusion FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(String.class).single();
	}

	/** The run's own {@code POST /github/actions/exchange}, as GitHub Actions makes it (Story 23.4). */
	private ResultActions exchange() throws Exception {
		return exchange(correlation(), runId());
	}

	private ResultActions exchange(UUID correlation, long run) throws Exception {
		return this.mvc.perform(ActionsExchangeSupport.exchange(
				ActionsExchangeSupport.idToken(GITHUB, this.clock.instant(), run, this.repository), correlation));
	}

	private long runId() {
		Long id = this.runs.correlation(correlation()).orElseThrow().runId();
		assertThat(id).as("the run was found").isNotNull();
		return id;
	}

	/** The J7 commit: the Intermediary's default branch before the handover merge. */
	private String firstCommit() {
		return this.jdbc.sql("SELECT approved_sha FROM repo.job_setup WHERE job_id = :job").param("job", this.job)
			.query(String.class).single();
	}

	private boolean released() {
		return this.jdbc.sql("SELECT busy_operation_key IS NULL FROM job.job WHERE id = :id").param("id", this.job)
			.query(Boolean.class).single();
	}

	private String mergeStatus() {
		return this.jdbc.sql("SELECT status FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(String.class).optional().orElse("NONE");
	}

	private @Nullable String refusal() {
		return this.jdbc.sql("SELECT refusal FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(String.class).optional().orElse(null);
	}

	private String authorizationStatus() {
		return this.jdbc.sql("SELECT status FROM repo.final_merge_authorization WHERE job_id = :job").param("job", this.job)
			.query(String.class).single();
	}

	private @Nullable String endReason() {
		return this.jdbc.sql("SELECT end_reason FROM repo.final_merge_authorization WHERE job_id = :job")
			.param("job", this.job).query(String.class).optional().orElse(null);
	}

	private String jobState() {
		return this.jdbc.sql("SELECT state FROM job.job WHERE id = :id").param("id", this.job).query(String.class).single();
	}

	private long version() {
		return this.jdbc.sql("SELECT version FROM job.job WHERE id = :id").param("id", this.job).query(Long.class).single();
	}

	private long openTodos() {
		return this.jdbc.sql("""
				SELECT count(*) FROM notification.todo WHERE todo_key = 'repo.receive_code' AND account_id = :id
				    AND closed_at IS NULL
				""").param("id", this.lan).query(Long.class).single();
	}

	private RequestPostProcessor as(UUID account, Role role) {
		return IdentityTestSupport.signedIn(this.sessions, account, role, this.clock.instant());
	}

	/** A Mentor's or Crew member's grant on the Working Repository, in {@code status} (Story 24.5b). */
	private UUID teamGrant(UUID account, String role, String status) {
		UUID id = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO repo.job_grant (id, job_id, product_id, account_id, role, github_login, repository_github_id,
				    repository_name, crew_change, status, revoked_at, created_at)
				SELECT :id, :job, product_id, :account, :role, :login, :repository, :name, false, :status,
				    CASE WHEN :status = 'REVOKED' THEN now() END, now()
				FROM job.job WHERE id = :job
				""")
			.param("id", id)
			.param("job", this.job)
			.param("account", account)
			.param("role", role)
			.param("login", "thanh-vien-" + IDS.incrementAndGet())
			.param("repository", this.workingId)
			.param("name", this.working)
			.param("status", status)
			.update();
		return id;
	}

	/** A Crew member of the Job, whose row was activated, so the revocation's notice reaches them (AD-41). */
	private UUID crewMember() {
		UUID member = IdentityTestSupport.insertAccount(this.jdbc, Role.STUDENT, null);
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :member, 'ACTIVE', :now, :now, :now)
				""").param("id", UUID.randomUUID()).param("job", this.job).param("member", member).param("now", now).update();
		return member;
	}

	private Grant grant(UUID id) {
		return this.grants.find(id).orElseThrow();
	}

	private String grantStatus(UUID id) {
		return this.jdbc.sql("SELECT status FROM repo.job_grant WHERE id = :id").param("id", id).query(String.class).single();
	}

	private @Nullable String waitingFor() {
		return this.jdbc.sql("SELECT waiting_for FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(String.class).optional().orElse(null);
	}

	private @Nullable Instant nextCheckAt() {
		return this.jdbc.sql("SELECT next_check_at FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(Timestamp.class).optional().map(Timestamp::toInstant).orElse(null);
	}

	/** The check's operations: one at most, since its key is the closing choice's row. */
	private long checkOperations() {
		return this.jdbc.sql("SELECT count(*) FROM operations.external_operation WHERE type = 'repo.final_merge_check'")
			.query(Long.class).single();
	}

	private String checkStatus() {
		return this.jdbc.sql("SELECT status FROM operations.external_operation WHERE type = 'repo.final_merge_check'")
			.query(String.class).single();
	}

	private Instant checkNextAttempt() {
		return this.jdbc.sql("SELECT next_attempt_at FROM operations.external_operation WHERE type = 'repo.final_merge_check'")
			.query(Timestamp.class).single().toInstant();
	}

	/** How many times the check was requested, as the audit records each request. */
	private long checkRequests() {
		return this.jdbc.sql("""
				SELECT count(*) FROM audit.audit_entry WHERE action = 'repo.final_merge_check_requested' AND job_id = :job
				""").param("job", this.job).query(Long.class).single();
	}

	/** The database session of the caller's transaction. */
	private int backend() {
		return this.jdbc.sql("SELECT pg_backend_pid()").query(Integer.class).single();
	}

	/** Some other session waits for a lock that {@code holder}'s transaction holds. */
	private void awaitBlockedBy(int holder) {
		org.awaitility.Awaitility.await()
			.atMost(Duration.ofSeconds(15))
			.until(() -> this.jdbc.sql("SELECT count(*) FROM pg_locks WHERE NOT granted AND :holder = ANY(pg_blocking_pids(pid))")
				.param("holder", holder)
				.query(Long.class)
				.single() > 0);
	}

	private static void await(CountDownLatch latch) {
		try {
			assertThat(latch.await(15, TimeUnit.SECONDS)).isTrue();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

}
