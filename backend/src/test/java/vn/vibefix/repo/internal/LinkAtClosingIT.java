package vn.vibefix.repo.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import vn.vibefix.github.PlatformRepositories;
import vn.vibefix.github.SourcePushed;
import vn.vibefix.github.internal.ActionsExchangeSupport;
import vn.vibefix.github.internal.GitHubStub;
import vn.vibefix.github.internal.TestKeys;
import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.operations.Lane;
import vn.vibefix.operations.OperationPolicy;
import vn.vibefix.operations.internal.OperationWorker;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestProducts;

/**
 * Story 26.8 Tier 2 (R95, R96, AD-49, AD-11): a Job that started from the platform's own commit, with no linked
 * repository, links one while its closing choice is open, and the Final Merge pushes the accepted code there as a
 * branch that shares no history with the repository.
 */
class LinkAtClosingIT extends IntegrationTest {

	private static final Path DIRECTORY;

	private static final GitHubStub GITHUB;

	private static final AtomicLong IDS = new AtomicLong(880000);

	private static final byte[] SOURCE_SECRET;

	private static final String WORKFLOW = ".github/workflows/vibefix.yml";

	/** The version of the three statements the link step asks for. */
	private static final String NOTICE = "2.1";

	static {
		try {
			DIRECTORY = Files.createTempDirectory("link-at-closing-it-");
			GITHUB = new GitHubStub(Files.createDirectories(DIRECTORY.resolve("git")));
			SOURCE_SECRET = ActionsExchangeSupport.webhookSecret(DIRECTORY.resolve("source-webhook-secret"));
			GITHUB.runner("vibefix-runner");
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
	private ActionsRuns runs;

	@Autowired
	private CodeReceipts receipts;

	@Autowired
	private SourceDrift drift;

	@Autowired
	private FinalMerges merges;

	@Autowired
	private vn.vibefix.timers.internal.DeadlinePoller deadlines;

	private UUID lan;

	private UUID hung;

	private UUID job;

	private UUID product;

	/** The Customer's own repository, which nothing links yet. */
	private String owner;

	private String name;

	private long repository;

	private long ownerId;

	private long installation;

	private String intermediary;

	private long intermediaryId;

	/** The platform's own commit both repositories started from. */
	private String seed;

	/** The one accepted handover's commit, the Intermediary's head. */
	private String handed;

	@DynamicPropertySource
	static void github(DynamicPropertyRegistry registry) {
		registry.add("vibefix.github.api-url", () -> GITHUB.apiUrl().toString());
		registry.add("vibefix.github.git-url", () -> GITHUB.gitUrl().toString());
		registry.add("vibefix.github.platform-app.id", () -> "123456");
		registry.add("vibefix.github.platform-app.installation-id", () -> String.valueOf(GitHubStub.INSTALLATION));
		registry.add("vibefix.github.platform-app.key-file", () -> DIRECTORY.resolve("app-key").toString());
		registry.add("vibefix.github.runner-repository", () -> "vibefix-runner");
		registry.add("vibefix.github.source-app.id", () -> "2222");
		registry.add("vibefix.github.source-app.key-file", () -> DIRECTORY.resolve("app-key").toString());
		registry.add("vibefix.github.source-app.webhook-secret-file",
				() -> DIRECTORY.resolve("source-webhook-secret").toString());
		registry.add("vibefix.github.exchange.public-url", () -> "https://exchange.example.test");
		registry.add("vibefix.github.exchange.issuer", () -> GITHUB.apiUrl().toString());
	}

	@AfterAll
	static void stop() {
		GITHUB.close();
	}

	@BeforeEach
	void aClosingJobThatStartedWithNoLinkAndHoldsAcceptedCode() throws Exception {
		GITHUB.unavailable.clear();
		GITHUB.seen.clear();
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.hung = IdentityTestSupport.insertAccount(this.jdbc, Role.MENTOR, null);
		long id = IDS.incrementAndGet();
		this.ownerId = githubUserId(this.lan);

		// Both platform repositories from one commit of the platform's own (R87), then one accepted handover.
		this.intermediary = "job-" + id + "-intermediary";
		this.intermediaryId = GITHUB.seededRepository(this.intermediary);
		this.seed = GITHUB.head(GitHubStub.ORGANIZATION, this.intermediary, "main");
		long workingId = GITHUB.platformRepository("job-" + id + "-working", GitHubStub.ORGANIZATION, this.intermediary);
		this.handed = GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", "package.json",
				"{\"name\":\"quan-may\"}\n", "Bàn giao Giai đoạn 1", "hung@example.test");

		this.product = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, source_status, created_at)
				VALUES (:id, :owner, 'Sổ đặt bàn Quán Mây', 'Đặt bàn.', ARRAY['LOVABLE'], NULL, now())
				""").param("id", this.product).param("owner", this.lan).update();
		this.job = job(this.product, "CLOSING", null);
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO repo.job_setup (id, job_id, product_id, status, seeded, default_branch, head_sha, head_read_at,
				    approved_sha, intermediary_github_id, intermediary_name, working_github_id, working_name,
				    intermediary_at, working_at, copied_at, started_at, finished_at)
				VALUES (:id, :job, :product, 'DONE', TRUE, 'main', :sha, :now, :sha, :intermediaryId, :intermediary,
				    :workingId, :working, :now, :now, :now, :now, :now)
				""").param("id", UUID.randomUUID()).param("job", this.job).param("product", this.product)
			.param("sha", this.seed).param("intermediaryId", this.intermediaryId)
			.param("intermediary", GitHubStub.ORGANIZATION + "/" + this.intermediary).param("workingId", workingId)
			.param("working", GitHubStub.ORGANIZATION + "/job-" + id + "-working").param("now", now).update();
		merged(1, this.handed);

		// The Customer's own repository, with the Source App on it and the published vibefix.yml: ready to be linked.
		this.owner = "quan-may-" + id;
		this.name = "nhan-ma";
		this.repository = id;
		this.installation = ready(this.owner, this.name, this.repository);

