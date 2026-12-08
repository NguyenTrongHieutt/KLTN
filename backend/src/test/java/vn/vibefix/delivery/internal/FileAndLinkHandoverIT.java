package vn.vibefix.delivery.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.jayway.jsonpath.JsonPath;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestFiles;
import vn.vibefix.support.TestPeople;

/**
 * Story 26.4 (AD-50, R91 to R94): a handover carries exactly the objects its Milestone names. Milestone 1 of this Bug
 * fixing Job names "Tệp" and "Liên kết", and Milestone 2 names "Mã nguồn": Milestone 1 is handed over at once with its
 * files and a "Sản phẩm bàn giao" link, asks no N-33 confirmation and no preview though the Job Type changes the running
 * Product (readiness J3), and is accepted with M5 at once, with no merge and no busy marker, as the release pays it.
 * Its files are downloads for the Delivery Report's readers and the Dispute's assignee only.
 */
class FileAndLinkHandoverIT extends IntegrationTest {

	private static final long PRICE = 800_000;

	private static final String DELIVERABLE = link("DELIVERABLE", "https://docs.google.com/document/d/huong-dan",
			"Hướng dẫn sử dụng");

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private vn.vibefix.timers.internal.DeadlinePoller poller;

	private UUID lan;

	private UUID hung;

	private UUID vy;

	private UUID product;

	private UUID job;

	private UUID milestone;

	private UUID codeMilestone;

	private UUID criterion;

