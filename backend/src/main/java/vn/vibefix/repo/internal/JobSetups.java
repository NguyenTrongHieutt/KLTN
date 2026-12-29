package vn.vibefix.repo.internal;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.audit.AuditActor;
import vn.vibefix.audit.AuditEntry;
import vn.vibefix.audit.AuditLog;
import vn.vibefix.audit.AuditObject;
import vn.vibefix.github.PlatformRepositories.PlatformRepository;
import vn.vibefix.job.JobActivation;
import vn.vibefix.job.JobBusy;
import vn.vibefix.job.JobBusy.BusyJob;
import vn.vibefix.job.JobRules;
import vn.vibefix.job.JobTransitioned;
import vn.vibefix.notification.Audience;
import vn.vibefix.notification.NotificationRequest;
import vn.vibefix.notification.Notifications;
import vn.vibefix.notification.Recipient;
import vn.vibefix.notification.TodoRequest;
import vn.vibefix.notification.Todos;
import vn.vibefix.operations.ExternalOperations;
import vn.vibefix.operations.OperationCompleted;
import vn.vibefix.operations.OperationRequest;
import vn.vibefix.operations.OperationStatus;
import vn.vibefix.product.ProductSources;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.IdGenerator;
import vn.vibefix.shared.ProcessedEvents;
import vn.vibefix.timers.Deadlines;

/**
 * J7's Setup stage (FR-18, AD-5, AD-11, AD-28, R4, R6, Story 23.6b, Story 23.11a): one {@code repo.job_setup} row per
 * attempt, in two stages, for a Code Job and for an Assessment Job alike. A Code Job's attempt makes two private
 * repositories and leaves J7 to Verify; an assessment attempt ({@link Setup#assessment()}) makes the Intermediary
 * alone, read-only, invites everyone to read it, and applies J7 itself as soon as that one copy reads back, without
 * waiting for a single acceptance (Story 23.11b).
 * <ol>
 * <li>Waiting for the Customer, with no busy marker: J6 starts the first attempt as {@code CONFIRMING}
 * and requests its {@value #OPERATION} operation, keyed by the attempt, which checks the Source App and
 * {@code vibefix.yml} again, reads the default branch's head, opens {@value #CONFIRM_TODO} for the Customer and tells
 * them with {@value #CONFIRMATION_DUE}. The marker is not held meanwhile: the Customer may take days.</li>
 * <li>The copy, under the marker: the Customer's self-confirmation of the current head (N-32), recorded in
 * {@code repo.source_confirmation} and audited, makes the attempt {@code RUNNING}, reserves the marker with purpose
 * {@code JOB_SETUP}, and requests the copy stage, an operation of the same type keyed by the confirmation.</li>
 * </ol>
 * A Job with a Working Repository whose Product has no linked repository has a third shape, the seeded attempt
 * ({@link Setup#seeded()}, R87, Story 26.7): there is no Source to check and nothing for the Customer to confirm, so
 * J6 starts it {@code RUNNING} under the marker, and its one operation, keyed by the attempt, creates both
 * repositories and starts them from one commit of the platform's own. From there it is a Code Job's attempt: the
 * Invitations stage, then Verify.
 * <p>
 * Every resolution (done, blocked, failed) releases the marker in its own transaction; a block also tells the
 * Customer and the Mentor why, and the Customer may start a new attempt. A head that moved after the confirmation
 * (the exchange's refusal {@code sha}) sends the attempt back to waiting, with the new head; the earlier confirmation
 * stays recorded. Each step is audited.
 */
@Component
class JobSetups {

	static final String OPERATION = "repo.job_setup";

	static final String START_BLOCKED = "repo.job_start_blocked";

	/** The Customer's to-do while the Setup waits for their self-confirmation (UX-DR118). */
	static final String CONFIRM_TODO = "repo.confirm_source_clean";

	/** The Customer is asked to self-confirm the head (UX-DR118). */
	static final String CONFIRMATION_DUE = "repo.self_confirmation_due";

	/** The exchange's refusal of a copy whose head moved after the confirmation (AD-44), which waits for a new one. */
	static final String HEAD_MOVED = "sha";

	/**
	 * The step tracker's steps (UX-DR114), in EXPERIENCE.md's order: the Source checked, the Customer's
	 * self-confirmation, the private repositories created, the copy on the Customer's GitHub Actions, then the
	 * invitations and Verify (Story 7.3). An Assessment Job stops after the invitations (R6, Story 23.11b): it invites
	 * everyone to read its one copy, which never gates its start, and nobody is ever raised to write, so it has no
	 * Verify step.
	 */
	enum Step {

		CHECK, CONFIRM, REPOSITORIES, COPY, INVITE, VERIFY;

		/**
		 * The steps of one shape, in order: an assessment Setup ends at the read invitations, with no Verify; a seeded
		 * one (R87, Story 26.7) has no Source to check, confirm or copy, and its repositories step covers their first
		 * commit.
		 */
		static List<Step> of(boolean assessment, boolean seeded) {
			if (seeded) {
				return List.of(REPOSITORIES, INVITE, VERIFY);
			}
			return assessment ? List.of(CHECK, CONFIRM, REPOSITORIES, COPY, INVITE) : List.of(values());
		}

	}

	/**
	 * Why a Setup stopped (FR-18): {@code product}'s Source checks, through the Source App since Story 23.5, and
	 * Setup's own: the published {@code vibefix.yml} is too old to copy to one repository (Story 23.11a), the exchange
	 * refused the copy run, it kept failing, or the Customer's Actions minutes ran out (Story 23.6b).
	 */
	enum Block {

		SOURCE_APP_MISSING, SOURCE_APP_WRONG_REPOSITORY, WORKFLOW_MISSING, WORKFLOW_MISMATCH, NO_ADMIN_PERMISSION,

		/**
		 * R6: the Source's {@code vibefix.yml} is an accepted version published before the one-repository copy, whose
		 * input check refuses an empty {@code working}, so an Assessment Job's copy cannot run. Only an assessment
		 * attempt ever sees it; a Code Job's two-repository copy runs on that version as before. The Customer
		 * re-publishes the file and tries again. Its Problem Details name is {@link RepoReason#WORKFLOW_TOO_OLD}.
		 */
		WORKFLOW_TOO_OLD,

