package vn.vibefix.repo.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.job.JobBusy;
import vn.vibefix.job.JobTransitioned;
import vn.vibefix.support.IntegrationTest;

/**
 * Story 23.10a (FR-37, FR-38, D10, AD-24): the code receipt, which is the Customer's own statement that they have
 * the finished code. Its guards are the matrix's -- already recorded, the Final Merge already read back, not the
 * Customer, and no open choice with no accepted work -- and confirming it applies J9 with
 * {@code finish=SELF_DOWNLOAD}: Closed, or Cancelled when Closing was entered by a confirmed cancellation. A Job
 * already Cancelled at J10 with accepted work keeps the path, with no Final Merge card and no second deadline, until
 * its repositories are deleted. No GitHub call is made on this path: the Intermediary's link and the Setup both come
 * from vibefix's own rows.
 * <p>
 * Story 23.10b adds the two shapes with no choice left: a Job the deadline ended as {@code UNCONFIRMED}, read back
 * as that third outcome and still accepting a late receipt, which closes its {@code repo.download_before_deletion}
 * to-do; and a Cancelled Job that never had a choice row at all, which the step serves on its accepted work alone.
 */
class CodeReceiptIT extends IntegrationTest {

	private static final AtomicLong IDS = new AtomicLong(990000);

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private FinalMergeAuthorizations authorizations;

	@Autowired
	private TransactionTemplate transactions;

	@Autowired
	private ApplicationEventPublisher events;

	@Autowired
	private JobBusy busy;

	@Autowired
	private RepoPersonalData personalData;

	private UUID lan;

	private UUID hung;

	private UUID job;

	private UUID product;

	private UUID setup;

	private String intermediary;