	@BeforeEach
	void anActiveBugFixingJobWhoseFirstMilestoneNamesFilesAndALink() {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.hung = TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng", List.of(TestPeople.REACT), "React");
		this.vy = TestPeople.student(this.jdbc, "Trần Thảo Vy", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		this.product = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ đặt bàn', 'Đặt bàn.', ARRAY['LOVABLE'], :github, 'lan/so-dat-ban', 'User', 'main',
				    '1.0', '1.0', '1.0', now(), now())
				""").param("id", this.product).param("owner", this.lan)
			.param("github", ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE)).update();
		this.job = UUID.randomUUID();
		this.milestone = UUID.randomUUID();
		this.codeMilestone = UUID.randomUUID();
		this.criterion = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, mentor_account_id,
				    selected_application_id, selected_at, version, created_at, updated_at, has_repositories)
				VALUES (:id, :product, :owner, 'ACTIVE', 'Sửa sổ đặt bàn', 'Lỗi', 'Đúng', 'Khách', ARRAY['BUG_FIX'],
				    'UNDER_2M', DATE '2026-12-20', '{"AUTO_ACCEPTANCE_DAYS":7}'::jsonb, 14, :now, :now, :mentor, :application,
				    :now, 5, :now, :now, TRUE)
				""").param("id", this.job).param("product", this.product).param("owner", this.lan).param("mentor", this.hung)
			.param("application", UUID.randomUUID()).param("now", now).update();
		String content = """
				{"scope":"Sửa lỗi","priceVnd":1600000,"codeJob":true,"assessment":false,"skills":[],"externalAccess":[],
				 "milestones":[
				   {"id":"%s","title":"Hướng dẫn","priceVnd":%d,"dueOn":"2026-12-10","revisionRounds":2,"objects":["FILE","LINK"],
				    "criteria":[{"id":"%s","statement":"Có hướng dẫn","checkSteps":"1. Mở tệp."}]},
				   {"id":"%s","title":"Sửa lỗi","priceVnd":800000,"dueOn":"2026-12-20","revisionRounds":2,"objects":["CODE"],
				    "criteria":[{"id":"%s","statement":"Hết trùng giờ","checkSteps":"1. Đặt hai bàn."}]}]}
				""".formatted(this.milestone, PRICE, this.criterion, this.codeMilestone, UUID.randomUUID());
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
		this.jdbc.sql("UPDATE job.job SET agreement_version_no = 1 WHERE id = :id").param("id", this.job).update();
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :student, 'ACTIVE', :signed, :signed, now())
				""").param("id", UUID.randomUUID()).param("job", this.job).param("student", this.vy)
			.param("signed", Timestamp.from(this.clock.instant().minus(Duration.ofMinutes(5)))).update();
		this.jdbc.sql("""
				INSERT INTO job.milestone (id, job_id, position, title, price_vnd, revision_rounds, created_at, state, funded_at,
				    handover_objects)
				VALUES (:id, :job, 0, 'Hướng dẫn', :price, 2, now(), 'FUNDED', :funded, ARRAY['FILE','LINK'])
				""").param("id", this.milestone).param("job", this.job).param("price", PRICE)
			.param("funded", Timestamp.from(this.clock.instant().minus(Duration.ofMinutes(1)))).update();
		this.jdbc.sql("""
				INSERT INTO job.milestone (id, job_id, position, title, price_vnd, revision_rounds, created_at, handover_objects)
				VALUES (:id, :job, 1, 'Sửa lỗi', 800000, 2, now(), ARRAY['CODE'])
				""").param("id", this.codeMilestone).param("job", this.job).update();
		for (UUID account : List.of(this.milestone, this.codeMilestone)) {
			this.jdbc.sql("""
					INSERT INTO payment.ledger_account (milestone_id, job_id, product_id, created_at) VALUES (:id, :job, :product, now())
					""").param("id", account).param("job", this.job).param("product", this.product).update();
		}
		this.jdbc.sql("""
				INSERT INTO payment.ledger_entry (id, operation_key, entry_type, bucket, job_id, product_id, milestone_id, amount_vnd,
				    vnp_transaction_no, created_at)
				VALUES (:id, :key, 'FUND', 'MILESTONE', :job, :product, :milestone, :amount, :no, now())
				""").param("id", UUID.randomUUID()).param("key", "FUND:" + UUID.randomUUID()).param("job", this.job)
			.param("product", this.product).param("milestone", this.milestone).param("amount", PRICE)
			.param("no", String.valueOf(ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE))).update();
	}

	@Test
	void aMilestoneOfFilesAndALinkIsHandedOverAtOnceAndAcceptedWithNoMerge() throws Exception {
		// The form asks for the Milestone's objects only: no GitHub check, no preview, no N-33 (AD-50 fact 3, J3).
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/handovers/preflight").param("milestoneId", this.milestone.toString())
			.with(as(this.hung, Role.MENTOR)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.objects").value(Matchers.contains("FILE", "LINK")))
			.andExpect(jsonPath("$.problems").isEmpty())
			.andExpect(jsonPath("$.files").isEmpty())
			.andExpect(jsonPath("$.commitCount").value(0));

		// R92: files are recognized by their bytes; a listed extension is kept, an older binary Office file is refused.
		String word = upload("Hướng dẫn sử dụng.docx", TestFiles.docx()).andExpect(status().isCreated())
			.andExpect(jsonPath("$.fileName").value("Hướng dẫn sử dụng.docx"))
			.andExpect(jsonPath("$.available").value(true))
			.andReturn().getResponse().getContentAsString();
		String markdown = upload("ghi-chu.md", TestFiles.markdown()).andExpect(status().isCreated())
			.andExpect(jsonPath("$.fileName").value("ghi-chu.md"))
			.andReturn().getResponse().getContentAsString();
		upload("bang-gia.doc", TestFiles.oldOffice()).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("FILE_TYPE_NOT_ALLOWED"));
		// R92: the only archive a handover takes is a ZIP (Office files included); a gzip is an archive files knows.
		upload("ma-nguon.tar.gz", gzip()).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("FILE_TYPE_NOT_ALLOWED"));
		assertThat(count("SELECT count(*) FROM delivery.handover_file")).as("refused files are not kept").isEqualTo(2);
		String first = JsonPath.read(word, "$.fileId");
		String second = JsonPath.read(markdown, "$.fileId");

		// AD-50, R91: every object the Milestone names, and nothing it does not.
		handOver(this.milestone, List.of(), "[" + DELIVERABLE + "]").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("HANDOVER_OBJECT_MISSING"))
			.andExpect(jsonPath("$.object").value("FILE"));
		handOver(this.milestone, List.of(first), "[" + link("DOCUMENT", "https://docs.google.com/x", "Ghi chú") + "]")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("HANDOVER_OBJECT_MISSING"))
			.andExpect(jsonPath("$.object").value("LINK"));
		handOver(this.milestone, List.of(first, first), "[" + DELIVERABLE + "]").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("FILE_UNKNOWN"));
		assertThat(count("SELECT count(*) FROM delivery.handover")).as("nothing was written").isZero();

		String handover = JsonPath.read(handOver(this.milestone, List.of(first, second), "[" + DELIVERABLE + "]")
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.state").value("DONE"))
			.andReturn().getResponse().getContentAsString(), "$.handoverId");
		assertThat(count("SELECT count(*) FROM delivery.handover_submission")).as("no copy on the runner").isZero();
		assertThat(count("SELECT count(*) FROM delivery.handover WHERE handover_commit IS NULL AND team_code_account_id IS NULL"))
			.as("no Handover Commit and no N-33").isOne();
		assertThat(this.jdbc.sql("SELECT string_agg(file_id::text, ',' ORDER BY position) FROM delivery.handover_file")
			.query(String.class).single()).isEqualTo(first + "," + second);

		this.mvc.perform(get("/api/v1/handovers/" + handover).with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.objects").value(Matchers.contains("FILE", "LINK")))
			.andExpect(jsonPath("$.files[*].fileName").value(Matchers.contains("Hướng dẫn sử dụng.docx", "ghi-chu.md")))
			.andExpect(jsonPath("$.files[0].available").value(true))
			.andExpect(jsonPath("$.links[0].kind").value("DELIVERABLE"))
			.andExpect(jsonPath("$.code").doesNotExist())
			.andExpect(jsonPath("$.decision.releaseVnd").value(PRICE));

		// R92, AD-35: a download only, for the Delivery Report's readers.
		file(first, this.lan, Role.CUSTOMER).andExpect(status().isOk())
			.andExpect(header().string("Content-Disposition", Matchers.startsWith("attachment;")))
			.andExpect(header().string("Content-Disposition", Matchers.containsString(".docx")))
			.andExpect(header().string("Content-Security-Policy", "sandbox"))
			.andExpect(header().string("X-Content-Type-Options", "nosniff"));
		file(first, this.vy, Role.STUDENT).andExpect(status().isOk());
		file(first, this.hung, Role.MENTOR).andExpect(status().isOk());
		file(first, IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null), Role.CUSTOMER)
			.andExpect(status().isNotFound());
		file(first, IdentityTestSupport.insertAccount(this.jdbc, Role.ADMINISTRATOR, null), Role.ADMINISTRATOR)
			.andExpect(status().isNotFound());
		// An attached file is no upload any more: nobody removes it.
		this.mvc.perform(delete("/api/v1/boards/" + this.job + "/handovers/files/" + first).with(as(this.hung, Role.MENTOR))
			.with(csrf())).andExpect(status().isNotFound());

		// R93: M5 at once, with no merge and no ACCEPTANCE marker, though the Job's other Milestone names code.
		this.mvc.perform(post("/api/v1/handovers/" + handover + "/accept").with(as(this.lan, Role.CUSTOMER)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"version\":6,\"checks\":[{\"criterionId\":\"" + this.criterion + "\",\"met\":true}]}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ACCEPTED"));
		assertThat(this.jdbc.sql("SELECT state FROM job.milestone WHERE id = :id").param("id", this.milestone)
			.query(String.class).single()).isEqualTo("ACCEPTED");
		assertThat(count("SELECT count(*) FROM delivery.handover_acceptance")).as("no merge was requested").isZero();
		assertThat(count("SELECT count(*) FROM job.job WHERE id = '" + this.job + "' AND busy_operation_key IS NOT NULL"))
			.as("no ACCEPTANCE marker").isZero();
		assertThat(count("""
				SELECT count(*) FROM payment.ledger_entry
				WHERE entry_type IN ('RELEASE_POOLED', 'RELEASE') AND milestone_id = '%s'
				""".formatted(this.milestone))).as("the release pays the files and the link").isPositive();
	}

	/**
	 * R93, FR-35: left undecided, a Milestone of files and links is accepted automatically with M5 at once, the release
	 * included, with no merge and no busy marker, in a Job whose other Milestone names code.
	 */
	@Test
	void aMilestoneOfFilesIsAcceptedAutomaticallyWithNoMerge() throws Exception {
		String id = JsonPath.read(upload("huong-dan.pdf", TestFiles.pdf()).andReturn().getResponse().getContentAsString(),
				"$.fileId");
		handOver(this.milestone, List.of(id), "[" + DELIVERABLE + "]").andExpect(status().isAccepted())
			.andExpect(jsonPath("$.state").value("DONE"));

		this.clock.advance(Duration.ofDays(8));
		this.poller.runDue();

		assertThat(this.jdbc.sql("SELECT state || ':' || auto_accepted FROM job.milestone WHERE id = :id")
			.param("id", this.milestone).query(String.class).single()).isEqualTo("ACCEPTED:true");
		assertThat(this.jdbc.sql("SELECT status || ':' || auto FROM delivery.handover").query(String.class).single())
			.isEqualTo("ACCEPTED:true");
		assertThat(count("SELECT count(*) FROM delivery.handover_acceptance")).as("no merge was requested").isZero();
		assertThat(count("SELECT count(*) FROM job.job WHERE id = '" + this.job + "' AND busy_operation_key IS NOT NULL"))
			.isZero();
		assertThat(count("""
				SELECT count(*) FROM payment.ledger_entry
				WHERE entry_type IN ('RELEASE_POOLED', 'RELEASE') AND milestone_id = '%s'
				""".formatted(this.milestone))).isPositive();
	}

	/**
	 * AD-5, AD-50 fact 3: a Milestone that names code is accepted only through the merge of its Handover Commit, so a
	 * handover of it with no commit is refused, and nothing is accepted or paid.
	 */
	@Test
	void aMilestoneThatNamesCodeIsNeverAcceptedWithoutItsHandoverCommit() throws Exception {
		String id = JsonPath.read(upload("huong-dan.pdf", TestFiles.pdf()).andReturn().getResponse().getContentAsString(),
				"$.fileId");
		String handover = JsonPath.read(handOver(this.milestone, List.of(id), "[" + DELIVERABLE + "]")
			.andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString(), "$.handoverId");
		// No version ever changes a held Milestone's objects (R94); a later one that did would still not skip the merge.
		inForce(2, "[\"CODE\",\"FILE\",\"LINK\"]");

		this.mvc.perform(post("/api/v1/handovers/" + handover + "/accept").with(as(this.lan, Role.CUSTOMER)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"version\":6}"))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("HANDOVER_COMMIT_MISSING"));
		assertThat(this.jdbc.sql("SELECT state FROM job.milestone WHERE id = :id").param("id", this.milestone)
			.query(String.class).single()).isEqualTo("SUBMITTED");
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type <> 'FUND'")).isZero();
	}

	/** R92: at most five files wait, and a handover carries at most five; the sixth is refused by its own reason. */
	@Test
	void aSixthFileIsRefused() throws Exception {
		List<String> ids = new ArrayList<>();
		for (int number = 1; number <= 5; number++) {
			ids.add(JsonPath.read(upload("tep-" + number + ".csv", TestFiles.csv()).andExpect(status().isCreated())
				.andExpect(jsonPath("$.fileName").value("tep-" + number + ".csv"))
				.andReturn().getResponse().getContentAsString(), "$.fileId"));
		}
		upload("tep-6.txt", TestFiles.text()).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("TOO_MANY_FILES"));
		List<String> six = new ArrayList<>(ids);
		six.add(UUID.randomUUID().toString());
		handOver(this.milestone, six, "[" + DELIVERABLE + "]").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("TOO_MANY_FILES"));
		// The uploader removes one and may add another.
		this.mvc.perform(delete("/api/v1/boards/" + this.job + "/handovers/files/" + ids.getFirst())
			.with(as(this.hung, Role.MENTOR)).with(csrf())).andExpect(status().isNoContent());
		upload("tep-6.txt", TestFiles.text()).andExpect(status().isCreated());
		// Before "Gửi bàn giao" a file is its uploader's alone.
		file(ids.get(1), this.hung, Role.MENTOR).andExpect(status().isOk());
		file(ids.get(1), this.lan, Role.CUSTOMER).andExpect(status().isNotFound());
		file(ids.get(1), this.vy, Role.STUDENT).andExpect(status().isNotFound());
	}

	/** A Milestone that does not name "Tệp" takes no file, and one that does not name "Liên kết" no deliverable link. */
	@Test
	void aHandoverCarriesNoObjectItsMilestoneDoesNotName() throws Exception {
		inForce(2, "[\"FILE\"]");
		String id = JsonPath.read(upload("bao-cao.pdf", TestFiles.pdf()).andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString(), "$.fileId");
		handOver(this.milestone, List.of(id), "[" + DELIVERABLE + "]").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("HANDOVER_OBJECT_NOT_NAMED"))
			.andExpect(jsonPath("$.object").value("LINK"));
		inForce(3, "[\"LINK\"]");
		handOver(this.milestone, List.of(id), "[" + DELIVERABLE + "]").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("HANDOVER_OBJECT_NOT_NAMED"))
			.andExpect(jsonPath("$.object").value("FILE"));
		// Supporting images and recordings go on every handover.
		handOver(this.milestone, List.of(),
				"[" + DELIVERABLE + "," + link("VIDEO", "https://www.loom.com/share/thao-tac", "Video thao tác") + "]")
			.andExpect(status().isAccepted());
	}

	/** A handover without code waits while another handover of the Job is being copied: its M2 would stale the copy's. */
	@Test
	void aHandoverWithoutCodeWaitsForACopyInProgress() throws Exception {
		String id = JsonPath.read(upload("bao-cao.pdf", TestFiles.pdf()).andReturn().getResponse().getContentAsString(),
				"$.fileId");
		String named = JsonPath.read(upload("ban-giao-ma.pdf", TestFiles.pdf()).andReturn().getResponse()
			.getContentAsString(), "$.fileId");
		// The pending copy's draft names a file: it attaches it once the runner is done, so it is not removed meanwhile.
		this.jdbc.sql("""
				INSERT INTO delivery.handover_submission (id, job_id, product_id, milestone_id, milestone_number,
				    mentor_account_id, customer_account_id, job_version, range_start, handover_commit, draft, status, created_at)
				VALUES (:id, :job, :product, :milestone, 2, :mentor, :owner, 5, :start, :commit, CAST(:draft AS JSONB), 'PENDING',
				    now())
				""").param("id", UUID.randomUUID()).param("job", this.job).param("product", this.product)
			.param("milestone", this.codeMilestone).param("mentor", this.hung).param("owner", this.lan)
			.param("start", "a".repeat(40)).param("commit", "b".repeat(40))
			.param("draft", "{\"fileIds\":[\"" + named + "\"]}").update();
		this.mvc.perform(delete("/api/v1/boards/" + this.job + "/handovers/files/" + named).with(as(this.hung, Role.MENTOR))
			.with(csrf())).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("HANDOVER_COPYING"));
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/handovers/preflight").param("milestoneId", this.milestone.toString())
			.with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.problems").value(Matchers.contains("HANDOVER_COPYING")));
		handOver(this.milestone, List.of(id), "[" + DELIVERABLE + "]").andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("HANDOVER_COPYING"));
		assertThat(count("SELECT count(*) FROM delivery.handover")).isZero();
	}

	/**
	 * AD-20's row "Download a handover file": an Administrator holds no role in the Job; the assignee of its Dispute reads
	 * the file through the Evidence Package, audited as the Dispute's read of it, and nobody else does.
	 */
	@Test
	void onlyTheDisputesAssigneeAmongAdministratorsDownloadsAHandoverFile() throws Exception {
		String id = JsonPath.read(upload("bao-cao.pdf", TestFiles.pdf()).andReturn().getResponse().getContentAsString(),
				"$.fileId");
		String handover = JsonPath.read(handOver(this.milestone, List.of(id), "[" + DELIVERABLE + "]")
			.andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString(), "$.handoverId");
		UUID assignee = IdentityTestSupport.insertAccount(this.jdbc, Role.ADMINISTRATOR, null);
		UUID other = IdentityTestSupport.insertAccount(this.jdbc, Role.ADMINISTRATOR, null);
		file(id, assignee, Role.ADMINISTRATOR).andExpect(status().isNotFound());
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO dispute.dispute (id, job_id, product_id, opened_by, opener_account_id, reason, concern, milestone_id,
				    job_state, status, opened_at, response_days, statement_due_at, assigned_admin_id, assigned_at, grant_id)
				VALUES (:id, :job, :product, 'CUSTOMER', :lan, 'Hướng dẫn thiếu', 'HELD_MILESTONE', :milestone, 'ACTIVE', 'OPEN',
				    :now, 5, :due, :admin, :now, :grant)
				""").param("id", UUID.randomUUID()).param("job", this.job).param("product", this.product).param("lan", this.lan)
			.param("milestone", this.milestone).param("now", now)
			.param("due", Timestamp.from(this.clock.instant().plus(Duration.ofDays(5)))).param("admin", assignee)
			.param("grant", UUID.randomUUID()).update();

		file(id, assignee, Role.ADMINISTRATOR).andExpect(status().isOk());
		file(id, other, Role.ADMINISTRATOR).andExpect(status().isNotFound());
		assertThat(count("SELECT count(*) FROM audit.audit_entry e JOIN audit.audit_entry_object f ON f.entry_id = e.id"
				+ " WHERE e.action = 'dispute.evidence_viewed.handover_file' AND e.actor_account_id = '" + assignee
				+ "' AND f.object_type = 'files.stored_file' AND f.object_id = '" + id + "'")).isOne();
		// The Dispute's Evidence Package lists the file beside the deliverable link.
		UUID dispute = this.jdbc.sql("SELECT id FROM dispute.dispute WHERE job_id = :job").param("job", this.job)
			.query(UUID.class).single();
		this.mvc.perform(get("/api/v1/admin/disputes/" + dispute + "/evidence/criteria").with(as(assignee, Role.ADMINISTRATOR)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].handoverId").value(handover))
			.andExpect(jsonPath("$[0].files[0].fileId").value(id))
			.andExpect(jsonPath("$[0].links[0].kind").value("DELIVERABLE"));
	}

	/**
	 * A later confirmed version whose first Milestone names {@code objects}: confirmed versions are never changed, and
	 * the latest one is in force (AD-29).
	 */
	private void inForce(int versionNo, String objects) {
		this.jdbc.sql("""
				INSERT INTO job.confirmed_agreement (job_id, version_no, draft_version_no, content, crew_usernames,
				    freeze_committed, customer_account_id, approved_at, mentor_account_id, confirmed_at)
				SELECT job_id, :no, draft_version_no, jsonb_set(content, '{milestones,0,objects}', CAST(:objects AS JSONB)),
				       crew_usernames, freeze_committed, customer_account_id, approved_at, mentor_account_id, confirmed_at
				FROM job.confirmed_agreement WHERE job_id = :job AND version_no = 1
				""").param("no", versionNo).param("objects", objects).param("job", this.job).update();
	}

	private ResultActions upload(String name, byte[] content) throws Exception {
		return this.mvc.perform(multipart("/api/v1/boards/" + this.job + "/handovers/files")
			.file(new MockMultipartFile("file", name, "application/octet-stream", content))
			.with(as(this.hung, Role.MENTOR))
			.with(csrf()));
	}

	private ResultActions handOver(UUID milestoneId, List<String> fileIds, String links) throws Exception {
		String json = "{\"milestoneId\":\"" + milestoneId + "\",\"version\":5,\"criteria\":[{\"criterionId\":\"" + this.criterion
				+ "\",\"met\":true,\"note\":\"Đã viết đủ.\"}],\"links\":" + links + ",\"fileIds\":["
				+ String.join(",", fileIds.stream().map(id -> "\"" + id + "\"").toList()) + "]}";
		return this.mvc.perform(post("/api/v1/boards/" + this.job + "/handovers").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content(json));
	}

	private ResultActions file(String fileId, UUID account, Role role) throws Exception {
		return this.mvc.perform(get("/api/v1/files/" + fileId).with(as(account, role)));
	}

	/** A gzip stream, which {@code files} knows as an archive and a handover refuses (R92). */
	private static byte[] gzip() throws java.io.IOException {
		java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
		try (java.util.zip.GZIPOutputStream out = new java.util.zip.GZIPOutputStream(bytes)) {
			out.write("ma nguon".getBytes(java.nio.charset.StandardCharsets.UTF_8));
		}
		return bytes.toByteArray();
	}

	private static String link(String kind, String url, String label) {
		return "{\"kind\":\"" + kind + "\",\"url\":\"" + url + "\",\"label\":\"" + label + "\"}";
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

	private RequestPostProcessor as(UUID account, Role role) {
		return IdentityTestSupport.signedIn(this.sessions, account, role, this.clock.instant());
	}

}