		EXCHANGE_REFUSED, RUN_FAILED, ACTIONS_QUOTA,

		/**
		 * R87 (Story 26.7): a seeded attempt could not start both repositories from one commit before its retries ran
		 * out. Only a seeded attempt ever sees it; the Customer tries again, and an Administrator's retry resumes it.
		 */
		SEED_FAILED

	}

	/**
	 * One attempt, as its row holds it.
	 * @param assessment the Job is an Assessment Job (R6): one private read-only Intermediary, no Working Repository
	 * in any column, and J7 as soon as the copy reads back
	 * @param headSha the default branch's head the Customer is asked to confirm, as last read
	 * @param approvedSha the head the Customer confirmed, which the copy copies
	 * @param confirmationId the confirmation the copy runs for, which keys its operation and its marker
	 * @param intermediaryAt when the Intermediary Repository was created and read back for this copy
	 * @param workingAt when the Working Repository was
	 * @param correlationId the exchange correlation of the copy run dispatched last
	 * @param runStatus that run's {@code QUEUED}, {@code IN_PROGRESS} or {@code COMPLETED}, as last read
	 * @param runConclusion its conclusion, or {@code timed_out} when vibefix stopped waiting for it
	 * @param exchangeReason the exchange's refusal: of a block {@code EXCHANGE_REFUSED}, or {@code sha} while waiting
	 * @param copiedAt when every repository of this attempt read back at {@code approvedSha}: both for a Code Job, the
	 * Intermediary alone for an Assessment Job
	 * @param customerRead "Xem mã trên GitHub" (R84, Story 26.6): whether the Customer reads the Intermediary Repository;
	 * the latest attempt's value is the Job's
	 * @param seeded the Job's Product has no linked repository (R87, Story 26.7): both repositories start from one
	 * commit of the platform's own, which {@code approvedSha} and {@code headSha} then name on {@code defaultBranch};
	 * there is no Source, no confirmation and no run
	 */
	record Setup(UUID id, UUID jobId, UUID productId, String status, boolean assessment, @Nullable Block block,
			@Nullable String sourceFullName, @Nullable String defaultBranch, @Nullable String headSha,
			@Nullable Instant headReadAt, @Nullable String approvedSha, @Nullable UUID confirmationId,
			@Nullable Instant confirmedAt, @Nullable Long intermediaryId, @Nullable String intermediaryName,
			@Nullable Long workingId, @Nullable String workingName, @Nullable Instant checkedAt,
			@Nullable Instant intermediaryAt, @Nullable Instant workingAt, @Nullable UUID correlationId,
			@Nullable Instant dispatchedAt, @Nullable String runStatus, @Nullable String runConclusion,
			@Nullable String exchangeReason, @Nullable Instant copiedAt, Instant startedAt, @Nullable Instant finishedAt,
			boolean customerRead, boolean seeded) {

		/** The marker's key: the copy stage's operation, keyed by the confirmation; the waiting stage's before one. */
		String operationKey() {
			return OPERATION + ":" + (this.confirmationId == null ? this.id : this.confirmationId);
		}

		/** The waiting stage's operation, keyed by the attempt. */
		String waitKey() {
			return OPERATION + ":" + this.id;
		}

		/** Whether the last run dispatched is over without a copy: a failure, or vibefix stopped waiting for it. */
		boolean runSpent() {
			return this.runConclusion != null && !"success".equals(this.runConclusion);
		}

		/** Every repository the copy pushes to, read back before the dispatch: the Intermediary alone for an assessment. */
		@Nullable Instant repositoriesAt() {
			return this.assessment ? this.intermediaryAt : this.workingAt;
		}

		/** The Working Repository once created: a second private copy, not a fork (D5). An assessment never has one. */
		@Nullable PlatformRepository working() {
			return this.workingId == null || this.workingName == null ? null
					: new PlatformRepository(this.workingId, this.workingName.substring(this.workingName.indexOf('/') + 1),
							this.workingName);
		}

		/**
		 * The repository the Job's team is granted on: the Working Repository for a Code Job, the one read-only copy for
		 * an Assessment Job (R6, Story 23.11b). {@code null} until that repository was created.
		 */
		@Nullable PlatformRepository teamRepository() {
			return this.assessment ? intermediary() : working();
		}

		/** The Intermediary Repository once created; its row keeps the full name. */
		@Nullable PlatformRepository intermediary() {
			return this.intermediaryId == null || this.intermediaryName == null ? null
					: new PlatformRepository(this.intermediaryId,
							this.intermediaryName.substring(this.intermediaryName.indexOf('/') + 1), this.intermediaryName);
		}

	}

	/**
	 * The plain reasons in {@value #START_BLOCKED}, which the Customer and the Mentor both read (EXPERIENCE.md's reason
	 * inventory, as fragments after "Chưa thể bắt đầu {job}:").
	 */
	static final Map<Block, String> REASONS = Map.ofEntries(
			Map.entry(Block.SOURCE_APP_MISSING, "ứng dụng GitHub của nền tảng chưa được cài trên dự án gốc"),
			Map.entry(Block.SOURCE_APP_WRONG_REPOSITORY, "ứng dụng GitHub của nền tảng phải được cài cho dự án gốc"),
			Map.entry(Block.WORKFLOW_MISSING, "dự án gốc chưa có file workflow vibefix.yml"),
			Map.entry(Block.WORKFLOW_MISMATCH, "file workflow vibefix.yml trong dự án gốc khác bản nền tảng công bố"),
			Map.entry(Block.NO_ADMIN_PERMISSION, "tài khoản GitHub của khách hàng không còn quyền quản trị dự án gốc"),
			Map.entry(Block.WORKFLOW_TOO_OLD,
					"file workflow vibefix.yml trong dự án gốc là bản cũ, chưa sao chép được vào một kho chỉ đọc; hãy thêm"
							+ " lại bản mới nhất do nền tảng công bố"),
			Map.entry(Block.EXCHANGE_REFUSED,
					"GitHub chưa xác nhận được lần chạy sao chép trên GitHub Actions; nền tảng đã báo quản trị viên"),
			Map.entry(Block.RUN_FAILED,
					"lần sao chép dự án gốc trên GitHub Actions chưa xong; nền tảng đã báo quản trị viên"),
			Map.entry(Block.ACTIONS_QUOTA,
					"GitHub Actions của dự án gốc đã hết số phút trong tháng, nên việc sao chép chưa chạy được"),
			Map.entry(Block.SEED_FAILED, "nền tảng chưa tạo được kho mã cho công việc; nền tảng đã báo quản trị viên"));