	@BeforeEach
	void aClosingCodeJobWithAcceptedWork() {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.hung = IdentityTestSupport.insertAccount(this.jdbc, Role.MENTOR, null);
		long id = IDS.incrementAndGet();
		UUID product = this.product = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ đặt bàn Quán Mây', 'Đặt bàn.', ARRAY['LOVABLE'], :github, :name, 'User', 'main',
				    '1.0', '1.0', '1.0', now(), now())
				""").param("id", product).param("owner", this.lan).param("github", id)
			.param("name", "quan-may-" + id + "/so-dat-ban").update();
		this.job = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, mentor_account_id,
				    selected_application_id, selected_at, version, created_at, updated_at, closing_at)
				VALUES (:id, :product, :owner, 'CLOSING', 'Sửa lỗi đặt bàn', 'Lỗi', 'Đúng', 'Khách', ARRAY['BUG_FIX'],
				    'UNDER_2M', DATE '2026-12-01', '{}'::jsonb, 14, :now, :now, :mentor, :application, :now, 8, :now, :now,
				    :now)
				""").param("id", this.job).param("product", product).param("owner", this.lan).param("mentor", this.hung)
			.param("application", UUID.randomUUID()).param("now", now).update();
		this.setup = UUID.randomUUID();
		this.intermediary = "vibefix-dev/job-" + id + "-intermediary";
		this.jdbc.sql("""
				INSERT INTO repo.job_setup (id, job_id, product_id, status, source_full_name, default_branch, head_sha,
				    head_read_at, approved_sha, confirmed_at, intermediary_github_id, intermediary_name, working_github_id,
				    working_name, checked_at, intermediary_at, working_at, copied_at, started_at, finished_at)
				VALUES (:id, :job, :product, 'DONE', :source, 'main', :sha, :now, :sha, :now, :intermediaryId, :intermediary,
				    :workingId, :working, :now, :now, :now, :now, :now, :now)
				""").param("id", this.setup).param("job", this.job).param("product", product)
			.param("source", "quan-may-" + id + "/so-dat-ban").param("sha", "a".repeat(40))
			.param("intermediaryId", id + 1).param("intermediary", this.intermediary).param("workingId", id + 2)
			.param("working", "vibefix-dev/job-" + id + "-working").param("now", now).update();
		// Story 26.8: the closing choice opens only for a Job that holds accepted code.
		acceptedWork();
		this.authorizations.open(this.job);
	}

	@Test
	void theReceiptClosesTheJobWithItsOwnFinishAndIsRecordedWithWhoAndWhen() throws Exception {
		acceptedWork();

		receipt(this.lan, 8).andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"))
			.andExpect(jsonPath("$.receipt.confirmedBy").value(this.lan.toString()))
			.andExpect(jsonPath("$.receipt.confirmedAt").isNotEmpty());

		assertThat(this.jdbc.sql("""
				SELECT setup_id || ' ' || confirmed_by FROM repo.code_receipt WHERE job_id = :job
				""").param("job", this.job).query(String.class).single()).isEqualTo(this.setup + " " + this.lan);
		assertThat(jobState()).isEqualTo("CLOSED");
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM platform.event_publication WHERE event_type LIKE '%JobTransitioned'
				    AND serialized_event LIKE '%"finish":"SELF_DOWNLOAD"%'
				""").query(Long.class).single()).as("J9 records the finish fact").isPositive();
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM audit.audit_entry WHERE action = 'repo.code_receipt_recorded' AND job_id = :job
				""").param("job", this.job).query(Long.class).single()).isOne();
	}

	/**
	 * AD-28: another operation's marker refuses J9, and {@code JobLifecycle.tryApply} hides that refusal, so the
	 * command must refuse too -- nothing may commit, or the choice would be spent on a Job that never closed.
	 */
	@Test
	void anotherOperationsMarkerRefusesTheReceiptAndRecordsNothing() throws Exception {
		acceptedWork();
		this.transactions.executeWithoutResult(status -> this.busy.reserve(this.job, JobBusy.Purpose.SETTLEMENT,
				UUID.randomUUID().toString(), 8, "dispute.settlement:" + UUID.randomUUID()));

		receipt(this.lan, 8).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("JOB_BUSY"));

		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.code_receipt WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).as("the receipt rolled back with the refusal").isZero();
		assertThat(authorizationStatus()).as("and the choice is still the Customer's").isEqualTo("REQUESTED");
		assertThat(jobState()).isEqualTo("CLOSING");
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM audit.audit_entry WHERE action = 'repo.code_receipt_recorded' AND job_id = :job
				""").param("job", this.job).query(Long.class).single()).isZero();
	}

	/** FR-38: a Job whose Closing came from a confirmed cancellation ends Cancelled, with the same fact. */
	@Test
	void theReceiptEndsACancelledClosingAsCancelled() throws Exception {
		acceptedWork();
		this.jdbc.sql("""
				INSERT INTO job.cancellation_proposal (id, job_id, scope, reason, proposer, proposer_account_id, status,
				    answer_by, created_at, decided_at)
				VALUES (:id, :job, 'JOB', 'Không cần nữa', 'CUSTOMER', :lan, 'CONFIRMED', now(), now(), now())
				""").param("id", UUID.randomUUID()).param("job", this.job).param("lan", this.lan).update();

		receipt(this.lan, 8).andExpect(status().isOk());

		assertThat(jobState()).isEqualTo("CANCELLED");
	}

	/**
	 * Story 23.10b (FR-38, D10): the closing choice's deadline ended the Job as {@code UNCONFIRMED}, which the step
	 * reads back as the third outcome with the self-download still open. Confirming the receipt late is recorded,
	 * closes {@code repo.download_before_deletion}, and applies no second J9; a repeat is a conflict.
	 */
	@Test
	void aLateReceiptIsRecordedAndClosesTheDownloadTodo() throws Exception {
		acceptedWork();
		this.transactions.executeWithoutResult(status -> this.authorizations.closing(this.job));
		this.authorizations.endOf(this.job, "DEADLINE");
		this.jdbc.sql("UPDATE job.job SET state = 'CLOSED', closed_at = now() WHERE id = :id").param("id", this.job).update();
		endedUnconfirmed();
		await().atMost(Duration.ofSeconds(15)).until(() -> downloadTodos() == 1);

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.endReason").value("DEADLINE"))
			.andExpect(jsonPath("$.outcome").value("UNCONFIRMED"))
			.andExpect(jsonPath("$.choice.finalMerge").value(false))
			.andExpect(jsonPath("$.choice.selfDownload").value(true))
			.andExpect(jsonPath("$.choice.deadlineAt").doesNotExist())
			.andExpect(jsonPath("$.choice.deletionAt").isNotEmpty());
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.outcome").value("UNCONFIRMED"))
			.andExpect(jsonPath("$.receipt").doesNotExist())
			.andExpect(jsonPath("$.choice.intermediaryUrl").doesNotExist());

		receipt(this.lan, 8).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"));

		assertThat(downloadTodos()).as("the duty to fetch the code is done").isZero();
		assertThat(jobState()).as("J9 was applied once, by the deadline").isEqualTo("CLOSED");
		assertThat(notifications("repo.code_receipt_unconfirmed")).as("and nothing is said twice").isOne();
		receipt(this.lan, 8).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("CODE_RECEIPT_RECORDED"));
	}

	/**
	 * Story 23.10b (D10): a Code Job Cancelled with work already merged into the Intermediary Repository but no
	 * closing-choice row ever opened is no longer a 404 -- it never had a choice to make, so the step answers with
	 * the self-download alone, and the receipt is accepted.
	 */
	@Test
	void aCancelledJobWithNoClosingChoiceRowStillReceivesItsCode() throws Exception {
		acceptedWork();
		this.jdbc.sql("DELETE FROM repo.final_merge_authorization WHERE job_id = :job").param("job", this.job).update();
		this.jdbc.sql("UPDATE job.job SET state = 'CANCELLED', cancelled_at = now() WHERE id = :id")
			.param("id", this.job)
			.update();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(this.job.toString()))
			.andExpect(jsonPath("$.status").value("ENDED"))
			.andExpect(jsonPath("$.endReason").doesNotExist())
			.andExpect(jsonPath("$.outcome").doesNotExist())
			.andExpect(jsonPath("$.merge").doesNotExist())
			.andExpect(jsonPath("$.choice.finalMerge").value(false))
			.andExpect(jsonPath("$.choice.selfDownload").value(true))
			.andExpect(jsonPath("$.choice.download").value(true))
			.andExpect(jsonPath("$.choice.deadlineAt").doesNotExist())
			// Story 26.8: the link is for a Customer who reads the repository on GitHub, and this one never did.
			.andExpect(jsonPath("$.choice.intermediaryUrl").doesNotExist());

		receipt(this.lan, 8).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"));

		assertThat(jobState()).as("no J9 is left to apply").isEqualTo("CANCELLED");
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.code_receipt WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).isOne();
		// The receipt is the Customer's own record: reading the step again must still show it, although there is
		// nothing left to fetch and so no other reason to serve a Job with no row.
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"))
			.andExpect(jsonPath("$.receipt.confirmedBy").value(this.lan.toString()))
			.andExpect(jsonPath("$.choice.selfDownload").value(false));
	}

	/** A Job with neither a closing-choice row nor work left to fetch has no step at all. */
	@Test
	void aJobWithNeitherARowNorWorkToFetchIsNotFound() throws Exception {
		noAcceptedWork();
		this.jdbc.sql("DELETE FROM repo.final_merge_authorization WHERE job_id = :job").param("job", this.job).update();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isNotFound());
	}

	/** The step with no row belongs to an ended Job: a running one has no closure to read, work accepted or not. */
	@Test
	void anActiveJobWithAcceptedWorkAndNoRowIsNotFound() throws Exception {
		acceptedWork();
		this.jdbc.sql("DELETE FROM repo.final_merge_authorization WHERE job_id = :job").param("job", this.job).update();
		this.jdbc.sql("UPDATE job.job SET state = 'ACTIVE', closing_at = NULL WHERE id = :id").param("id", this.job).update();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isNotFound());
	}

	/** The repositories are gone and nothing was confirmed: a Job with no row has nothing left to answer with. */
	@Test
	void aNoRowJobWhoseIntermediaryIsDeletedIsNotFound() throws Exception {
		acceptedWork();
		this.jdbc.sql("DELETE FROM repo.final_merge_authorization WHERE job_id = :job").param("job", this.job).update();
		this.jdbc.sql("UPDATE job.job SET state = 'CANCELLED', cancelled_at = now() WHERE id = :id")
			.param("id", this.job)
			.update();
		this.jdbc.sql("UPDATE repo.job_setup SET deleted_at = now() WHERE id = :id").param("id", this.setup).update();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isNotFound());
	}

	/** D10: a Job Cancelled at J10 with accepted work keeps the self-download alone, until the repositories go. */
	@Test
	void aCancelledJobWithAcceptedWorkKeepsTheSelfDownloadAlone() throws Exception {
		acceptedWork();
		this.authorizations.endOf(this.job, "CANCELLED");
		this.jdbc.sql("UPDATE job.job SET state = 'CANCELLED', cancelled_at = now() WHERE id = :id")
			.param("id", this.job)
			.update();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.status").value("ENDED"))
			.andExpect(jsonPath("$.endReason").value("CANCELLED"))
			.andExpect(jsonPath("$.choice.finalMerge").value(false))
			.andExpect(jsonPath("$.choice.selfDownload").value(true))
			.andExpect(jsonPath("$.choice.deadlineAt").doesNotExist());
		receipt(this.lan, 8).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"));

		assertThat(jobState()).as("no J9 is left to apply").isEqualTo("CANCELLED");
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.code_receipt WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).isOne();
	}

	/** The repositories are deleted: there is nothing left to download, so nothing left to confirm. */
	@Test
	void aDeletedIntermediaryClosesTheSelfDownload() throws Exception {
		acceptedWork();
		this.jdbc.sql("UPDATE repo.job_setup SET deleted_at = now() WHERE id = :id").param("id", this.setup).update();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.choice.selfDownload").value(false))
			.andExpect(jsonPath("$.choice.download").value(false))
			.andExpect(jsonPath("$.choice.intermediaryUrl").doesNotExist());
		receipt(this.lan, 8).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("NO_CLOSING_CHOICE_OPEN"));
	}

	/** The choice belongs to Closing: an Active Job with a proposal open has nothing to receive yet. */
	@Test
	void anActiveJobHasNoClosingChoiceToConfirm() throws Exception {
		acceptedWork();
		this.jdbc.sql("UPDATE job.job SET state = 'ACTIVE', closing_at = NULL WHERE id = :id").param("id", this.job).update();

		receipt(this.lan, 8).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("NO_CLOSING_CHOICE_OPEN"));
	}

	/** A Job whose closing choice ended with no accepted work: the Intermediary holds nothing the Customer accepted. */
	@Test
	void aJobWithoutAcceptedWorkHasNothingToConfirm() throws Exception {
		noAcceptedWork();
		this.authorizations.endOf(this.job, "DEADLINE");

		receipt(this.lan, 8).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("NO_CLOSING_CHOICE_OPEN"));
	}

	/** The receipt is the Customer's own statement: nobody else may make it, and the Mentor finds no command. */
	@Test
	void onlyTheCustomerConfirmsTheReceipt() throws Exception {
		acceptedWork();

		receipt(this.hung, 8).andExpect(status().isNotFound());

		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.code_receipt WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).isZero();
	}

	/** AD-24: the receipt names an account, so an erasure takes it, and a Product deletion takes it with its Setup. */
	@Test
	void anErasureAndAProductDeletionBothTakeTheReceipt() throws Exception {
		acceptedWork();
		receipt(this.lan, 8).andExpect(status().isOk());
		assertThat(receipts()).isOne();

		this.transactions.executeWithoutResult(status -> this.personalData.eraseAccount(this.lan));

		assertThat(receipts()).as("nothing in it to anonymize: it says only who confirmed, and when").isZero();

		this.jdbc.sql("""
				INSERT INTO repo.code_receipt (job_id, setup_id, confirmed_by, confirmed_at)
				VALUES (:job, :setup, :by, now())
				""").param("job", this.job).param("setup", this.setup).param("by", this.hung).update();
		this.transactions.executeWithoutResult(status -> this.personalData.deleteProduct(this.product));

		assertThat(receipts()).as("the Setup's foreign key does not block the Product's deletion").isZero();
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.job_setup WHERE id = :id").param("id", this.setup)
			.query(Long.class).single()).isZero();
	}

	/**
	 * EXPERIENCE.md's Deadline chip: the choice's deadline warns inside 48 h, and the server decides that, so the
	 * chip cannot read the clock itself.
	 */
	@Test
	void theChoicesDeadlineWarnsOnlyInsideFortyEightHours() throws Exception {
		acceptedWork();
		this.transactions.executeWithoutResult(status -> this.authorizations.closing(this.job));

		this.clock.advance(Duration.ofDays(7).minus(CodeReceipts.SOON).minusMinutes(1));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.choice.deadlineAt").isNotEmpty())
			.andExpect(jsonPath("$.choice.near").value(false));

		this.clock.advance(Duration.ofMinutes(2));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.choice.near").value(true));
	}

	/** The deadline runs while the Job is Closing: once it ends, the chip has no date left to warn about. */
	@Test
	void anEndedJobReportsNoDeadline() throws Exception {
		acceptedWork();
		this.transactions.executeWithoutResult(status -> this.authorizations.closing(this.job));
		receipt(this.lan, 8).andExpect(status().isOk());

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.choice.deadlineAt").doesNotExist())
			.andExpect(jsonPath("$.choice.near").value(false));
	}

	// Story 26.8 (R95, FR-37): the closing choice opens for a Job that holds accepted code, with or without a linked
	// repository. A Job with a Working Repository and no accepted code has nothing to receive, so it gets no choice
	// and ends at once.

	@Autowired
	private CodeReceipts receipts;

	@Autowired
	private FinalMerges merges;

	@Autowired
	private org.springframework.context.ApplicationContext context;

	@Autowired
	private vn.vibefix.timers.internal.DeadlinePoller poller;

	/**
	 * The fixture's Job as one that started from the platform's own commit (Story 26.7): its Product has no linked
	 * repository, its Setup copied no Source, and no closing choice is open yet. It keeps its accepted code.
	 */
	private void noLinkedRepository() {
		noChoiceRow();
		vn.vibefix.support.TestProducts.unlink(this.jdbc, this.product);
		this.jdbc.sql("""
				UPDATE repo.job_setup SET seeded = TRUE, source_full_name = NULL, checked_at = NULL, confirmed_at = NULL
				WHERE id = :id
				""").param("id", this.setup).update();
	}

	/** The Job's Deadlines of the kind that ends a Closing Job with no closing choice, as {@code generation status}. */
	private java.util.List<String> closingDeadlines() {
		return this.jdbc.sql("""
				SELECT generation || ' ' || status FROM timers.deadline WHERE kind = 'repo.closing_without_choice' AND job_id = :job
				ORDER BY generation
				""").param("job", this.job).query(String.class).list();
	}

	/**
	 * R95: a Job with repositories, accepted code and no linked repository gets the closing choice's own row at J8,
	 * with no Source Repository: the same deadline, to-do and reminder, the self-download and "Tải mã về máy", and no
	 * Final Merge. Its deadline ends the Job as it ends a linked one.
	 */
	@Test
	void aClosingJobWithNoLinkedRepositoryGetsTheChoiceWithNoRepository() throws Exception {
		noLinkedRepository();

		j8();
		await().atMost(Duration.ofSeconds(15)).until(() -> openChoicesWithDeadline() == 1);

		assertThat(this.jdbc.sql("""
				SELECT repository_github_id IS NULL AND repository_name IS NULL FROM repo.final_merge_authorization
				WHERE job_id = :job
				""").param("job", this.job).query(Boolean.class).single()).as("the row names no Source Repository").isTrue();
		assertThat(closingDeadlines()).as("the choice's own deadline ends this Job").isEmpty();
		assertThat(deadlines(FinalMergeDeadline.KEY, "PENDING")).isOne();
		assertThat(deadlines(ReceiveCodeReminder.KEY, "PENDING")).isOne();
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM notification.todo WHERE todo_key = 'repo.receive_code' AND account_id = :id
				    AND closed_at IS NULL
				""").param("id", this.lan).query(Long.class).single()).isOne();
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).as("there is nothing a Final Merge could push to").isZero();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("REQUESTED"))
			.andExpect(jsonPath("$.repository").value(""))
			.andExpect(jsonPath("$.merge").doesNotExist())
			.andExpect(jsonPath("$.choice.finalMerge").value(false))
			.andExpect(jsonPath("$.choice.selfDownload").value(true))
			.andExpect(jsonPath("$.choice.download").value(true))
			.andExpect(jsonPath("$.choice.deadlineAt").isNotEmpty())
			.andExpect(jsonPath("$.choice.near").value(false));
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).as("the Customer's read prepared none either").isZero();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.choice.deadlineAt").isNotEmpty())
			.andExpect(jsonPath("$.choice.download").value(false));

		this.clock.advance(Duration.ofDays(7).plusMinutes(1));
		this.poller.runDue();

		assertThat(jobState()).as("J9 applied, unconfirmed").isEqualTo("CLOSED");
		assertThat(this.jdbc.sql("SELECT status || ' ' || end_reason FROM repo.final_merge_authorization WHERE job_id = :job")
			.param("job", this.job).query(String.class).single()).isEqualTo("ENDED DEADLINE");
		await().atMost(Duration.ofSeconds(15)).until(() -> downloadTodos() == 1);
		assertThat(notifications("repo.code_receipt_unconfirmed")).isOne();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.outcome").value("UNCONFIRMED"))
			.andExpect(jsonPath("$.choice.selfDownload").value(true))
			.andExpect(jsonPath("$.choice.download").value(true))
			.andExpect(jsonPath("$.choice.deadlineAt").doesNotExist())
			.andExpect(jsonPath("$.choice.deletionAt").isNotEmpty());
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.outcome").value("UNCONFIRMED"));
		// The late receipt stays, as for any Job the deadline ended (Story 23.10b).
		long version = this.jdbc.sql("SELECT version FROM job.job WHERE id = :id").param("id", this.job).query(Long.class)
			.single();
		receipt(this.lan, version).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"));
		assertThat(downloadTodos()).isZero();
	}

	/**
	 * FR-37, FR-21: a Job with repositories in which no handover that names code was merged has nothing to receive. No
	 * choice is offered and no receipt is expected, with or without a linked repository: J8 opens no row, and the Job
	 * ends at once as {@code NO_CODE}, with no notice that the Customer confirmed nothing and nothing to fetch.
	 */
	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(booleans = { true, false })
	void aClosingJobWithNoAcceptedCodeGetsNoChoiceAndEndsAtOnce(boolean linked) throws Exception {
		noAcceptedWork();
		noChoiceRow();
		if (!linked) {
			noLinkedRepository();
		}

		j8();
		await().atMost(Duration.ofSeconds(15)).until(() -> closingDeadlines().size() == 1);

		assertThat(closingDeadlines()).containsExactly("nothing PENDING");
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.final_merge_authorization WHERE job_id = :job")
			.param("job", this.job).query(Long.class).single()).as("no choice is offered").isZero();
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).isZero();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isNotFound());
		receipt(this.lan, 8).andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("NO_CLOSING_CHOICE_OPEN"));

		assertThat(this.poller.runDue()).as("there is no code to wait for").isOne();

		assertThat(jobState()).isEqualTo("CLOSED");
		assertThat(closingDeadlines()).containsExactly("nothing FIRED");
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM platform.event_publication WHERE event_type LIKE '%JobTransitioned'
				    AND serialized_event LIKE '%"finish":"NO_CODE"%' AND serialized_event LIKE :job
				""").param("job", "%" + this.job + "%").query(Long.class).single()).as("J9 records why, to each listener").isPositive();
		// The repositories are still deleted on schedule; that listener has run once its Deadline is there.
		await().atMost(Duration.ofSeconds(15)).until(() -> deadlines(RepositoryDeletion.KEY, "PENDING") == 1);
		assertThat(downloadTodos()).as("nothing to fetch").isZero();
		assertThat(notifications("repo.code_receipt_unconfirmed")).isZero();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isNotFound());
	}

	/**
	 * A merge recorded only after J8 is still the Customer's to receive: the daily reconciliation may read a merge that
	 * failed as merged, and records it then ({@code HandoverBranches.merged}). The Deadline that would have ended the
	 * Job finds the code and opens the closing choice instead, with its whole period.
	 */
	@Test
	void codeRecordedAfterJ8OpensTheChoiceInsteadOfEndingTheJob() {
		noAcceptedWork();
		noChoiceRow();
		this.transactions.executeWithoutResult(status -> this.receipts.closing(this.job, UUID.randomUUID()));
		acceptedWork();

		assertThat(this.poller.runDue()).isOne();

		assertThat(jobState()).as("not ended").isEqualTo("CLOSING");
		assertThat(closingDeadlines()).containsExactly("nothing FIRED");
		assertThat(openChoicesWithDeadline()).isOne();
		assertThat(deadlines(FinalMergeDeadline.KEY, "PENDING")).isOne();
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.final_merge WHERE job_id = :job AND status = 'CHECKING'")
			.param("job", this.job).query(Long.class).single()).as("a linked Job's Final Merge is checked, as at J8").isOne();
	}

	/**
	 * Story 26.7 scheduled this kind of Deadline for the end of the period of a Job with no linked repository, and Story
	 * 26.8's migration makes those rows due. One that fires on a Job with accepted code opens its closing choice.
	 */
	@Test
	void aDeadlineStory267ScheduledOpensTheChoiceWhenItFires() {
		noLinkedRepository();
		this.transactions.executeWithoutResult(status -> this.context.getBean(vn.vibefix.timers.Deadlines.class)
			.schedule(new vn.vibefix.timers.DeadlineRequest(ClosingWithoutChoiceDeadline.KEY, this.job, "window", this.job,
					this.clock.instant())));

		assertThat(this.poller.runDue()).isOne();

		assertThat(jobState()).isEqualTo("CLOSING");
		assertThat(closingDeadlines()).containsExactly("window FIRED");
		assertThat(openChoicesWithDeadline()).isOne();
		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).isZero();
	}

	@Test
	void theCustomersReceiptEndsAJobWithNoLinkedRepositoryBeforeItsDeadline() throws Exception {
		noLinkedRepository();
		this.transactions.executeWithoutResult(status -> this.authorizations.closing(this.job));

		receipt(this.lan, 8).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("SELF_DOWNLOAD"));

		assertThat(jobState()).isEqualTo("CLOSED");
		assertThat(authorizationStatus()).isEqualTo("USED");
		this.clock.advance(Duration.ofDays(7).plusMinutes(1));
		this.poller.runDue();
		assertThat(deadlines(FinalMergeDeadline.KEY, "OBSOLETE")).as("nothing is left to end").isOne();
		assertThat(notifications("repo.code_receipt_unconfirmed")).isZero();
	}

	/** A choice with no Source Repository never prepares a Final Merge, and none can be set going. */
	@Test
	void noFinalMergeIsPreparedOrConfirmedWithoutASourceRepository() throws Exception {
		noLinkedRepository();
		this.transactions.executeWithoutResult(status -> {
			this.authorizations.closing(this.job);
			this.merges.prepare(this.job);
		});

		assertThat(this.jdbc.sql("SELECT count(*) FROM repo.final_merge WHERE job_id = :job").param("job", this.job)
			.query(Long.class).single()).isZero();
		this.mvc.perform(post("/api/v1/jobs/" + this.job + "/final-merge/confirm").with(as(this.lan, Role.CUSTOMER))
			.with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"agreed\":true}"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.reason").value("FINAL_MERGE_NOT_READY"));
	}

	/** R95: the closure proposal opens the choice, and its to-do, only for a Job that holds accepted code. */
	@Test
	void theClosureProposalOpensTheChoiceOnlyForAJobWithAcceptedCode() {
		noChoiceRow();
		noAcceptedWork();
		this.jdbc.sql("UPDATE job.job SET state = 'ACTIVE', closing_at = NULL WHERE id = :id").param("id", this.job).update();

		assertThat(this.authorizations.open(this.job)).as("nothing to receive, nothing to choose").isEmpty();

		acceptedWork();
		assertThat(this.authorizations.open(this.job)).isPresent();
		assertThat(authorizationStatus()).isEqualTo("REQUESTED");
	}

	/**
	 * R84, Story 26.8: the Intermediary Repository's link is for a Customer who reads it on GitHub, which an accepted
	 * grant of theirs says: "Xem mã trên GitHub" is on and its invitation accepted. Everybody else downloads.
	 */
	@Test
	void theIntermediaryLinkShowsOnlyToACustomerWhoReadsItOnGitHub() throws Exception {
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.choice.download").value(true))
			.andExpect(jsonPath("$.choice.intermediaryUrl").doesNotExist());

		UUID grant = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO repo.job_grant (id, job_id, product_id, account_id, role, github_login, repository_github_id,
				    repository_name, crew_change, status, accepted_at, created_at)
				VALUES (:id, :job, :product, :customer, 'CUSTOMER', 'lan', 2, :name, false, 'ACCEPTED', now(), now())
				""").param("id", grant).param("job", this.job).param("product", this.product).param("customer", this.lan)
			.param("name", this.intermediary).update();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.choice.intermediaryUrl").value("https://github.com/" + this.intermediary));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.choice.intermediaryUrl").doesNotExist());

		// "Xem mã trên GitHub" turned off revokes the grant, and the link goes with it.
		this.jdbc.sql("UPDATE repo.job_grant SET status = 'REVOKED', revoked_at = now() WHERE id = :id").param("id", grant)
			.update();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.choice.download").value(true))
			.andExpect(jsonPath("$.choice.intermediaryUrl").doesNotExist());
	}

	/** Another operation's marker holds the ending back, and the next poll finds it again (AD-28). */
	@Test
	void aBusyJobWithNoCodeEndsOnceItsMarkerIsReleased() {
		noAcceptedWork();
		noChoiceRow();
		this.transactions.executeWithoutResult(status -> this.receipts.closing(this.job, UUID.randomUUID()));
		this.transactions.executeWithoutResult(
				status -> this.busy.reserve(this.job, JobBusy.Purpose.SETTLEMENT, null, 8, "payment.settlement:test"));

		assertThat(this.poller.runDue()).isOne();
		assertThat(jobState()).isEqualTo("CLOSING");
		assertThat(closingDeadlines()).containsExactly("nothing PENDING");

		this.transactions.executeWithoutResult(status -> this.busy.release(this.job, "payment.settlement:test"));
		// A re-armed Deadline is due again one poll later.
		this.clock.advance(Duration.ofMinutes(10));
		assertThat(this.poller.runDue()).isOne();
		assertThat(jobState()).isEqualTo("CLOSED");
	}

	/**
	 * A Dispute's decision applies J8 while the Job is still frozen and thaws it in its next step. The Deadline
	 * scheduled meanwhile starts paused, and the thaw resumes it. (That the listener schedules under the Job row lock,
	 * so that it cannot land after that thaw, is the next test's.)
	 */
	@Test
	void aJobFrozenAtJ8GetsItsDeadlinePausedAndTheThawResumesIt() {
		noAcceptedWork();
		noChoiceRow();
		vn.vibefix.timers.Deadlines deadlines = this.context.getBean(vn.vibefix.timers.Deadlines.class);
		Timestamp frozen = Timestamp.from(this.clock.instant());
		this.jdbc.sql("UPDATE job.job SET frozen_at = :at WHERE id = :id").param("at", frozen).param("id", this.job).update();
		this.jdbc.sql("INSERT INTO timers.frozen_job (job_id, frozen_at) VALUES (:job, :at)").param("job", this.job)
			.param("at", frozen).update();

		this.transactions.executeWithoutResult(status -> this.receipts.closing(this.job, UUID.randomUUID()));
		assertThat(closingDeadlines()).containsExactly("nothing PAUSED");
		assertThat(this.poller.runDue()).as("a paused Deadline is not due").isZero();

		this.clock.advance(Duration.ofDays(2));
		this.transactions.executeWithoutResult(status -> {
			this.jdbc.sql("UPDATE job.job SET frozen_at = NULL WHERE id = :id").param("id", this.job).update();
			deadlines.unfreeze(this.job);
		});
		assertThat(closingDeadlines()).containsExactly("nothing PENDING");
		assertThat(this.poller.runDue()).isOne();
		assertThat(jobState()).isEqualTo("CLOSED");
	}

	/**
	 * J8's listener schedules under the Job row lock (AD-4), so it cannot write a paused Deadline after a thaw that
	 * holds that lock has resumed the paused ones. While another transaction holds the Job row the listener writes
	 * nothing.
	 */
	@Test
	void j8SchedulesUnderTheJobRowLock() throws Exception {
		noAcceptedWork();
		noChoiceRow();
		java.util.concurrent.CountDownLatch locked = new java.util.concurrent.CountDownLatch(1);
		java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
		Thread holder = new Thread(() -> this.transactions.executeWithoutResult(status -> {
			this.jdbc.sql("SELECT id FROM job.job WHERE id = :id FOR UPDATE").param("id", this.job).query(UUID.class).single();
			locked.countDown();
			try {
				release.await(30, java.util.concurrent.TimeUnit.SECONDS);
			}
			catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
			}
		}));
		holder.start();
		try {
			assertThat(locked.await(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
			j8();
			// Not a sleep: the listener's own session is seen waiting for the row, so a listener that took no lock, and
			// so never waits, fails here instead of passing because it was slow to start.
			await().atMost(Duration.ofSeconds(15)).until(() -> this.jdbc.sql("""
					SELECT count(*) FROM pg_stat_activity
					WHERE wait_event_type = 'Lock' AND query ILIKE '%job.job%' AND query ILIKE '%FOR UPDATE%'
					""").query(Long.class).single() >= 1);
			assertThat(closingDeadlines()).as("the listener waits for the Job row").isEmpty();
		}
		finally {
			release.countDown();
			holder.join(15000);
		}
		await().atMost(Duration.ofSeconds(15)).until(() -> closingDeadlines().size() == 1);
	}

	/**
	 * A row the rule before Story 26.8 opened at the closure proposal of a Job that holds no accepted code: J8 ends it,
	 * with its to-do, and the Job ends as one with no code, with no seven days of a choice that offers nothing.
	 */
	@Test
	void aRowOfTheEarlierRuleWithNoAcceptedCodeEndsAtJ8() throws Exception {
		noAcceptedWork();
		assertThat(authorizationStatus()).as("the fixture's row is open").isEqualTo("REQUESTED");

		j8();
		await().atMost(Duration.ofSeconds(15)).until(() -> closingDeadlines().size() == 1);

		assertThat(this.jdbc.sql("SELECT status || ' ' || end_reason FROM repo.final_merge_authorization WHERE job_id = :job")
			.param("job", this.job).query(String.class).single()).isEqualTo("ENDED NO_CODE");
		assertThat(deadlines(FinalMergeDeadline.KEY, "PENDING")).isZero();
		assertThat(this.jdbc.sql("""
				SELECT count(*) FROM notification.todo WHERE todo_key = 'repo.receive_code' AND account_id = :id
				    AND closed_at IS NULL
				""").param("id", this.lan).query(Long.class).single()).isZero();
		assertThat(this.poller.runDue()).isOne();
		assertThat(jobState()).isEqualTo("CLOSED");
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/final-merge").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.outcome").doesNotExist())
			.andExpect(jsonPath("$.choice.finalMerge").value(false))
			.andExpect(jsonPath("$.choice.selfDownload").value(false))
			.andExpect(jsonPath("$.choice.download").value(false));
	}

	/** A Job with accepted code keeps its closing choice and gets no Deadline of the other kind. */
	@Test
	void aJobWithAcceptedCodeGetsNoDeadlineOfThatKind() {
		this.transactions.executeWithoutResult(status -> {
			assertThat(this.authorizations.closing(this.job)).isTrue();
			this.receipts.closing(this.job, UUID.randomUUID());
		});

		assertThat(closingDeadlines()).isEmpty();
		assertThat(deadlines(FinalMergeDeadline.KEY, "PENDING")).isOne();
	}

	private long receipts() {
		return this.jdbc.sql("SELECT count(*) FROM repo.code_receipt WHERE job_id = :job")
			.param("job", this.job)
			.query(Long.class)
			.single();
	}

	/** What J9 published when the closing choice's deadline ended the Job with neither path taken (Story 23.10b). */
	private void endedUnconfirmed() {
		this.transactions.executeWithoutResult(status -> this.events.publishEvent(new JobTransitioned(UUID.randomUUID(),
				UUID.randomUUID(), this.job, "J9", "SYSTEM", "CLOSING", "CLOSED", 8, 1, Map.of("finish", "UNCONFIRMED"))));
	}

	private long downloadTodos() {
		return this.jdbc.sql("""
				SELECT count(*) FROM notification.todo WHERE todo_key = 'repo.download_before_deletion'
				    AND account_id = :id AND closed_at IS NULL
				""").param("id", this.lan).query(Long.class).single();
	}

	private long notifications(String type) {
		return this.jdbc.sql("SELECT count(*) FROM notification.notification WHERE type = :type AND account_id = :id")
			.param("type", type)
			.param("id", this.lan)
			.query(Long.class)
			.single();
	}

	/**
	 * One accepted handover merged into the Intermediary default branch: the code the Customer may take. The fixture
	 * holds one already; a test names it again where it is what the test is about.
	 */
	private void acceptedWork() {
		this.jdbc.sql("""
				INSERT INTO repo.handover_merge (job_id, pull_number, handover_sha, head_after, merged_at)
				VALUES (:job, 1, :sha, :sha, :now)
				ON CONFLICT DO NOTHING
				""").param("job", this.job).param("sha", "b".repeat(40))
			.param("now", Timestamp.from(this.clock.instant())).update();
	}

	/** The fixture's Job with no handover merged: there is no code of the Customer's in the Intermediary Repository. */
	private void noAcceptedWork() {
		this.jdbc.sql("DELETE FROM repo.handover_merge WHERE job_id = :job").param("job", this.job).update();
	}

	/** The fixture's Job with no closing-choice row and no to-do of one, as before anything opened one. */
	private void noChoiceRow() {
		this.authorizations.endOf(this.job, "PROPOSAL_ENDED");
		this.jdbc.sql("DELETE FROM repo.final_merge_authorization WHERE job_id = :job").param("job", this.job).update();
	}

	/** J8, as {@code job} publishes it. */
	private void j8() {
		this.transactions.executeWithoutResult(status -> this.events.publishEvent(new JobTransitioned(UUID.randomUUID(),
				UUID.randomUUID(), this.job, "J8", "USER", "ACTIVE", "CLOSING", 8, 1, Map.of())));
	}

	/** The Job's open closing-choice rows that have their deadline, which J8 sets. */
	private long openChoicesWithDeadline() {
		return this.jdbc.sql("""
				SELECT count(*) FROM repo.final_merge_authorization
				WHERE job_id = :job AND status = 'REQUESTED' AND deadline_at IS NOT NULL
				""").param("job", this.job).query(Long.class).single();
	}

	private long deadlines(String kind, String status) {
		return this.jdbc.sql("SELECT count(*) FROM timers.deadline WHERE kind = :kind AND job_id = :job AND status = :status")
			.param("kind", kind).param("job", this.job).param("status", status).query(Long.class).single();
	}

	private ResultActions receipt(UUID account, long version) throws Exception {
		Role role = account.equals(this.lan) ? Role.CUSTOMER : Role.MENTOR;
		return this.mvc.perform(post("/api/v1/jobs/" + this.job + "/code-receipt").with(as(account, role)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"confirmed\":true,\"version\":" + version + "}"));
	}

	private String jobState() {
		return this.jdbc.sql("SELECT state FROM job.job WHERE id = :id").param("id", this.job).query(String.class).single();
	}

	private String authorizationStatus() {
		return this.jdbc.sql("SELECT status FROM repo.final_merge_authorization WHERE job_id = :job")
			.param("job", this.job)
			.query(String.class)
			.single();
	}

	private RequestPostProcessor as(UUID account, Role role) {
		return IdentityTestSupport.signedIn(this.sessions, account, role, this.clock.instant());
	}

}