		// J8: the closing choice gets its deadline, with no repository.
		this.transactions.executeWithoutResult(status -> this.receipts.closing(this.job, UUID.randomUUID()));
	}

	/**
	 * The whole path (R95, R96): the choice offers the link; the link gives the choice its repository and starts the
	 * check; the check does not count the Customer's own workflow files against the code; the run pushes a branch
	 * that shares no history with the repository, so no compare link is given, the notice names the repository, and
	 * the download stays.
	 */
	@Test
	void theCustomerLinksARepositoryAtTheClosingChoiceAndTheRunPushesASeparateBranch() throws Exception {
		view(this.lan, Role.CUSTOMER).andExpect(status().isOk())
			.andExpect(jsonPath("$.repository").value(""))
			.andExpect(jsonPath("$.linkedAtClosing").value(false))
			.andExpect(jsonPath("$.choice.link").value(true))
			.andExpect(jsonPath("$.choice.linkRefusal").doesNotExist())
			.andExpect(jsonPath("$.choice.finalMerge").value(false))
			.andExpect(jsonPath("$.choice.selfDownload").value(true))
			.andExpect(jsonPath("$.merge").doesNotExist());
		// J8 asked for the accepted code's workflow history at once.
		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).isOne();
		assertThat(histories()).containsExactly("1 {}");
		long before = version();

		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk())
			.andExpect(jsonPath("$.productId").value(this.product.toString()))
			.andExpect(jsonPath("$.repositoryFullName").value(full()));

		assertThat(this.jdbc.sql("SELECT repository_github_id FROM product.product WHERE id = :id").param("id", this.product)
			.query(Long.class).single()).isEqualTo(this.repository);
		assertThat(choice()).as("the choice has its repository").isEqualTo("REQUESTED " + this.repository + " " + full());
		assertThat(mergeStatus()).as("the check of the code starts with the link").isEqualTo("CHECKING");
		assertThat(version()).as("a page loaded before the link is stale").isEqualTo(before + 1);
		assertThat(audits("repo.final_merge_repository_bound")).isOne();
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM platform.event_publication WHERE event_type LIKE '%JobRepositoryLinkChanged'
				""").query(Long.class).single()).as("nobody is told of a changed link").isZero();
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.repository").value(full()))
			.andExpect(jsonPath("$.linkedAtClosing").value(true))
			.andExpect(jsonPath("$.choice.link").value(false))
			.andExpect(jsonPath("$.choice.finalMerge").value(true))
			.andExpect(jsonPath("$.choice.selfDownload").value(true))
			.andExpect(jsonPath("$.merge.status").value("CHECKING"));
		// Linked once: nothing is replaced or removed at the closing choice.
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("REPOSITORY_LINK_FIXED"));
		unlink(this.lan, Role.CUSTOMER).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("REPOSITORY_LINK_FIXED"));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/setup").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.sourceFullName").doesNotExist());

		this.worker.runDue(Lane.GITHUB_LONG);

		// The Customer's repository holds ci.yml and vibefix.yml, the accepted code neither: that is no refusal here.
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.merge.status").value("READY"))
			.andExpect(jsonPath("$.merge.workflows").isEmpty())
			.andExpect(jsonPath("$.merge.sensitive[0].path").value("package.json"))
			.andExpect(jsonPath("$.merge.sensitiveTruncated").value(false));
		confirm().andExpect(status().isAccepted()).andExpect(jsonPath("$.merge.status").value("CONFIRMED"));
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("RUNNING");
		assertThat(this.runs.correlation(correlation()).orElseThrow().repositoryId())
			.as("the run is in the repository linked at the end").isEqualTo(this.repository);

		runPushesTheBranch();

		assertThat(mergeStatus()).isEqualTo("DONE");
		assertThat(jobState()).isEqualTo("CLOSED");
		assertThat(GITHUB.head(this.owner, this.name, "vibefix/final-" + this.job)).isEqualTo(this.handed);
		assertThat(notices("repo.final_branch_copied")).as("the Customer and the Mentor, with the repository's name")
			.isEqualTo(2);
		assertThat(notices("repo.final_branch_ready")).as("no notice sends anybody to a compare page").isZero();
		assertThat(this.jdbc.sql("""
				SELECT params ->> 'repo' FROM notification.notification WHERE type = 'repo.final_branch_copied'
				    AND account_id = :lan
				""").param("lan", this.lan).query(String.class).single()).isEqualTo(full());
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.outcome").value("MERGED"))
			.andExpect(jsonPath("$.linkedAtClosing").value(true))
			.andExpect(jsonPath("$.merge.status").value("DONE"))
			.andExpect(jsonPath("$.merge.branchUrl")
				.value("https://github.com/" + full() + "/tree/vibefix/final-" + this.job))
			.andExpect(jsonPath("$.merge.compareUrl").doesNotExist())
			.andExpect(jsonPath("$.choice.download").value(true));
		view(this.hung, Role.MENTOR).andExpect(jsonPath("$.outcome").value("MERGED"))
			.andExpect(jsonPath("$.linkedAtClosing").value(false))
			.andExpect(jsonPath("$.merge").doesNotExist());
	}

	/** The window is the Customer's alone, after the GitHub gate, and only while the choice is open with no repository. */
	@Test
	void onlyTheJobsCustomerLinksAndOnlyWhileTheChoiceIsOpenWithNoRepository() throws Exception {
		UUID member = crewMember();
		UUID stranger = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		for (Map.Entry<UUID, Role> caller : Map.of(this.hung, Role.MENTOR, member, Role.STUDENT, stranger, Role.CUSTOMER)
			.entrySet()) {
			link(caller.getKey(), caller.getValue(), this.job).andExpect(status().isNotFound());
			unlink(caller.getKey(), caller.getValue()).andExpect(status().isNotFound());
		}
		// Nothing is removed at the closing choice.
		unlink(this.lan, Role.CUSTOMER).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("REPOSITORY_LINK_FIXED"));

		// J8's listener has not given the choice its deadline yet: the window is not open.
		Timestamp deadline = this.jdbc.sql("SELECT deadline_at FROM repo.final_merge_authorization WHERE job_id = :job")
			.param("job", this.job).query(Timestamp.class).single();
		this.jdbc.sql("UPDATE repo.final_merge_authorization SET deadline_at = NULL WHERE job_id = :job")
			.param("job", this.job).update();
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.choice.link").value(false));
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("REPOSITORY_LINK_FIXED"));
		this.jdbc.sql("UPDATE repo.final_merge_authorization SET deadline_at = :at WHERE job_id = :job").param("at", deadline)
			.param("job", this.job).update();

		// A stored deadline that passed while a Dispute held the Deadline back does not close the window: the row does.
		this.jdbc.sql("UPDATE repo.final_merge_authorization SET deadline_at = :at WHERE job_id = :job")
			.param("at", Timestamp.from(this.clock.instant().minusSeconds(60))).param("job", this.job).update();
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.choice.link").value(true));

		IdentityTestSupport.unlinkGitHub(this.jdbc, this.lan);
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.reason").value("GITHUB_NOT_LINKED"));
		assertThat(linked()).as("nothing was linked").isFalse();
		assertThat(choice()).isEqualTo("REQUESTED null null");
	}

	/** Once the Customer said they have the code, or the Job is no longer Closing, there is no choice to link for. */
	@Test
	void aChoiceThatIsSpentOrAJobThatIsNotClosingLinksNothing() throws Exception {
		UUID active = job(productOf(this.lan), "ACTIVE", null);
		// The link is fixed while the Job runs.
		link(this.lan, Role.CUSTOMER, active).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("REPOSITORY_LINK_FIXED"));

		receipt(version()).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"));
		assertThat(jobState()).isEqualTo("CLOSED");
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.choice.link").value(false));
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("REPOSITORY_LINK_FIXED"));
		assertThat(linked()).isFalse();
	}

	/**
	 * R96: a workflow file added and removed again is gone from the code and still in its history, which the run would
	 * push whole and refuse. The choice says so as soon as the history is read, and the link is refused before any
	 * repository is checked.
	 */
	@Test
	void codeWhoseHistoryHeldAWorkflowFileLinksNoRepository() throws Exception {
		GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", ".github/workflows/ci.yml", "on: push\n",
				"Thêm CI", "hung@example.test");
		String removed = GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", Map.of(),
				List.of(".github/workflows/ci.yml"), "Bỏ CI", "hung@example.test");
		merged(2, removed);
		assertThat(GITHUB.hasFile(GitHubStub.ORGANIZATION, this.intermediary, "main", ".github/workflows/ci.yml"))
			.as("the accepted code itself holds no workflow file").isFalse();

		// Not read yet: the link is offered, and the link itself reads what is missing.
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.choice.link").value(true))
			.andExpect(jsonPath("$.choice.linkRefusal").doesNotExist());
		GITHUB.seen.clear();
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.code").value("GUARD_FAILED"))
			.andExpect(jsonPath("$.reason").value("WORKFLOW_FILES_CHANGED"));

		assertThat(histories()).containsExactly("1 {}", "2 {.github/workflows/ci.yml}");
		assertThat(GITHUB.seen).as("no repository of the Customer's was checked").noneMatch(request -> request.path()
			.contains(full()));
		assertThat(linked()).isFalse();
		assertThat(choice()).isEqualTo("REQUESTED null null");
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.choice.link").value(false))
			.andExpect(jsonPath("$.choice.linkRefusal").value("WORKFLOW_FILES_CHANGED"))
			.andExpect(jsonPath("$.choice.selfDownload").value(true))
			.andExpect(jsonPath("$.choice.download").value(true));
		view(this.hung, Role.MENTOR).andExpect(jsonPath("$.choice.linkRefusal").doesNotExist());
		// The read J8 asked for finds every handover read already.
		GITHUB.seen.clear();
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(GITHUB.seen).noneMatch(request -> request.path().endsWith("/commits"));
	}

	/** GitHub not answering about the history links nothing: the answer is never guessed. */
	@Test
	void gitHubNotAnsweringAboutTheHistoryLinksNothing() throws Exception {
		GITHUB.unavailable.add("GET /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary + "/commits");

		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("GITHUB_UNAVAILABLE"));

		assertThat(linked()).isFalse();
		assertThat(histories()).containsExactly("1 null");
		GITHUB.unavailable.clear();
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
	}

	/**
	 * A workflow file added and removed again inside a branch that was merged is found too. GitHub's listing from the
	 * tip follows the other parent of that merge and names nothing, so every parent of every merge is asked.
	 */
	@Test
	void aWorkflowFileAddedAndRemovedInsideAMergedBranchIsFound() throws Exception {
		GITHUB.mergedBranch(GitHubStub.ORGANIZATION, this.intermediary, "main",
				Map.of("src/dat-ban.txt", "đặt bàn\n", ".github/workflows/ci.yml", "on: push\n"),
				List.of(".github/workflows/ci.yml"), "hung@example.test");
		// It lies below another merge and a later commit: the walk goes through every merge, not the newest alone.
		GITHUB.mergedBranch(GitHubStub.ORGANIZATION, this.intermediary, "main", Map.of("src/thuc-don.txt", "thực đơn\n"),
				List.of(), "hung@example.test");
		String tip = GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", "src/gio-mo-cua.txt", "9h\n",
				"Bàn giao Giai đoạn 2", "hung@example.test");
		merged(2, tip);
		assertThat(GITHUB.hasFile(GitHubStub.ORGANIZATION, this.intermediary, "main", ".github/workflows/ci.yml"))
			.as("the accepted code itself holds no workflow file").isFalse();
		assertThat(GITHUB.hasFile(GitHubStub.ORGANIZATION, this.intermediary, "main", "src/dat-ban.txt")).isTrue();
		GITHUB.seen.clear();

		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).isOne();

		assertThat(histories()).containsExactly("1 {}", "2 {.github/workflows/ci.yml}");
		// One listing of the path from each tip is all the earlier read made; the merge's parents were asked as well.
		assertThat(GITHUB.seen.stream().filter(request -> request.path().endsWith("/" + this.intermediary + "/commits")).count())
			.as("the listing from the tip named nothing, so the history was walked").isGreaterThan(3);
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.choice.link").value(false))
			.andExpect(jsonPath("$.choice.linkRefusal").value("WORKFLOW_FILES_CHANGED"));
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("WORKFLOW_FILES_CHANGED"));
	}

	/**
	 * A later handover's history holds the earlier ones: each merge's parents are asked once for all the handovers of
	 * a Job, not once for each handover above them.
	 */
	@Test
	void aMergeBelowTwoHandoversIsAskedForItsParentsOnce() throws Exception {
		GITHUB.mergedBranch(GitHubStub.ORGANIZATION, this.intermediary, "main", Map.of("src/dat-ban.txt", "đặt bàn\n"),
				List.of(), "hung@example.test");
		merged(2, GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", "src/gio-mo-cua.txt", "9h\n",
				"Bàn giao Giai đoạn 2", "hung@example.test"));
		GITHUB.mergedBranch(GitHubStub.ORGANIZATION, this.intermediary, "main", Map.of("src/thuc-don.txt", "thực đơn\n"),
				List.of(), "hung@example.test");
		merged(3, GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", "src/ban-do.txt", "tầng 2\n",
				"Bàn giao Giai đoạn 3", "hung@example.test"));
		GITHUB.seen.clear();

		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).isOne();

		assertThat(histories()).containsExactly("1 {}", "2 {}", "3 {}");
		// Each handover: the listing from its tip, then its history. The first merge's parents are the first handover's
		// tip, already asked, and its branch; the second merge's are the second handover's tip, already asked, and its
		// branch; the third handover meets the first merge again and asks nothing for it. 2 + 3 + 3 requests, where
		// asking each handover alone would make 2 + 4 + 6.
		assertThat(GITHUB.seen.stream().filter(request -> request.path().endsWith("/" + this.intermediary + "/commits")).count())
			.isEqualTo(8);
	}

	/** A workflow file on record for one handover decides it, whatever GitHub answers for another. */
	@Test
	void aWorkflowFileOnRecordRefusesTheLinkWhileAnotherHandoverIsUnread() throws Exception {
		this.jdbc.sql("UPDATE repo.handover_merge SET workflow_history = ARRAY['.github/workflows/ci.yml'] WHERE job_id = :job")
			.param("job", this.job).update();
		String later = GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", "ghi-chu.md", "ghi chú\n",
				"Bàn giao Giai đoạn 2", "hung@example.test");
		merged(2, later);
		GITHUB.unavailable.add("GET /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary + "/commits");

		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.choice.link").value(false))
			.andExpect(jsonPath("$.choice.linkRefusal").value("WORKFLOW_FILES_CHANGED"));
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("WORKFLOW_FILES_CHANGED"));

		assertThat(histories()).containsExactly("1 {.github/workflows/ci.yml}", "2 null");
		assertThat(linked()).isFalse();
	}

	/** Nor does a pull request whose merge has no record and which GitHub does not answer about. */
	@Test
	void aWorkflowFileOnRecordRefusesTheLinkWhileAPullRequestCannotBeReadBack() throws Exception {
		this.jdbc.sql("UPDATE repo.handover_merge SET workflow_history = ARRAY['.github/workflows/ci.yml'] WHERE job_id = :job")
			.param("job", this.job).update();
		UUID submission = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO repo.handover_copy (operation_key, submission_id, job_id, from_sha, handover_commit, pull_title,
				    pull_body, status, pull_number, requested_at, finished_at)
				VALUES (:key, :submission, :job, :from, :commit, 'Bàn giao', 'Nội dung', 'DONE', 2, now(), now())
				""").param("key", "repo.handover_copy:" + submission).param("submission", submission).param("job", this.job)
			.param("from", this.handed).param("commit", "2e".repeat(20)).update();
		GITHUB.unavailable.add("GET /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary + "/pulls/2");

		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("WORKFLOW_FILES_CHANGED"));
		assertThat(linked()).isFalse();
	}

	/**
	 * AD-49, R76: a repository another Job of the Customer runs on, or waits to start on with a complete Agreement, is
	 * refused under the repository's lock, and the link is taken back whole.
	 */
	@Test
	void aRepositoryAnotherJobRunsOnOrWaitsToStartOnIsRefusedAndNothingStaysLinked() throws Exception {
		UUID other = productOf(this.lan);
		TestProducts.link(this.jdbc, other, this.repository, full());
		UUID running = job(other, "ACTIVE", 1);
		long before = version();

		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("REPOSITORY_HAS_RUNNING_JOB"));

		assertThat(linked()).as("the link the transaction recorded was rolled back").isFalse();
		assertThat(choice()).isEqualTo("REQUESTED null null");
		assertThat(version()).isEqualTo(before);
		assertThat(mergeStatus()).isEqualTo("NONE");

		// Its Agreement is complete and its first payment is on the way: giving the repository away would refuse J6.
		this.jdbc.sql("UPDATE job.job SET state = 'AGREEMENT' WHERE id = :id").param("id", running).update();
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("REPOSITORY_HAS_RUNNING_JOB"));

		// Still in Agreement with nothing confirmed: its own link can change, so it holds nothing.
		this.jdbc.sql("UPDATE job.job SET agreement_version_no = NULL WHERE id = :id").param("id", running).update();
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		assertThat(choice()).isEqualTo("REQUESTED " + this.repository + " " + full());
	}

	/** R76: a repository another account's live Product holds is refused, as in every link window. */
	@Test
	void aRepositoryAnotherAccountHoldsIsRefused() throws Exception {
		UUID mai = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		TestProducts.link(this.jdbc, productOf(mai), this.repository, full());

		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("REPO_ALREADY_LINKED"));

		assertThat(linked()).isFalse();
		assertThat(choice()).isEqualTo("REQUESTED null null");
	}

	/** The receipt cannot be undone, so one confirmed from a page loaded before the link is not taken. */
	@Test
	void aReceiptFromAPageLoadedBeforeTheLinkIsStale() throws Exception {
		long loaded = version();
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());

		receipt(loaded).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STALE"));
		assertThat(jobState()).isEqualTo("CLOSING");

		// Read again, the self-download is still the Customer's to take beside the Final Merge.
		receipt(version()).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"));
		assertThat(jobState()).isEqualTo("CLOSED");
	}

	/**
	 * A run the Customer set going, whose repository then lost the Source App, waits for them and says so, and they are
	 * reminded as for a choice not made. When the choice's time is over, its Deadline, which reads no GitHub, ends
	 * nothing itself: it tells the run so and wakes it; the run's operation looks at the repository once more and ends
	 * the Final Merge; and the next poll ends the Job unconfirmed, with the download left. The Job used to stay in
	 * Closing for good.
	 */
	@Test
	void aConfirmedRunWhoseRepositoryLostTheSourceAppEndsTheJobAfterTheDeadline() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		// The repository made for the push loses the App before anything is dispatched.
		GITHUB.sourceAppLeaves(this.owner, this.name, this.installation);

		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(mergeStatus()).isEqualTo("CONFIRMED");
		assertThat(waitingFor()).isEqualTo("CUSTOMER");
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.merge.status").value("CONFIRMED"))
			.andExpect(jsonPath("$.merge.wait.reason").value("CUSTOMER"));

		// Ten minutes before the deadline the run looks again, and waits another half hour.
		this.clock.advance(Duration.ofDays(7).minusMinutes(10));
		this.deadlines.runDue();
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(notices("repo.receive_code_reminder")).as("a run that waits for the Customer is not settled").isOne();
		assertThat(mergeStatus()).isEqualTo("CONFIRMED");

		this.clock.advance(Duration.ofMinutes(11));
		this.deadlines.runDue();

		assertThat(jobState()).as("the Deadline ends nothing on a wait it cannot check").isEqualTo("CLOSING");
		assertThat(mergeStatus()).isEqualTo("CONFIRMED");
		assertThat(deadline()).as("still there to end the Job").containsEntry("status", "PENDING");
		// Woken, though its half hour is not over: the look that follows the deadline decides.
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(refused()).isEqualTo("REFUSED SOURCE_BLOCKED");
		assertThat(this.jdbc.sql("SELECT busy_operation_key IS NULL FROM job.job WHERE id = :id").param("id", this.job)
			.query(Boolean.class).single()).as("the marker went with the refusal").isTrue();
		assertThat(jobState()).isEqualTo("CLOSING");

		this.clock.advance(Duration.ofMinutes(10));
		this.deadlines.runDue();

		assertThat(jobState()).as("the Job does not wait in Closing for a repository that is gone").isEqualTo("CLOSED");
		assertThat(this.jdbc.sql("SELECT status || ' ' || end_reason FROM repo.final_merge_authorization WHERE job_id = :job")
			.param("job", this.job).query(String.class).single()).isEqualTo("ENDED DEADLINE");
		assertThat(deadline()).containsEntry("status", "FIRED");
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.outcome").value("UNCONFIRMED"))
			.andExpect(jsonPath("$.merge.refusal").value("SOURCE_BLOCKED"))
			.andExpect(jsonPath("$.choice.selfDownload").value(true))
			.andExpect(jsonPath("$.choice.download").value(true));
	}

	/**
	 * The same for a run that was already out when the repository went away. It can no longer be read, so once its own
	 * time is over it is given up, and it holds the Job no longer than a run that never started.
	 */
	@Test
	void aRunThatWasOutWhenTheRepositoryWentAwayIsGivenUpAndTheJobEnds() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("RUNNING");
		UUID correlation = correlation();
		GITHUB.sourceAppLeaves(this.owner, this.name, this.installation);

		// The run's own Deadline wakes its operation, which cannot read the run through an App that is gone.
		this.clock.advance(ActionsRuns.RUN_TIMEOUT.plusMinutes(1));
		this.deadlines.runDue();
		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(mergeStatus()).isEqualTo("RUNNING");
		assertThat(this.jdbc.sql("SELECT run_conclusion FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(String.class).single()).as("no run counts as out any more").isEqualTo("timed_out");
		assertThat(waitingFor()).isEqualTo("CUSTOMER");
		assertThat(this.runs.correlation(correlation).orElseThrow().status()).as("it can never trade for a token")
			.isEqualTo(ActionsRuns.Status.EXPIRED);

		this.clock.advance(Duration.ofDays(7));
		this.deadlines.runDue();
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(refused()).isEqualTo("REFUSED SOURCE_BLOCKED");
		this.clock.advance(Duration.ofMinutes(10));
		this.deadlines.runDue();

		assertThat(jobState()).isEqualTo("CLOSED");
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.outcome").value("UNCONFIRMED"))
			.andExpect(jsonPath("$.choice.download").value(true));
	}

	/**
	 * A Customer who put the Source App back before the deadline keeps their run, even minutes before: nothing ends on
	 * the wait that was recorded before their fix.
	 */
	@Test
	void aCustomerWhoPutTheSourceAppBackBeforeTheDeadlineKeepsTheirRun() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		Runnable back = GITHUB.sourceAppLeaves(this.owner, this.name, this.installation);
		this.worker.runDue(Lane.GITHUB_LONG);
		// Ten minutes before the deadline the App is still gone; then the Customer installs it again.
		this.clock.advance(Duration.ofDays(7).minusMinutes(10));
		this.deadlines.runDue();
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(waitingFor()).isEqualTo("CUSTOMER");
		back.run();

		this.clock.advance(Duration.ofMinutes(11));
		this.deadlines.runDue();

		assertThat(jobState()).isEqualTo("CLOSING");
		assertThat(mergeStatus()).as("the wait on record is older than the fix: it refuses nothing").isEqualTo("CONFIRMED");
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).as("the look after the deadline finds the App back, and the run goes").isEqualTo("RUNNING");
		assertThat(waitingFor()).isNull();

		runPushesTheBranch();

		assertThat(mergeStatus()).isEqualTo("DONE");
		assertThat(jobState()).isEqualTo("CLOSED");
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.outcome").value("MERGED"));
	}

	/**
	 * A run that is out when the deadline fires is waited for, as before: the Deadline is handled, re-armed, and still
	 * there to end the Job, and the branch read back afterwards closes it as merged.
	 */
	@Test
	void aRunThatIsOutAtTheDeadlineIsWaitedFor() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		// The Customer sets the run going five minutes before the deadline.
		this.clock.advance(Duration.ofDays(7).minusMinutes(5));
		this.deadlines.runDue();
		confirm().andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("RUNNING");

		this.clock.advance(Duration.ofMinutes(6));
		this.deadlines.runDue();

		assertThat(jobState()).isEqualTo("CLOSING");
		assertThat(mergeStatus()).isEqualTo("RUNNING");
		assertThat(deadline()).as("still there to end the Job").containsEntry("status", "PENDING");
		assertThat(((Timestamp) deadline().get("due_at")).toInstant()).as("it was handled, and armed again")
			.isAfter(this.clock.instant());
		assertThat(this.jdbc.sql("SELECT deadline_passed FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(Boolean.class).single()).as("a later look that finds the Source blocked ends the run").isTrue();

		runPushesTheBranch();

		assertThat(jobState()).isEqualTo("CLOSED");
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.outcome").value("MERGED"));
		this.clock.advance(Duration.ofMinutes(10));
		this.deadlines.runDue();
		assertThat(deadline()).containsEntry("status", "OBSOLETE");
	}

	/**
	 * A receipt that lands while the run's operation reads GitHub wins: the branch read back afterwards records
	 * nothing beside it, and tells nobody that the code was copied.
	 */
	@Test
	void aBranchReadBackAfterTheReceiptWonRecordsNothing() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("RUNNING");
		Map<String, Object> row = this.jdbc.sql("SELECT authorization_id, operation_key FROM repo.final_merge WHERE job_id = :job")
			.param("job", this.job).query().singleRow();
		receipt(version()).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"));
		assertThat(jobState()).isEqualTo("CLOSED");

		boolean recorded = this.merges.branchReady((UUID) row.get("authorization_id"), (String) row.get("operation_key"),
				"vibefix/final-" + this.job);

		assertThat(recorded).isFalse();
		assertThat(mergeStatus()).as("the Job is not recorded as merged beside its receipt").isEqualTo("RUNNING");
		assertThat(notices("repo.final_branch_copied")).isZero();
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"));
	}

	/**
	 * A check that failed for good is started again by the Customer's next look at the Job: its request used to join
	 * the failed operation, so the row stayed "checking" with nothing behind it, and the one link was lost with it.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "FAILED", "OBSOLETE" })
	void aCheckThatEndedForGoodIsAskedForAgainByTheCustomersNextLook(String ended) throws Exception {
		// The history J8 asked for is read first, so that only the check is left in its lane.
		this.worker.runDue(Lane.GITHUB_LONG);
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		// GitHub was away for every attempt of the check: it failed for good, and its row was dropped. An
		// Administrator who retried it before the Customer looked left it obsolete, since it found no row.
		this.jdbc.sql("""
				UPDATE operations.external_operation
				SET status = :ended, attempt_count = 8, error_code = 'GITHUB_UNAVAILABLE', completed_at = :now
				WHERE type = 'repo.final_merge_check' AND payload ->> 'jobId' = :job
				""").param("ended", ended).param("now", Timestamp.from(this.clock.instant()))
			.param("job", this.job.toString()).update();
		this.jdbc.sql("DELETE FROM repo.final_merge WHERE job_id = :job AND status = 'CHECKING'").param("job", this.job)
			.update();
		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).as("a check that ended is not run again by itself").isZero();

		view(this.lan, Role.CUSTOMER).andExpect(status().isOk());
		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).as("the new row asks for a check of its own").isOne();

		assertThat(mergeStatus()).isEqualTo("READY");
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM operations.external_operation
				WHERE type = 'repo.final_merge_check' AND payload ->> 'jobId' = :job
				""").param("job", this.job.toString()).query(Long.class).single()).isEqualTo(2);
	}

	/**
	 * Not every block keeps the Source App from reading a branch. A run that pushed its branch is the Final Merge
	 * done, although the Customer has since lost the admin right on the repository, which blocks a second run and
	 * nothing else.
	 */
	@Test
	void aRunThatPushedItsBranchIsDoneThoughANewRunIsBlocked() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("RUNNING");
		// The run pushes the branch; before vibefix reads it, the Customer is no longer an admin of the repository.
		GITHUB.pushCommit(GitHubStub.ORGANIZATION, this.intermediary, this.handed, this.owner, this.name,
				"vibefix/final-" + this.job);
		GITHUB.sourcePermissions.put(full(), Map.of(GITHUB.loginOf(this.ownerId), "write"));

		this.clock.advance(ActionsRuns.CORRELATION_LIFETIME.plusMinutes(1));
		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(mergeStatus()).as("the branch is there at the commit the Customer confirmed").isEqualTo("DONE");
		assertThat(this.jdbc.sql("SELECT run_conclusion FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(String.class).optional()).as("the run was not given up: the block was met first, and its branch read")
			.isEmpty();
		assertThat(jobState()).isEqualTo("CLOSED");
		assertThat(notices("repo.final_branch_copied")).isEqualTo(2);
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.outcome").value("MERGED"));
	}

	/**
	 * Reading the branch of a blocked run is an extra look. GitHub not answering it costs the run no attempt while the
	 * Customer still has time to lift the block; once the choice's time is over the look is tried again, and nothing
	 * is refused on a branch that was not read.
	 */
	@Test
	void aBranchReadGitHubDidNotAnswerCostsABlockedRunNoAttemptAndRefusesNothing() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("RUNNING");
		// The Customer is no longer an admin, which blocks a new run, and GitHub does not answer for the branch.
		GITHUB.sourcePermissions.put(full(), Map.of(GITHUB.loginOf(this.ownerId), "write"));
		String ref = "GET /repos/" + full() + "/git/ref/heads/vibefix/final-" + this.job;
		GITHUB.unavailable.add(ref);
		long before = attempts();

		this.clock.advance(ActionsRuns.CORRELATION_LIFETIME.plusMinutes(1));
		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).isOne();

		assertThat(attempts()).as("a blocked look is a deferral, whether GitHub answered for the branch or not")
			.isEqualTo(before);
		assertThat(waitingFor()).isEqualTo("CUSTOMER");
		assertThat(mergeStatus()).isNotEqualTo("REFUSED");

		this.clock.advance(Duration.ofDays(7));
		this.deadlines.runDue();
		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).isOne();

		assertThat(attempts()).as("the look that would refuse needs the answer: it is tried again").isEqualTo(before + 1);
		assertThat(mergeStatus()).as("nothing is refused on a branch that was not read").isNotEqualTo("REFUSED");

		// GitHub answers: there is no branch, and the block decides.
		GITHUB.unavailable.remove(ref);
		this.clock.advance(Duration.ofHours(2));
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(refused()).isEqualTo("REFUSED SOURCE_BLOCKED");
	}

	/**
	 * The same for the look itself. While the Final Merge waits for the Customer, a look that GitHub did not answer
	 * goes on waiting and costs no attempt: more unanswered looks than the run has attempts end nothing.
	 */
	@Test
	void aBlockedLookGitHubDidNotAnswerCostsNoAttemptBeforeTheDeadline() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		GITHUB.sourcePermissions.put(full(), Map.of(GITHUB.loginOf(this.ownerId), "write"));
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(waitingFor()).isEqualTo("CUSTOMER");
		long before = attempts();
		GITHUB.unavailable.add("GET /repos/" + full());

		for (int look = 1; look <= FinalMergeOperation.POLICY.maxAttempts() + 2; look++) {
			this.clock.advance(FinalMergeCheckOperation.CUSTOMER_WAIT);
			assertThat(this.worker.runDue(Lane.GITHUB_LONG)).as("look %d", look).isOne();
		}

		assertThat(attempts()).isEqualTo(before);
		assertThat(mergeStatus()).isEqualTo("CONFIRMED");
		assertThat(waitingFor()).isEqualTo("CUSTOMER");

		// GitHub answers again, and the Customer is an admin again: the run goes.
		GITHUB.unavailable.clear();
		GITHUB.sourcePermissions.put(full(), Map.of(GITHUB.loginOf(this.ownerId), "admin"));
		this.clock.advance(FinalMergeCheckOperation.CUSTOMER_WAIT);
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("RUNNING");
	}

	/**
	 * Only a look that could not tell whether the Source is still blocked goes on waiting. Once a look found the
	 * Source reachable again the wait is over: an error after that is the run's own, counted and retried soon, and
	 * the card no longer says that the Customer is waited for.
	 */
	@Test
	void anErrorAfterTheBlockWasLiftedIsTheRunsOwnAndDoesNotPutTheWaitBack() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		GITHUB.sourcePermissions.put(full(), Map.of(GITHUB.loginOf(this.ownerId), "write"));
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(waitingFor()).isEqualTo("CUSTOMER");
		long before = attempts();
		// The Customer is an admin again; GitHub fails one step later, on the read of the branch before the dispatch.
		GITHUB.sourcePermissions.put(full(), Map.of(GITHUB.loginOf(this.ownerId), "admin"));
		GITHUB.unavailable.add("GET /repos/" + full() + "/git/ref/heads/vibefix/final-" + this.job);

		this.clock.advance(FinalMergeCheckOperation.CUSTOMER_WAIT);
		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).isOne();

		assertThat(waitingFor()).as("the Source answered: the Customer is not waited for").isNull();
		assertThat(attempts()).isEqualTo(before + 1);
		assertThat(mergeStatus()).isEqualTo("CONFIRMED");

		GITHUB.unavailable.clear();
		this.clock.advance(FinalMergeOperation.POLICY.delayAfter(1));
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("RUNNING");
	}

	/**
	 * The Source is asked first and by itself. A look that found it reachable again has ended the Customer's wait
	 * before the platform reads its own Intermediary: an error in that read is not taken for a Source that did not
	 * answer, so the card stops asking the Customer to repair a repository that is fine.
	 */
	@Test
	void anErrorOnThePlatformsOwnSideAfterTheSourceAnsweredDoesNotKeepTheCustomerWaiting() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		GITHUB.sourcePermissions.put(full(), Map.of(GITHUB.loginOf(this.ownerId), "write"));
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(waitingFor()).isEqualTo("CUSTOMER");
		long before = attempts();
		// The Customer is an admin again; GitHub fails on the read of the Intermediary, which is the platform's.
		GITHUB.sourcePermissions.put(full(), Map.of(GITHUB.loginOf(this.ownerId), "admin"));
		GITHUB.unavailable.add("GET /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary);

		this.clock.advance(FinalMergeCheckOperation.CUSTOMER_WAIT);
		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).isOne();

		assertThat(waitingFor()).as("the Source answered: the Customer is not waited for").isNull();
		assertThat(attempts()).isEqualTo(before + 1);

		GITHUB.unavailable.clear();
		this.clock.advance(FinalMergeOperation.POLICY.delayAfter(1));
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("RUNNING");
	}

	/** A run that went on past the time vibefix waits had pushed its branch: it is given up, and the Final Merge is done. */
	@Test
	void aRunThatPushedItsBranchAndRanPastItsTimeIsDone() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).isEqualTo("RUNNING");
		GITHUB.pushCommit(GitHubStub.ORGANIZATION, this.intermediary, this.handed, this.owner, this.name,
				"vibefix/final-" + this.job);

		this.clock.advance(ActionsRuns.CORRELATION_LIFETIME.plusMinutes(1));
		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(mergeStatus()).isEqualTo("DONE");
		assertThat(this.jdbc.sql("SELECT run_conclusion FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(String.class).single()).isEqualTo("timed_out");
		assertThat(jobState()).isEqualTo("CLOSED");
	}

	/**
	 * The Deadline decides its one wake on the row as it is after its own write: a look that recorded its wait after
	 * the Deadline read the row is still woken.
	 */
	@Test
	void theDeadlineWakesARunWhoseWaitWasRecordedAfterItReadTheRow() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		UUID authorization = this.jdbc.sql("SELECT authorization_id FROM repo.final_merge WHERE job_id = :job")
			.param("job", this.job).query(UUID.class).single();
		// The row as the Deadline's handler read it: no wait yet.
		FinalMerges.FinalMerge read = this.merges.find(authorization).orElseThrow();
		assertThat(read.waitingFor()).isNull();
		GITHUB.sourcePermissions.put(full(), Map.of(GITHUB.loginOf(this.ownerId), "write"));
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(waitingFor()).isEqualTo("CUSTOMER");
		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).as("the look waits its half hour").isZero();

		this.transactions.executeWithoutResult(status -> this.merges.timeOver(read));

		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).as("woken on the row as it is now").isOne();
		assertThat(refused()).isEqualTo("REFUSED SOURCE_BLOCKED");
	}

	/**
	 * A run may push its branch and still not end well: its own check after the push failed. The branch at the merge
	 * commit is the Final Merge done, whatever the run concluded.
	 */
	@Test
	void aRunThatPushedItsBranchAndThenFailedIsDone() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		this.worker.runDue(Lane.GITHUB_LONG);

		runPushesTheBranch("failure");

		assertThat(mergeStatus()).isEqualTo("DONE");
		assertThat(this.jdbc.sql("SELECT run_conclusion FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(String.class).single()).isEqualTo("failure");
		assertThat(jobState()).isEqualTo("CLOSED");
		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.outcome").value("MERGED"));
	}

	/**
	 * The dispatch step reads the branch before it compares workflow files: code that is already in the repository at
	 * the merge commit is the Final Merge done, and nothing is dispatched or refused over a history found since.
	 */
	@Test
	void aBranchAlreadyAtTheMergeCommitIsDoneWhateverWasFoundSinceTheCheck() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		GITHUB.pushCommit(GitHubStub.ORGANIZATION, this.intermediary, this.handed, this.owner, this.name,
				"vibefix/final-" + this.job);
		this.jdbc.sql("UPDATE repo.handover_merge SET workflow_history = ARRAY['.github/workflows/ci.yml'] WHERE job_id = :job")
			.param("job", this.job).update();

		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(mergeStatus()).isEqualTo("DONE");
		assertThat(this.jdbc.sql("SELECT correlation_id IS NULL FROM repo.final_merge WHERE job_id = :job")
			.param("job", this.job).query(Boolean.class).single()).as("nothing was dispatched").isTrue();
		assertThat(jobState()).isEqualTo("CLOSED");
	}

	/**
	 * A check that GitHub never answered fails through its attempts. Its failure drops the row that asked for it, and
	 * the Customer's next look makes a new row, with a check of its own.
	 */
	@Test
	void aCheckThatFailsThroughItsAttemptsDropsItsRowAndTheNextLookStartsANewOne() throws Exception {
		// The history J8 asked for is read first, so that only the check is left in its lane.
		this.worker.runDue(Lane.GITHUB_LONG);
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		assertThat(mergeStatus()).isEqualTo("CHECKING");
		GITHUB.unavailable.add("GET /repos/" + GitHubStub.ORGANIZATION + "/" + this.intermediary);
		for (int attempt = 1; attempt <= OperationPolicy.DEFAULT.maxAttempts(); attempt++) {
			assertThat(this.worker.runDue(Lane.GITHUB_LONG)).as("attempt %d", attempt).isOne();
			this.clock.advance(OperationPolicy.DEFAULT.delayAfter(attempt));
		}
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15))
			.until(() -> this.jdbc.sql("SELECT count(*) FROM platform.event_publication WHERE completion_date IS NULL")
				.query(Long.class).single() == 0);

		assertThat(checks("FAILED")).isOne();
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).as("the failure dropped the row that asked for the check").isZero();
		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).isZero();

		GITHUB.unavailable.clear();
		view(this.lan, Role.CUSTOMER).andExpect(status().isOk());
		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).as("the new row asks for a check of its own").isOne();

		assertThat(mergeStatus()).isEqualTo("READY");
		assertThat(checks("FAILED")).as("the check that failed stays as it ended").isOne();
		assertThat(checks("SUCCEEDED")).isOne();
	}

	/**
	 * The Deadline wakes the run once. A look that GitHub did not answer keeps its backoff: woken at every poll, it
	 * would use up its attempts in minutes and end a run whose repository is fine.
	 */
	@Test
	void aLookThatGitHubDidNotAnswerAfterTheDeadlineKeepsItsBackoff() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		Runnable back = GITHUB.sourceAppLeaves(this.owner, this.name, this.installation);
		this.worker.runDue(Lane.GITHUB_LONG);
		this.clock.advance(Duration.ofDays(7).minusMinutes(10));
		this.deadlines.runDue();
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(waitingFor()).isEqualTo("CUSTOMER");
		// The Customer puts the App back, and GitHub stops answering.
		back.run();
		GITHUB.unavailable.add("GET /repos/" + full());

		this.clock.advance(Duration.ofMinutes(11));
		this.deadlines.runDue();
		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).as("woken once, when the choice's time is over").isOne();
		assertThat(mergeStatus()).isEqualTo("CONFIRMED");
		this.clock.advance(Duration.ofSeconds(30));
		this.deadlines.runDue();

		assertThat(this.worker.runDue(Lane.GITHUB_LONG)).as("not woken again at the next poll").isZero();
		assertThat(deadline()).containsEntry("status", "PENDING");

		GITHUB.unavailable.clear();
		this.clock.advance(FinalMergeOperation.POLICY.delayAfter(1));
		this.worker.runDue(Lane.GITHUB_LONG);
		assertThat(mergeStatus()).as("GitHub answers: the App is back, and the run goes").isEqualTo("RUNNING");
		assertThat(jobState()).isEqualTo("CLOSING");
	}

	/**
	 * A handover merged after the link, whose history holds a workflow file, is stopped as for a repository linked at
	 * the start: the check names the file, and the Customer cannot set the run going.
	 */
	@Test
	void aWorkflowHistoryThatAppearsAfterTheLinkStopsTheRunAtTheCheck() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		// A handover that was still being copied at J8 is merged now.
		GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", ".github/workflows/ci.yml", "on: push\n",
				"Thêm CI", "hung@example.test");
		String removed = GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", Map.of(),
				List.of(".github/workflows/ci.yml"), "Bỏ CI", "hung@example.test");
		merged(2, removed);

		this.worker.runDue(Lane.GITHUB_LONG);

		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.merge.status").value("READY"))
			.andExpect(jsonPath("$.merge.workflows[0]").value(".github/workflows/ci.yml"));
		confirm().andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("WORKFLOW_FILES_CHANGED"));
		assertThat(mergeStatus()).isEqualTo("READY");
	}

	/** The same between the confirmation and the dispatch: the Final Merge ends, and nothing is dispatched. */
	@Test
	void aWorkflowHistoryRecordedAfterTheConfirmationEndsTheFinalMergeBeforeTheDispatch() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		this.worker.runDue(Lane.GITHUB_LONG);
		confirm().andExpect(status().isAccepted());
		// A merge whose record was lost is found between the check and the dispatch, with a workflow file in its history.
		this.jdbc.sql("UPDATE repo.handover_merge SET workflow_history = ARRAY['.github/workflows/ci.yml'] WHERE job_id = :job")
			.param("job", this.job).update();

		this.worker.runDue(Lane.GITHUB_LONG);

		assertThat(refused()).isEqualTo("REFUSED WORKFLOW_FILES_CHANGED");
		assertThat(this.jdbc.sql("SELECT correlation_id IS NULL FROM repo.final_merge WHERE job_id = :job")
			.param("job", this.job).query(Boolean.class).single()).as("nothing was dispatched").isTrue();
		assertThat(jobState()).isEqualTo("CLOSING");
	}

	/**
	 * The Sensitive Changes of a Job that started from the platform's commit are the whole product: a list GitHub cut
	 * at 300 files is said to be cut.
	 */
	@Test
	void aSensitiveChangeListGitHubCutIsSaidToBeCut() throws Exception {
		Map<String, String> files = new LinkedHashMap<>();
		for (int file = 0; file < PlatformRepositories.COMPARED_FILES + 5; file++) {
			files.put("src/trang-%03d.txt".formatted(file), "trang " + file + "\n");
		}
		String large = GITHUB.push(GitHubStub.ORGANIZATION, this.intermediary, "main", files, List.of(), "Bàn giao Giai đoạn 2",
				"hung@example.test");
		merged(2, large);
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());

		this.worker.runDue(Lane.GITHUB_LONG);

		view(this.lan, Role.CUSTOMER).andExpect(jsonPath("$.merge.status").value("READY"))
			.andExpect(jsonPath("$.merge.sensitiveTruncated").value(true));
	}

	/**
	 * Nothing was copied from a repository linked at the end, so a push to it is no drift; the Source App leaving it
	 * still is, since the Final Merge runs there.
	 */
	@Test
	void aPushToARepositoryLinkedAtTheEndIsNoDriftAndTheSourceAppLeavingItStillIs() throws Exception {
		link(this.lan, Role.CUSTOMER, this.job).andExpect(status().isOk());
		String pushed = GITHUB.push(this.owner, this.name, "main", "ghi-chu.md", "ghi chú\n");

		// GitHub dates the push after the head the Setup read: for a repository the code was copied from, that is drift.
		this.drift.pushed(new SourcePushed(UUID.randomUUID(), "delivery-" + IDS.incrementAndGet(), this.installation,
				this.repository, "refs/heads/main", "main", pushed, List.of(pushed),
				this.clock.instant().plusSeconds(3600).getEpochSecond()));

		assertThat(warnings()).as("no pushed commit is drift").isEmpty();

		GITHUB.sourceAppLeaves(this.owner, this.name, this.installation);
		assertThat(this.drift.check(this.job)).isTrue();
		assertThat(warnings()).containsExactly("APP_UNINSTALLED");
	}

	/** Story 26.8's criterion: the Mentor and the Crew read the choice, read-only. */
	@Test
	void anActiveCrewMemberReadsTheChoiceAsTheMentorDoes() throws Exception {
		UUID member = crewMember();

		view(member, Role.STUDENT).andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("CREW"))
			.andExpect(jsonPath("$.choice.deadlineAt").isNotEmpty())
			.andExpect(jsonPath("$.choice.link").value(false))
			.andExpect(jsonPath("$.choice.download").value(false))
			.andExpect(jsonPath("$.choice.intermediaryUrl").doesNotExist())
			.andExpect(jsonPath("$.receipt").doesNotExist())
			.andExpect(jsonPath("$.merge").doesNotExist());
		view(this.hung, Role.MENTOR).andExpect(jsonPath("$.audience").value("MENTOR"));
		this.mvc.perform(post("/api/v1/jobs/" + this.job + "/code-download").with(as(member, Role.STUDENT)).with(csrf()))
			.andExpect(status().isNotFound());

		this.jdbc.sql("""
				UPDATE job.crew_row SET status = 'RELEASED', released_at = now(), released_reason = 'LEFT', window_end = now()
				WHERE job_id = :job AND member_account_id = :member
				""").param("job", this.job).param("member", member).update();
		// A member who left reads nothing.
		view(member, Role.STUDENT).andExpect(status().isNotFound());
	}

	// ---- the fixture's parts

	/** A repository of the Customer's that passes every check of the link step, and its Source App installation. */
	private long ready(String owner, String name, long id) throws Exception {
		GITHUB.source(owner, name);
		GITHUB.publish(owner, name, id, this.ownerId, true, true);
		long installed = GITHUB.installSource(owner, name, id, this.ownerId);
		GITHUB.sourcePermissions.put(owner + "/" + name, Map.of(GITHUB.loginOf(this.ownerId), "admin"));
		GITHUB.push(owner, name, "main", WORKFLOW, GitHubStub.published(GitHubStub.CUSTOMER_WORKFLOW));
		GITHUB.sourceFiles.put(owner + "/" + name + ":" + WORKFLOW, GitHubStub.published(GitHubStub.CUSTOMER_WORKFLOW));
		return installed;
	}

	private UUID productOf(UUID customer) {
		UUID id = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, source_status, created_at)
				VALUES (:id, :owner, 'Sản phẩm khác', 'Khác.', ARRAY['LOVABLE'], NULL, now())
				""").param("id", id).param("owner", customer).update();
		return id;
	}

	/** A Job of the fixture's Customer and Mentor on {@code product}, in {@code state}. */
	private UUID job(UUID product, String state, @Nullable Integer agreementVersion) {
		UUID id = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, mentor_account_id,
				    selected_application_id, selected_at, version, created_at, updated_at, closing_at, agreement_version_no)
				SELECT :id, :product, customer_account_id, :state, 'Sửa lỗi đặt bàn', 'Lỗi', 'Đúng', 'Khách',
				    ARRAY['BUG_FIX'], 'UNDER_2M', DATE '2026-12-01', '{}'::jsonb, 14, :now, :now, :mentor, :application, :now, 8,
				    :now, :now, CASE WHEN :state = 'CLOSING' THEN CAST(:now AS TIMESTAMPTZ) END, :agreed
				FROM product.product WHERE id = :product
				""").param("id", id).param("product", product).param("state", state).param("mentor", this.hung)
			.param("application", UUID.randomUUID()).param("now", now).param("agreed", agreementVersion).update();
		return id;
	}

	/** A handover's merge into the Intermediary, as {@code repo} records it. */
	private void merged(int pull, String sha) {
		this.jdbc.sql("""
				INSERT INTO repo.handover_merge (job_id, pull_number, handover_sha, head_after, merged_at)
				VALUES (:job, :pull, :sha, :sha, :now)
				""").param("job", this.job).param("pull", pull).param("sha", sha)
			.param("now", Timestamp.from(this.clock.instant().plusSeconds(pull))).update();
	}

	private UUID crewMember() {
		UUID member = IdentityTestSupport.insertAccount(this.jdbc, Role.STUDENT, null);
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :member, 'ACTIVE', :now, :now, :now)
				""").param("id", UUID.randomUUID()).param("job", this.job).param("member", member).param("now", now).update();
		return member;
	}

	// ---- the commands

	private ResultActions link(UUID account, Role role, UUID job) throws Exception {
		return this.mvc.perform(put("/api/v1/jobs/" + job + "/repository").with(as(account, role)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"repositoryUrl":"https://github.com/%s","publicNoticeVersion":"%s","copyPermissionVersion":"%s",
					 "detectionNoticeVersion":"%s"}
					""".formatted(full(), NOTICE, NOTICE, NOTICE)));
	}

	private ResultActions unlink(UUID account, Role role) throws Exception {
		return this.mvc.perform(delete("/api/v1/jobs/" + this.job + "/repository").with(as(account, role)).with(csrf()));
	}

	private ResultActions view(UUID account, Role role) throws Exception {
		return this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(account, role)));
	}

	private ResultActions confirm() throws Exception {
		return this.mvc.perform(post("/api/v1/jobs/" + this.job + "/final-merge/confirm").with(as(this.lan, Role.CUSTOMER))
			.with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"agreed\":true}"));
	}

	private ResultActions receipt(long version) throws Exception {
		return this.mvc.perform(post("/api/v1/jobs/" + this.job + "/code-receipt").with(as(this.lan, Role.CUSTOMER))
			.with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"confirmed\":true,\"version\":" + version + "}"));
	}

	/** What the run on the Customer's Actions leaves behind, since the stub runs no workflow; then the read-back. */
	private void runPushesTheBranch() throws Exception {
		runPushesTheBranch("success");
	}

	private void runPushesTheBranch(String conclusion) throws Exception {
		GITHUB.pushCommit(GitHubStub.ORGANIZATION, this.intermediary, this.handed, this.owner, this.name,
				"vibefix/final-" + this.job);
		long run = this.runs.correlation(correlation()).orElseThrow().runId();
		GITHUB.completeRun(run, conclusion);
		long source = this.jdbc.sql("SELECT source_installation_id FROM github.exchange_correlation WHERE id = :id")
			.param("id", correlation()).query(Long.class).single();
		this.mvc.perform(ActionsExchangeSupport.workflowRun(GITHUB, run, GitHubStub.SOURCE_APP, source, SOURCE_SECRET))
			.andExpect(status().isAccepted());
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15))
			.until(() -> this.jdbc.sql("SELECT count(*) FROM platform.event_publication WHERE completion_date IS NULL")
				.query(Long.class).single() == 0);
		this.worker.runDue(Lane.GITHUB_LONG);
	}

	// ---- what is read back

	/** The attempts the run's operation has used up. */
	private long attempts() {
		return this.jdbc.sql("""
				SELECT attempt_count FROM operations.external_operation
				WHERE type = 'repo.final_merge' AND payload ->> 'authorizationId' =
				    (SELECT authorization_id::text FROM repo.final_merge WHERE job_id = :job)
				""").param("job", this.job).query(Long.class).single();
	}

	/** The checks of this Job's Final Merge that ended as {@code status}. */
	private long checks(String status) {
		return this.jdbc.sql("""
				SELECT count(*) FROM operations.external_operation
				WHERE type = 'repo.final_merge_check' AND payload ->> 'jobId' = :job AND status = :status
				""").param("job", this.job.toString()).param("status", status).query(Long.class).single();
	}

	private String full() {
		return this.owner + "/" + this.name;
	}

	private boolean linked() {
		return this.jdbc.sql("SELECT repository_github_id IS NOT NULL FROM product.product WHERE id = :id")
			.param("id", this.product).query(Boolean.class).single();
	}

	/** The closing choice's row as {@code status repository name}. */
	private String choice() {
		return this.jdbc.sql("""
				SELECT status || ' ' || coalesce(repository_github_id::text, 'null') || ' ' || coalesce(repository_name, 'null')
				FROM repo.final_merge_authorization WHERE job_id = :job
				""").param("job", this.job).query(String.class).single();
	}

	/** Each merged handover's workflow history as {@code pull paths}, or {@code pull null} while it was not read. */
	private List<String> histories() {
		return this.jdbc.sql("""
				SELECT pull_number || ' ' || coalesce(workflow_history::text, 'null') FROM repo.handover_merge
				WHERE job_id = :job ORDER BY pull_number
				""").param("job", this.job).query(String.class).list();
	}

	private String mergeStatus() {
		return this.jdbc.sql("SELECT status FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(String.class).optional().orElse("NONE");
	}

	/** The Final Merge's row as {@code status refusal}. */
	private String refused() {
		return this.jdbc.sql("SELECT status || ' ' || coalesce(refusal, 'null') FROM repo.final_merge WHERE job_id = :job")
			.param("job", this.job).query(String.class).single();
	}

	/** The closing choice's Deadline, as its row holds it. */
	private Map<String, Object> deadline() {
		return this.jdbc.sql("SELECT * FROM timers.deadline WHERE job_id = :job AND kind = 'repo.final_merge_deadline'")
			.param("job", this.job).query().singleRow();
	}

	private @Nullable String waitingFor() {
		return this.jdbc.sql("SELECT waiting_for FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(String.class).optional().orElse(null);
	}

	private UUID correlation() {
		return this.jdbc.sql("SELECT correlation_id FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(UUID.class).single();
	}

	private String jobState() {
		return this.jdbc.sql("SELECT state FROM job.job WHERE id = :id").param("id", this.job).query(String.class).single();
	}

	private long version() {
		return this.jdbc.sql("SELECT version FROM job.job WHERE id = :id").param("id", this.job).query(Long.class).single();
	}

	private long audits(String action) {
		return this.jdbc.sql("SELECT count(*) FROM audit.audit_entry WHERE action = :action AND job_id = :job")
			.param("action", action).param("job", this.job).query(Long.class).single();
	}

	private long notices(String type) {
		return this.jdbc.sql("""
				SELECT count(*) FROM notification.notification WHERE type = :type AND account_id IN (:lan, :hung)
				""").param("type", type).param("lan", this.lan).param("hung", this.hung).query(Long.class).single();
	}

	private List<String> warnings() {
		return this.jdbc.sql("SELECT kind FROM repo.drift_warning WHERE job_id = :job ORDER BY detected_at, kind")
			.param("job", this.job).query(String.class).list();
	}

	private long githubUserId(UUID account) {
		return this.jdbc.sql("SELECT github_user_id FROM identity.account WHERE id = :id").param("id", account)
			.query(Long.class).single();
	}

	private RequestPostProcessor as(UUID account, Role role) {
		return IdentityTestSupport.signedIn(this.sessions, account, role, this.clock.instant());
	}

}