	/** The exchange's refusals the Customer fixes themselves, each with its own plain reason (EXPERIENCE.md). */
	static final Map<String, String> EXCHANGE_REASONS = Map.of("blob",
			"file workflow vibefix.yml trong dự án gốc khác bản nền tảng công bố, nên GitHub Actions không được chạy"
					+ " việc sao chép");

	/** N-32's version, as the property and a self-confirmation name it: major.minor, such as {@code 1.0}. */
	static final String NOTICE_VERSION_PATTERN = "[0-9]{1,3}\\.[0-9]{1,3}";

	private static final java.util.regex.Pattern NOTICE_VERSION = java.util.regex.Pattern.compile(NOTICE_VERSION_PATTERN);

	private static final String COLUMNS = """
			id, job_id, product_id, status, assessment, blocked_reason, source_full_name, default_branch, head_sha,
			head_read_at, approved_sha, confirmation_id, confirmed_at, intermediary_github_id, intermediary_name,
			working_github_id, working_name, checked_at, intermediary_at, working_at, correlation_id, dispatched_at,
			run_status, run_conclusion, exchange_reason, copied_at, started_at, finished_at, customer_read, seeded
			""";

	private final JdbcClient jdbc;

	private final JobBusy busy;

	/** R6: an assessment Setup applies J7 itself when its one read-only copy reads back, with no Verify. */
	private final JobActivation activation;

	private final ExternalOperations operations;

	private final Notifications notifications;

	private final Todos todos;

	private final AuditLog auditLog;

	private final ProcessedEvents processedEvents;

	private final IdGenerator ids;

	private final Clock clock;

	private final JobRules rules;

	private final String noticeVersion;

	/** Looked up on use: the grants need the Crew and the directories, which need {@code operations}. */
	private final ObjectProvider<JobGrants> grants;

	/** Looked up on use: the Product's link, which sets the first attempt's "Xem mã trên GitHub" (R84, Story 26.6). */
	private final ObjectProvider<ProductSources> sources;

	/** Story 24.5a: each copy run's {@value ActionsRunWakes#KEY}, scheduled with its dispatch. */
	private final Deadlines deadlines;

	JobSetups(JdbcClient jdbc, JobBusy busy, JobActivation activation, ExternalOperations operations,
			Notifications notifications, Todos todos,
			AuditLog auditLog, ProcessedEvents processedEvents, IdGenerator ids, Clock clock, JobRules rules,
			@Value("${vibefix.repo.self-confirmation-notice-version}") String noticeVersion,
			ObjectProvider<JobGrants> grants, Deadlines deadlines, ObjectProvider<ProductSources> sources) {
		this.grants = grants;
		this.sources = sources;
		this.deadlines = deadlines;
		this.jdbc = jdbc;
		this.busy = busy;
		this.activation = activation;
		this.operations = operations;
		this.notifications = notifications;
		this.todos = todos;
		this.auditLog = auditLog;
		this.processedEvents = processedEvents;
		this.ids = ids;
		this.clock = clock;
		this.rules = rules;
		if (noticeVersion == null || !NOTICE_VERSION.matcher(noticeVersion).matches()) {
			throw new IllegalStateException(
					"vibefix.repo.self-confirmation-notice-version is a version such as 1.0, not '" + noticeVersion + "'");
		}
		this.noticeVersion = noticeVersion;
	}

	/** The repositories of a Job are named by its ID, so a retried step finds what an earlier one created. */
	static String intermediaryName(UUID jobId) {
		return key(jobId) + "-intermediary";
	}

	static String workingName(UUID jobId) {
		return key(jobId) + "-working";
	}

	private static String key(UUID jobId) {
		return "job-" + jobId.toString().replace("-", "");
	}

	/** N-32's current version, which a self-confirmation must name ({@code vibefix.repo.self-confirmation-notice-version}). */
	String noticeVersion() {
		return this.noticeVersion;
	}

	/**
	 * J6 starts the Job's first Setup, whatever its kind (R6): a Code Job's makes two repositories, an Assessment
	 * Job's one read-only Intermediary. A Job that leaves Starting ends a Setup still waiting for the Customer.
	 */
	@ApplicationModuleListener
	void onJobTransitioned(JobTransitioned event) {
		transitioned(event);
	}

	/** What the listener does, in the caller's transaction. Replay-safe. */
	@Transactional
	void transitioned(JobTransitioned event) {
		boolean started = "J6".equals(event.transition());
		boolean left = "STARTING".equals(event.from()) && !"STARTING".equals(event.to());
		if ((!started && !left)
				|| !this.processedEvents.markProcessed("repo.JobSetups.onJobTransitioned", event.eventId())) {
			return;
		}
		if (left) {
			leftStarting(event.jobId());
			return;
		}
		BusyJob job = this.busy.job(event.jobId()).orElse(null);
		if (job != null && !job.repositories()) {
			// Story 26.3 (R86): a Job with no repositories has no Setup: nothing to copy, invite or wait for.
			this.auditLog.record(AuditEntry.of(AuditActor.system(), "repo.setup_not_needed", AuditObject.of("job.job",
					event.jobId())).forJob(event.jobId()));
			return;
		}
		if (job == null || refusal(job, event.version()) != null) {
			// AD-28: a System request the state has moved past is an audited no-op.
			this.auditLog.record(AuditEntry.of(AuditActor.system(), "repo.setup_not_started", AuditObject.of("job.job",
					event.jobId())).forJob(event.jobId()));
			return;
		}
		// R84 (Story 26.6): "Xem mã trên GitHub" starts on when the Product links a repository, off otherwise.
		start(job, this.sources.getObject().registered(job.productId()).isPresent());
	}

	/**
	 * The Job left Starting (J10, or J7 after Verify): an attempt still waiting for the Customer is {@code ENDED}, which
	 * is no failure, and its to-do closes, since nothing can be confirmed any more. The row is updated first, taking its
	 * lock, so a concurrent {@link #checked} either finds it no longer waiting or has opened the to-do this closes.
	 */
	private void leftStarting(UUID jobId) {
		Setup setup = latest(jobId).orElse(null);
		if (setup == null) {
			return;
		}
		int ended = this.jdbc.sql("""
				UPDATE repo.job_setup SET status = 'ENDED', exchange_reason = NULL, finished_at = :now
				WHERE id = :id AND status = 'CONFIRMING'
				""").param("now", Timestamp.from(this.clock.instant())).param("id", setup.id()).update();
		this.todos.closeAll(CONFIRM_TODO, setup.id());
		if (ended == 1) {
			audit("repo.setup_ended", setup.id(), setup.jobId());
		}
	}

	/**
	 * "Thử lại" by the Customer after a block: a new attempt on the Job as it is now, from the waiting stage.
	 * @throws ApiException {@code GUARD_FAILED SELF_CONFIRMATION_MISSING} while the latest attempt waits for the
	 * Customer's self-confirmation; {@code CONFLICT SETUP_NOT_BLOCKED} unless it is blocked; {@code STALE STATE_CHANGED}
	 * once the Job left Starting; {@code JOB_BUSY}; {@code CONFLICT JOB_FROZEN}
	 */
	@Transactional
	Setup retry(BusyJob job) {
		Setup latest = latest(job.jobId()).orElse(null);
		if (latest != null && "CONFIRMING".equals(latest.status())) {
			throw new ApiException(ErrorCode.GUARD_FAILED, RepoReason.SELF_CONFIRMATION_MISSING);
		}
		if (latest == null || !"BLOCKED".equals(latest.status())) {
			throw new ApiException(ErrorCode.CONFLICT, RepoReason.SETUP_NOT_BLOCKED);
		}
		ApiException refused = refusal(job, job.version());
		if (refused != null) {
			throw refused;
		}
		// The new attempt keeps the Customer's "Xem mã trên GitHub" as it stands (R84), read under the attempt's lock so
		// that a change committed in between is not lost; the command's lock then moves on to the new attempt.
		boolean customerRead = this.jdbc.sql("SELECT customer_read FROM repo.job_setup WHERE id = :id FOR UPDATE")
			.param("id", latest.id())
			.query(Boolean.class)
			.single();
		return start(job, customerRead);
	}

	/**
	 * A new attempt, and its operation, keyed by the attempt. With a linked repository it waits for the Customer, with
	 * no marker, and the operation checks the Source and reads the head. A Job with a Working Repository and no linked
	 * repository gets a seeded attempt (R87, Story 26.7): nothing waits for the Customer, so it is {@code RUNNING} at
	 * once under the {@code JOB_SETUP} marker, and the operation creates the repositories and their first commit. The
	 * link is fixed once the Agreement is complete (R82), so every attempt of a Job has the same shape.
	 * @param customerRead the Customer's "Xem mã trên GitHub" for this attempt (R84, Story 26.6)
	 */
	private Setup start(BusyJob job, boolean customerRead) {
		UUID id = this.ids.newId();
		Instant now = this.clock.instant();
		boolean seeded = job.code() && this.sources.getObject().registered(job.productId()).isEmpty();
		this.jdbc.sql("""
				INSERT INTO repo.job_setup (id, job_id, product_id, status, assessment, seeded, self_mentored, customer_read,
				    started_at)
				VALUES (:id, :job, :product, :status, :assessment, :seeded, :selfMentored, :customerRead, :now)
				""").param("id", id).param("job", job.jobId()).param("product", job.productId())
			.param("status", seeded ? "RUNNING" : "CONFIRMING")
			.param("customerRead", customerRead)
			.param("assessment", !job.code())
			.param("seeded", seeded)
			// D11 (AD-11, AD-47): the mode comes down with the Job, and the trigger on repo.job_grant reads it from here.
			.param("selfMentored", job.selfMentored())
			.param("now", Timestamp.from(now))
			.update();
		if (seeded) {
			this.busy.reserve(job.jobId(), JobBusy.Purpose.JOB_SETUP, null, job.version(), OPERATION + ":" + id);
		}
		this.operations.request(new OperationRequest(OPERATION, id, Map.of("setupId", id.toString()), null, null, 0));
		audit("repo.setup_started", id, job.jobId());
		return find(id).orElseThrow();
	}

	/** What would refuse a confirmation now: the Job no longer Starting, busy or frozen. */
	static @Nullable ApiException refusal(BusyJob job) {
		return refusal(job, job.version());
	}

	/**
	 * What would refuse a new attempt, a confirmation or a resume now, checked before anything is written. Every kind
	 * of Job has a Setup since Story 23.11a, so only the state, the marker and the freeze refuse one.
	 */
	private static @Nullable ApiException refusal(BusyJob job, long version) {
		if (!"STARTING".equals(job.state())) {
			return new ApiException(ErrorCode.STALE, RepoReason.JOB_NOT_STARTING);
		}
		if (job.busy().isPresent()) {
			return new ApiException(ErrorCode.JOB_BUSY);
		}
		if (job.frozen()) {
			return new ApiException(ErrorCode.CONFLICT, RepoReason.JOB_FROZEN);
		}
		if (job.version() != version) {
			return new ApiException(ErrorCode.STALE);
		}
		return null;
	}

	/**
	 * An Administrator retried a failed attempt (FR-64). One that failed copying, or whose copy runs kept failing
	 * ({@code BLOCKED RUN_FAILED}), runs again under a new reservation of its confirmation's marker; one that failed
	 * before any confirmation waits for the Customer again from its first step, with no marker.
	 */
	@Transactional
	boolean resume(Setup setup) {
		BusyJob job = this.busy.job(setup.jobId()).orElse(null);
		if (job == null || refusal(job, job.version()) != null) {
			return false;
		}
		if (setup.seeded()) {
			// R87 (Story 26.7): a seeded attempt has one stage, which runs again under its own marker.
			int running = this.jdbc.sql("""
					UPDATE repo.job_setup SET status = 'RUNNING', blocked_reason = NULL, finished_at = NULL
					WHERE id = :id AND seeded AND (status = 'FAILED' OR (status = 'BLOCKED' AND blocked_reason = 'SEED_FAILED'))
					""").param("id", setup.id()).update();
			if (running == 0) {
				return false;
			}
			this.busy.reserve(job.jobId(), JobBusy.Purpose.JOB_SETUP, null, job.version(), setup.operationKey());
			audit("repo.setup_resumed", setup.id(), setup.jobId());
			return true;
		}
		boolean confirmed = setup.confirmationId() != null;
		int resumed = this.jdbc.sql(confirmed ? """
				UPDATE repo.job_setup SET status = 'RUNNING', blocked_reason = NULL, exchange_reason = NULL, finished_at = NULL
				WHERE id = :id AND (status = 'FAILED' OR (status = 'BLOCKED' AND blocked_reason = 'RUN_FAILED'))
				""" : """
				UPDATE repo.job_setup
				SET status = 'CONFIRMING', finished_at = NULL, checked_at = NULL, head_sha = NULL, head_read_at = NULL,
				    exchange_reason = NULL
				WHERE id = :id AND status = 'FAILED'
				""").param("id", setup.id()).update();
		if (resumed == 0) {
			return false;
		}
		if (confirmed) {
			this.busy.reserve(job.jobId(), JobBusy.Purpose.JOB_SETUP, null, job.version(), setup.operationKey());
		}
		audit("repo.setup_resumed", setup.id(), setup.jobId());
		return true;
	}

	/**
	 * The waiting stage's first step done: the Source Repository as read now and its default branch's head, which the
	 * Customer is asked to confirm. A marker an attempt from before Story 23.6 still holds under the attempt's own key is
	 * released, since nothing runs under it while the Customer decides.
	 * @return whether this attempt was still waiting for its check
	 */
	@Transactional
	boolean checked(Setup setup, String sourceFullName, String defaultBranch, String headSha) {
		Instant now = this.clock.instant();
		int updated = this.jdbc.sql("""
				UPDATE repo.job_setup
				SET source_full_name = :source, default_branch = :branch, head_sha = :sha, head_read_at = :now, checked_at = :now
				WHERE id = :id AND status = 'CONFIRMING' AND checked_at IS NULL
				""").param("source", sourceFullName).param("branch", defaultBranch).param("sha", headSha)
			.param("now", Timestamp.from(now)).param("id", setup.id()).update();
		if (updated == 0) {
			return false;
		}
		this.busy.release(setup.jobId(), setup.waitKey());
		audit("repo.setup_source_checked", setup.id(), setup.jobId());
		awaitConfirmation(setup, headSha, now);
		return true;
	}

	/**
	 * {@value #CONFIRM_TODO} for the Customer, due with the FR-40 Starting stall, and {@value #CONFIRMATION_DUE}, once per
	 * read of a head to confirm ({@code readAt}), so a head that comes back to an earlier commit is told again.
	 */
	private void awaitConfirmation(Setup setup, String headSha, Instant readAt) {
		BusyJob job = this.busy.job(setup.jobId()).orElseThrow();
		String link = "/cong-viec/" + job.jobId();
		Instant deadline = this.rules.startingDeadline(job.jobId()).orElse(null);
		this.todos.open(new TodoRequest(CONFIRM_TODO, job.customerId(), Audience.CUSTOMER, setup.id(),
				Map.of("job", job.title()), link, deadline, job.jobId()));
		UUID cause = UUID.nameUUIDFromBytes((CONFIRMATION_DUE + ":" + setup.id() + ":" + readAt)
			.getBytes(StandardCharsets.UTF_8));
		this.notifications.send(new NotificationRequest(CONFIRMATION_DUE, cause,
				List.of(new Recipient(job.customerId(), Audience.CUSTOMER)),
				Map.of("job", job.title(), "sha", headSha.substring(0, 7)), link, job.jobId(), null));
	}

	/** The confirmation found the head moved: the attempt keeps waiting, for the head read now. */
	@Transactional
	void headRead(Setup setup, String headSha) {
		this.jdbc.sql("""
				UPDATE repo.job_setup SET head_sha = :sha, head_read_at = :now
				WHERE id = :id AND status = 'CONFIRMING' AND checked_at IS NOT NULL
				""").param("sha", headSha).param("now", Timestamp.from(this.clock.instant())).param("id", setup.id()).update();
	}

	/**
	 * The Customer's self-confirmation at the current head (N-32): recorded with the account, the SHA, the notice version
	 * and the time, and audited; the to-do closes, the marker is reserved for the copy stage keyed by the confirmation,
	 * and the copy stage is requested. Nothing is dispatched without such a record. The Job's new-commits Drift Warning
	 * from an earlier confirmation is removed (Story 24.6), since the head confirmed holds those commits.
	 * @throws ApiException {@code CONFLICT SETUP_NOT_CONFIRMING} when the attempt no longer waits; as
	 * {@link #retry} for the Job; {@code JOB_BUSY} when another marker is set
	 */
	@Transactional
	Setup confirm(BusyJob job, Setup setup, UUID accountId, String headSha) {
		ApiException refused = refusal(job, job.version());
		if (refused != null) {
			throw refused;
		}
		UUID confirmation = this.ids.newId();
		Instant now = this.clock.instant();
		int updated = this.jdbc.sql("""
				UPDATE repo.job_setup
				SET status = 'RUNNING', head_sha = :sha, head_read_at = :now, approved_sha = :sha, confirmation_id = :confirmation,
				    confirmed_at = :now, exchange_reason = NULL
				WHERE id = :id AND status = 'CONFIRMING' AND checked_at IS NOT NULL
				""").param("sha", headSha).param("now", Timestamp.from(now)).param("confirmation", confirmation)
			.param("id", setup.id()).update();
		if (updated == 0) {
			throw new ApiException(ErrorCode.CONFLICT, RepoReason.SETUP_NOT_CONFIRMING);
		}
		// Story 24.6: the head confirmed now holds every commit pushed up to it, so the new-commits warning raised since an
		// earlier confirmation (a head that moved before the copy, a retry) lists nothing new; the next push raises it again.
		this.jdbc.sql("""
				DELETE FROM repo.drift_warning
				WHERE job_id = :job AND kind = 'COMMITS' AND head_sha IS NULL AND full_name IS NULL
				""").param("job", setup.jobId()).update();
		this.jdbc.sql("""
				INSERT INTO repo.source_confirmation (id, job_id, product_id, setup_id, account_id, head_sha, notice_version,
				    confirmed_at)
				VALUES (:id, :job, :product, :setup, :account, :sha, :version, :now)
				""").param("id", confirmation).param("job", setup.jobId()).param("product", setup.productId())
			.param("setup", setup.id()).param("account", accountId).param("sha", headSha).param("version", this.noticeVersion)
			.param("now", Timestamp.from(now)).update();
		this.auditLog.record(AuditEntry.of(AuditActor.user(accountId), "repo.source_confirmed",
				AuditObject.of("repo.source_confirmation", confirmation), AuditObject.of("repo.job_setup", setup.id()))
			.forJob(setup.jobId()));
		this.todos.close(CONFIRM_TODO, job.customerId(), setup.id());
		String key = OPERATION + ":" + confirmation;
		this.busy.reserve(job.jobId(), JobBusy.Purpose.JOB_SETUP, null, job.version(), key);
		this.operations.request(new OperationRequest(OPERATION, confirmation,
				Map.of("setupId", setup.id().toString(), "confirmationId", confirmation.toString()), null, null, 0));
		return find(setup.id()).orElseThrow();
	}

	@Transactional
	void intermediaryCreated(Setup setup, PlatformRepository repository) {
		this.jdbc.sql("UPDATE repo.job_setup SET intermediary_github_id = :github, intermediary_name = :name WHERE id = :id")
			.param("github", repository.id())
			.param("name", repository.fullName())
			.param("id", setup.id())
			.update();
	}

	@Transactional
	void workingCreated(Setup setup, PlatformRepository repository) {
		this.jdbc.sql("UPDATE repo.job_setup SET working_github_id = :github, working_name = :name WHERE id = :id")
			.param("github", repository.id())
			.param("name", repository.fullName())
			.param("id", setup.id())
			.update();
	}

	/**
	 * The Intermediary Repository's settings read back as AD-11 sets them. Nothing checks it is empty: the copy pushes
	 * without forcing, so what an earlier attempt pushed, an ancestor of the confirmed head, is kept. For an assessment
	 * attempt this is every repository there is, so it records the same fact a Code Job's {@link #workingReadBack} does.
	 * @return whether the attempt was still copying
	 */
	@Transactional
	boolean intermediaryReadBack(Setup setup) {
		int updated = this.jdbc.sql("UPDATE repo.job_setup SET intermediary_at = :now WHERE id = :id AND status = 'RUNNING'")
			.param("now", Timestamp.from(this.clock.instant()))
			.param("id", setup.id())
			.update();
		if (updated == 1 && setup.assessment()) {
			audit("repo.setup_repositories_ready", setup.id(), setup.jobId());
		}
		return updated == 1;
	}

	/**
	 * Both repositories' settings read back: the copy may be dispatched into them.
	 * @return whether the attempt was still copying
	 */
	@Transactional
	boolean workingReadBack(Setup setup) {
		int updated = this.jdbc.sql("UPDATE repo.job_setup SET working_at = :now WHERE id = :id AND status = 'RUNNING'")
			.param("now", Timestamp.from(this.clock.instant()))
			.param("id", setup.id())
			.update();
		if (updated == 1) {
			audit("repo.setup_repositories_ready", setup.id(), setup.jobId());
		}
		return updated == 1;
	}

	/**
	 * Both repositories of a seeded attempt read back at one commit of the platform's own (R87, Story 26.7): its branch
	 * and the commit are recorded where a copied start keeps the confirmed head, so every later step reads them alike.
	 * @return whether the attempt was still running
	 */
	@Transactional
	boolean seeded(Setup setup, String branch, String sha) {
		int updated = this.jdbc.sql("""
				UPDATE repo.job_setup
				SET default_branch = :branch, approved_sha = :sha, head_sha = :sha, head_read_at = :now
				WHERE id = :id AND seeded AND status = 'RUNNING' AND working_at IS NOT NULL
				""").param("branch", branch).param("sha", sha).param("now", Timestamp.from(this.clock.instant()))
			.param("id", setup.id()).update();
		if (updated == 1) {
			audit("repo.setup_seeded", setup.id(), setup.jobId());
		}
		return updated == 1;
	}

	/**
	 * The copy run dispatched on the Customer's GitHub Actions under {@code correlation} (AD-44, AD-46), with its one
	 * {@value ActionsRunWakes#KEY} Deadline (Story 24.5a).
	 * @return when it was recorded dispatched, or none when the attempt was no longer copying, so the correlation is
	 * not its run's
	 */
	@Transactional
	@Nullable Instant dispatched(Setup setup, UUID correlation) {
		Instant now = this.clock.instant();
		int updated = this.jdbc.sql("""
				UPDATE repo.job_setup
				SET correlation_id = :correlation, dispatched_at = :now, run_status = NULL, run_conclusion = NULL
				WHERE id = :id AND status = 'RUNNING'
				""").param("correlation", correlation).param("now", Timestamp.from(now)).param("id", setup.id())
			.update();
		if (updated == 0) {
			return null;
		}
		audit("repo.setup_copy_dispatched", setup.id(), setup.jobId());
		this.deadlines.schedule(ActionsRunWakes.timeout(OPERATION, correlation, setup.jobId(), now));
		return now;
	}

	/**
	 * The copy stage's operation key of the attempt that runs under {@code correlation} and has read no conclusion of
	 * its run yet, so it waits for that run (Story 24.5a).
	 */
	@Transactional(readOnly = true)
	Optional<String> waitingOn(UUID correlation) {
		return this.jdbc.sql("""
				SELECT confirmation_id FROM repo.job_setup
				WHERE correlation_id = :correlation AND status = 'RUNNING' AND run_conclusion IS NULL
				  AND confirmation_id IS NOT NULL
				""").param("correlation", correlation).query(UUID.class).optional().map(id -> OPERATION + ":" + id);
	}

	/** The run as last read: its status, and its conclusion once it completed or vibefix stopped waiting for it. */
	@Transactional
	void runRead(Setup setup, @Nullable String status, @Nullable String conclusion) {
		this.jdbc.sql("""
				UPDATE repo.job_setup SET run_status = :status, run_conclusion = :conclusion
				WHERE id = :id AND status = 'RUNNING' AND correlation_id = :correlation
				""").param("status", status).param("conclusion", conclusion).param("id", setup.id())
			.param("correlation", setup.correlationId()).update();
	}

	/**
	 * The head moved after the confirmation (the exchange refused the copy {@code sha}): the attempt waits for the
	 * Customer again, with the head read now, its marker released and its to-do and notification sent again. The
	 * earlier confirmation stays recorded; the repositories stay created, and are read back again before the next copy.
	 * @return whether the attempt was still copying for that confirmation
	 */
	@Transactional
	boolean headMoved(Setup setup, String sourceFullName, String defaultBranch, String headSha) {
		Instant now = this.clock.instant();
		int updated = this.jdbc.sql("""
				UPDATE repo.job_setup
				SET status = 'CONFIRMING', exchange_reason = :reason, source_full_name = :source, default_branch = :branch,
				    head_sha = :sha, head_read_at = :now, checked_at = :now, approved_sha = NULL, confirmation_id = NULL,
				    confirmed_at = NULL, intermediary_at = NULL, working_at = NULL, correlation_id = NULL, dispatched_at = NULL,
				    run_status = NULL, run_conclusion = NULL
				WHERE id = :id AND status = 'RUNNING' AND confirmation_id = :confirmation
				""").param("reason", HEAD_MOVED).param("source", sourceFullName).param("branch", defaultBranch)
			.param("sha", headSha).param("now", Timestamp.from(now)).param("id", setup.id())
			.param("confirmation", setup.confirmationId()).update();
		if (updated == 0) {
			return false;
		}
		this.busy.release(setup.jobId(), setup.operationKey());
		audit("repo.setup_head_moved", setup.id(), setup.jobId());
		awaitConfirmation(setup, headSha, now);
		return true;
	}

	/**
	 * The copy read back: every repository of this attempt holds the confirmed head, or for a seeded attempt the
	 * platform's first commit (R87, Story 26.7), which goes on as a Code Job's. The resolving transaction (AD-5)
	 * releases the marker, and then the two shapes part (R6).
	 * <ul>
	 * <li>A Code Job: the Invitations stage starts in the same transaction (Story 7.3), and J7 waits for Verify.</li>
	 * <li>An Assessment Job: the read invitations to the one copy are granted here (R6, Story 23.11b) -- the Mentor,
	 * every active Crew member and the Customer, each row read-only -- and then J7 applies, through
	 * {@link JobActivation}, which releases the marker itself; it waits for no acceptance. An activation the Job moved
	 * past (its row no longer live, as an erased Customer's Product deletion leaves it) is moot and audited as such, the
	 * way {@code JobGrants.verified} audits Verify's: the copy still counts as done, and such a Job grants nobody.</li>
	 * </ul>
	 * @param working the Working Repository read back; none for an assessment attempt, which has none
	 */
	@Transactional
	void done(Setup setup, @Nullable PlatformRepository working) {
		Instant now = this.clock.instant();
		int updated = this.jdbc.sql("""
				UPDATE repo.job_setup SET status = 'DONE', copied_at = :now, finished_at = :now WHERE id = :id AND status = 'RUNNING'
				""").param("now", Timestamp.from(now)).param("id", setup.id()).update();
		if (updated != 1) {
			return;
		}
		if (!setup.seeded()) {
			// A seeded attempt copied nothing: its own step is audited as repo.setup_seeded.
			audit("repo.setup_copied", setup.id(), setup.jobId());
		}
		audit("repo.setup_done", setup.id(), setup.jobId());
		if (setup.assessment()) {
			this.grants.getObject().grantAllRead(setup);
			boolean started = this.activation.activate(setup.jobId(), setup.operationKey());
			audit(started ? "repo.setup_activated" : "repo.setup_activation_moot", setup.id(), setup.jobId());
			return;
		}
		this.busy.release(setup.jobId(), setup.operationKey());
		this.grants.getObject().grantAll(setup, Objects.requireNonNull(working, "a Code Job's Working Repository"));
	}

	/** As {@link #block(Setup, Block, String)}, for a block that is no exchange refusal. */
	@Transactional
	void block(Setup setup, Block block) {
		block(setup, block, null);
	}

	/**
	 * As {@link #block(Setup, Block)}, only while the attempt still waits for the Customer: the confirmation's own head
	 * read found the Source App gone, and a concurrent confirmation that started the copy is never blocked from here.
	 */
	@Transactional
	void blockWaiting(Setup setup, Block block) {
		block(setup, block, null, List.of("CONFIRMING"));
	}

	/**
	 * The Setup stopped on something the Customer can fix, or that the Customer must try again after: the Job stays in
	 * Starting with its funds held, the marker is released, any open to-do closes, and the Customer and the Mentor are
	 * told why.
	 * @param exchangeReason for {@link Block#EXCHANGE_REFUSED}, the exchange's refusal, such as {@code blob}
	 */
	@Transactional
	void block(Setup setup, Block block, @Nullable String exchangeReason) {
		block(setup, block, exchangeReason, List.of("CONFIRMING", "RUNNING"));
	}

	private void block(Setup setup, Block block, @Nullable String exchangeReason, List<String> from) {
		Instant now = this.clock.instant();
		int updated = this.jdbc.sql("""
				UPDATE repo.job_setup SET status = 'BLOCKED', blocked_reason = :reason, exchange_reason = :exchange,
				    finished_at = :now
				WHERE id = :id AND status IN (:from)
				""").param("reason", block.name()).param("exchange", block == Block.EXCHANGE_REFUSED ? exchangeReason : null)
			.param("now", Timestamp.from(now)).param("id", setup.id()).param("from", from)
			.update();
		if (updated == 0) {
			return;
		}
		this.busy.release(setup.jobId(), setup.operationKey());
		this.todos.closeAll(CONFIRM_TODO, setup.id());
		audit("repo.setup_blocked", setup.id(), setup.jobId());
		BusyJob job = this.busy.job(setup.jobId()).orElseThrow();
		List<Recipient> recipients = new ArrayList<>(List.of(new Recipient(job.customerId(), Audience.CUSTOMER)));
		if (job.mentorId() != null) {
			recipients.add(new Recipient(job.mentorId(), Audience.MENTOR));
		}
		// One notice per block: an attempt an Administrator resumed after RUN_FAILED may block again.
		UUID cause = UUID.nameUUIDFromBytes((START_BLOCKED + ":" + setup.id() + ":" + now).getBytes(StandardCharsets.UTF_8));
		this.notifications.send(new NotificationRequest(START_BLOCKED, cause, recipients,
				Map.of("job", job.title(), "reason", reason(block, exchangeReason)), "/cong-viec/" + job.jobId(), job.jobId(),
				null));
	}

	/** The plain reason of a block: an exchange refusal the Customer fixes names its own. */
	static String reason(Block block, @Nullable String exchangeReason) {
		if (block == Block.EXCHANGE_REFUSED && exchangeReason != null && EXCHANGE_REASONS.containsKey(exchangeReason)) {
			return EXCHANGE_REASONS.get(exchangeReason);
		}
		return REASONS.get(block);
	}

	/** The operation ended without success: the attempt failed, and the marker is released. */
	@Transactional
	void fail(Setup setup) {
		int updated = this.jdbc.sql("""
				UPDATE repo.job_setup SET status = 'FAILED', exchange_reason = NULL, finished_at = :now
				WHERE id = :id AND status IN ('CONFIRMING', 'RUNNING')
				""").param("now", Timestamp.from(this.clock.instant())).param("id", setup.id()).update();
		if (updated == 1) {
			this.busy.release(setup.jobId(), setup.operationKey());
			this.todos.closeAll(CONFIRM_TODO, setup.id());
			audit("repo.setup_failed", setup.id(), setup.jobId());
		}
	}

	/**
	 * An attempt's operation ended without success; a block or a moved head was resolved by the attempt itself. The
	 * waiting stage's operation names the attempt and fails it before its check; the copy stage's names the
	 * confirmation and fails it while it copies, except when its runs kept failing (FR-64): that blocks it
	 * {@code RUN_FAILED}, which the Customer tries again. A seeded attempt's one operation names the attempt too, and
	 * blocks it {@code SEED_FAILED} when its retries ran out (Story 26.7).
	 */
	@ApplicationModuleListener
	void on(OperationCompleted completed) {
		if (!OPERATION.equals(completed.type()) || completed.status() == OperationStatus.SUCCEEDED) {
			return;
		}
		UUID cause = UUID.fromString(completed.key().substring(OPERATION.length() + 1));
		Setup waiting = find(cause).orElse(null);
		if (waiting != null) {
			if (waiting.seeded()) {
				// R87 (Story 26.7): its one operation is keyed by the attempt. Retries that ran out block it with a
				// reason the Customer and the Mentor read; anything else fails it for an Administrator's retry.
				if ("RUNNING".equals(waiting.status())) {
					if (completed.status() == OperationStatus.FAILED) {
						block(waiting, Block.SEED_FAILED);
					}
					else {
						fail(waiting);
					}
				}
				return;
			}
			if ("CONFIRMING".equals(waiting.status()) && waiting.checkedAt() == null) {
				fail(waiting);
			}
			return;
		}
		Setup copying = this.jdbc.sql("SELECT " + COLUMNS + " FROM repo.job_setup WHERE confirmation_id = :id")
			.param("id", cause)
			.query(JobSetups::setup)
			.optional()
			.filter(setup -> "RUNNING".equals(setup.status()))
			.orElse(null);
		if (copying == null) {
			return;
		}
		if (completed.status() == OperationStatus.FAILED && "RUN_FAILED".equals(completed.errorCode())) {
			block(copying, Block.RUN_FAILED);
		}
		else {
			fail(copying);
		}
	}

	Optional<Setup> find(UUID setupId) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM repo.job_setup WHERE id = :id")
			.param("id", setupId)
			.query(JobSetups::setup)
			.optional();
	}

	/** The Job's latest attempt. */
	Optional<Setup> latest(UUID jobId) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM repo.job_setup WHERE job_id = :job ORDER BY started_at DESC, id DESC LIMIT 1")
			.param("job", jobId)
			.query(JobSetups::setup)
			.optional();
	}

	/** One self-confirmation as recorded (N-32): who confirmed is not part of it. */
	record Confirmation(UUID id, UUID setupId, String headSha, String noticeVersion, Instant confirmedAt) {
	}

	/** The attempt's self-confirmations, oldest first: a moved head leaves the earlier ones. */
	List<Confirmation> confirmations(UUID setupId) {
		return this.jdbc.sql("""
				SELECT id, setup_id, head_sha, notice_version, confirmed_at FROM repo.source_confirmation
				WHERE setup_id = :setup ORDER BY confirmed_at, id
				""").param("setup", setupId).query((rs, n) -> new Confirmation(rs.getObject("id", UUID.class),
						rs.getObject("setup_id", UUID.class), rs.getString("head_sha"), rs.getString("notice_version"),
						rs.getTimestamp("confirmed_at").toInstant()))
			.list();
	}

	private void audit(String action, UUID setupId, UUID jobId) {
		this.auditLog.record(AuditEntry.of(AuditActor.system(), action, AuditObject.of("repo.job_setup", setupId)).forJob(jobId));
	}

	private static Setup setup(ResultSet rs, int n) throws SQLException {
		String block = rs.getString("blocked_reason");
		return new Setup(rs.getObject("id", UUID.class), rs.getObject("job_id", UUID.class),
				rs.getObject("product_id", UUID.class), rs.getString("status"), rs.getBoolean("assessment"),
				block == null ? null : Block.valueOf(block),
				rs.getString("source_full_name"), rs.getString("default_branch"), rs.getString("head_sha"),
				instant(rs, "head_read_at"), rs.getString("approved_sha"), rs.getObject("confirmation_id", UUID.class),
				instant(rs, "confirmed_at"), rs.getObject("intermediary_github_id", Long.class), rs.getString("intermediary_name"),
				rs.getObject("working_github_id", Long.class), rs.getString("working_name"), instant(rs, "checked_at"),
				instant(rs, "intermediary_at"), instant(rs, "working_at"), rs.getObject("correlation_id", UUID.class),
				instant(rs, "dispatched_at"), rs.getString("run_status"), rs.getString("run_conclusion"),
				rs.getString("exchange_reason"), instant(rs, "copied_at"), rs.getTimestamp("started_at").toInstant(),
				instant(rs, "finished_at"), rs.getBoolean("customer_read"), rs.getBoolean("seeded"));
	}

	private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
		Timestamp value = rs.getTimestamp(column);
		return value == null ? null : value.toInstant();
	}

}
