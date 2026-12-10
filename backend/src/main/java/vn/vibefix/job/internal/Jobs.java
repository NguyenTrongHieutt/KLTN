package vn.vibefix.job.internal;

import java.sql.Array;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.audit.AuditActor;
import vn.vibefix.audit.AuditEntry;
import vn.vibefix.audit.AuditLog;
import vn.vibefix.audit.AuditObject;
import vn.vibefix.catalog.Catalog;
import vn.vibefix.catalog.Skill;
import vn.vibefix.files.FileKind;
import vn.vibefix.files.FileUpload;
import vn.vibefix.files.PreparedFile;
import vn.vibefix.files.StoredFile;
import vn.vibefix.files.StoredFiles;
import vn.vibefix.job.HandoverObject;
import vn.vibefix.job.JobUploads;
import vn.vibefix.product.ProductDrafts;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.IdGenerator;

/**
 * A Customer's Jobs (FR-9): Drafts with the guided answers, Job Types, Skills, budget range, deadline,
 * and screenshots. Assessment never combines with another Job Type. Only the Job's Customer reads or
 * edits it.
 */
@Component
class Jobs {

	/** Skills on a Job Post (FR-9 seed limit). */
	static final int MAX_SKILLS = 10;

	/** The screenshots of one Job (AD-34). */
	static final long FILE_QUOTA_BYTES = JobUploads.QUOTA_BYTES;

	static final String SCREENSHOT_PURPOSE = "job.screenshot";

	/**
	 * What CUS-6 saves; every field but the title may wait until publishing.
	 * @param selfMentored the mode "Tôi tự hướng dẫn" (FR-85), which a Draft may set and clear freely
	 * @param wantedObjects the answer to "Bạn muốn nhận gì?" (R90): a hint, possibly empty
	 */
	record Draft(String title, @Nullable String problem, @Nullable String expected, @Nullable String appUsers,
			@Nullable String doneCheck, Set<JobType> jobTypes, List<UUID> skillIds, @Nullable Budget budget,
			@Nullable LocalDate deadline, boolean selfMentored, Set<HandoverObject> wantedObjects) {
	}

	record Screenshot(UUID fileId, String fileName, long sizeBytes, Instant addedAt) {
	}

	record SkillOnJob(UUID id, String name, boolean active) {
	}

	/**
	 * One Job row.
	 * @param selfMentored the Job's mode (FR-85, AD-47): the Customer is also the Mentor, from J11 or J12 on; on a Draft
	 * the mode is only a choice, and the Job has no Mentor yet
	 * @param wantedObjects the Customer's hint of what they want to receive (R90), in the enum's order; binds nobody
	 */
	record Job(UUID id, UUID productId, UUID customerId, JobState state, String title, @Nullable String problem,
			@Nullable String expected, @Nullable String appUsers, @Nullable String doneCheck, List<JobType> jobTypes,
			List<UUID> skillIds, List<String> skillNames, @Nullable Budget budget, @Nullable LocalDate deadline,
			Instant createdAt, Instant updatedAt, long version, @Nullable Instant openedAt, @Nullable Instant lapsesAt,
			@Nullable Instant frozenAt, @Nullable Integer agreementVersionNo, @Nullable Instant hiddenAt,
			@Nullable UUID mentorId, @Nullable UUID selectedApplicationId, @Nullable Instant selectedAt,
			boolean selfMentored, List<HandoverObject> wantedObjects, @Nullable Boolean hasRepositories) {

		/** AD-50 fact 1: an Assessment Job (posting). Known from the Draft on, so every rule before the start reads it. */
		boolean assessment() {
			return this.jobTypes.contains(JobType.ASSESSMENT);
		}

		/**
		 * AD-50 fact 2: the Job has repositories, decided at J6 ({@code has_repositories}). An Assessment with a linked
		 * repository has its read-only copy. Before J6 it is not decided, and the rules keep the repository path they had
		 * before Story 26.3; only a Job J6 found without repositories leaves it.
		 */
		boolean repositories() {
			return !Boolean.FALSE.equals(this.hasRepositories);
		}

		/**
		 * A Working Repository: the Job has repositories and is no Assessment. Every rule about the team's copy, its
		 * verify, drift, leaving it, and the closing choice reads this (Story 26.3; it was {@code code()}).
		 */
		boolean workingRepository() {
			return repositories() && !assessment();
		}

	}

	/**
	 * A Job whose Product was not deleted: a Product deleted while a Milestone Split of the Job is open leaves a bare row
	 * (AD-24), which every read treats as gone for everyone and only the split ports read.
	 */
	static final String LIVE = "product_deleted_at IS NULL";

	static final String COLUMNS = """
			id, product_id, customer_account_id, state, title, problem, expected, app_users, done_check, job_types,
			skill_ids, skill_names, budget, deadline, created_at, updated_at, version, opened_at, lapses_at, frozen_at,
			agreement_version_no, hidden_at, mentor_account_id, selected_application_id, selected_at, self_mentored,
			wanted_objects, has_repositories
			""";

	private final JdbcClient jdbc;

	private final ProductDrafts products;

	private final Catalog catalog;

	private final StoredFiles files;

	private final AuditLog auditLog;

	private final IdGenerator ids;

	private final Clock clock;

	private final boolean selfMentoredJobs;

	Jobs(JdbcClient jdbc, ProductDrafts products, Catalog catalog, StoredFiles files, AuditLog auditLog,
			IdGenerator ids, Clock clock, @Value("${vibefix.features.self-mentored-jobs:false}") boolean selfMentoredJobs) {
		this.selfMentoredJobs = selfMentoredJobs;
		this.jdbc = jdbc;
		this.products = products;
		this.catalog = catalog;
		this.files = files;
		this.auditLog = auditLog;
		this.ids = ids;
		this.clock = clock;
	}

	/**
	 * Drafts a Job and creates its Product, in one transaction (AD-49, R73): the Product has no repository, and
	 * neither row exists without the other. The Draft is checked first, so a refused Draft counts no Product.
	 * @throws ApiException as {@link #check}
	 * @throws vn.vibefix.shared.RateLimitedException {@code PRODUCT_LIMIT} past the day's Job Drafts (AD-34, R80)
	 */
	@Transactional
	UUID create(UUID customerId, ProductDrafts.Details product, Draft draft) {
		return create(customerId, product, draft, null);
	}

	/**
	 * As {@link #create(UUID, ProductDrafts.Details, Draft)}, for a follow-up posted from a Closed Job's Product page
	 * (R75, AD-20 "Post a follow-up Job") when {@code continuesFrom} names that Job: the Draft records it, and its new
	 * Product takes the answers CUS-6 sends and no repository. The earlier Job is checked after the Draft and before the
	 * day's limit counts anything.
	 * @throws ApiException {@code NOT_FOUND} for a Job that is not the Customer's or whose Product is gone;
	 * {@code CONFLICT JOB_NOT_CLOSED}; as {@link #check}
	 */
	@Transactional
	UUID create(UUID customerId, ProductDrafts.Details product, Draft draft, @Nullable UUID continuesFrom) {
		check(draft, List.of());
		if (continuesFrom != null && earlier(customerId, continuesFrom).state() != JobState.CLOSED) {
			throw new ApiException(ErrorCode.CONFLICT, JobReason.JOB_NOT_CLOSED);
		}
		return insert(customerId, this.products.create(customerId, product), draft, continuesFrom);
	}

	/**
	 * Drafts a follow-up Job of an Assessment (FR-11) with a Product of its own, which takes the first-step answers of
	 * the assessed Job's Product and no repository (AD-49), in one transaction; the Draft records the assessed Job it
	 * continues from (R75).
	 * @param counted whether the Product counts against the Customer's day (R80), as {@link ProductDrafts#createFrom}
	 * @throws ApiException {@code NOT_FOUND} for an assessed Job that is not the Customer's or whose Product is gone;
	 * as {@link #check}
	 * @throws vn.vibefix.shared.RateLimitedException {@code PRODUCT_LIMIT} when counted past the day's Job Drafts
	 */
	@Transactional
	UUID createFollowUp(UUID customerId, UUID assessedJobId, Draft draft, boolean counted) {
		check(draft, List.of());
		Earlier assessed = earlier(customerId, assessedJobId);
		return insert(customerId, this.products.createFrom(customerId, assessed.productId(), counted), draft,
				assessedJobId);
	}

	/** The Job a follow-up continues from, with its live Product. */
	private record Earlier(UUID productId, JobState state) {
	}

	/**
	 * The Customer's own Job whose Product is live, held {@code FOR KEY SHARE} until the Draft is written, so that its
	 * Product's deletion waits for the Draft or has already removed it.
	 */
	private Earlier earlier(UUID customerId, UUID jobId) {
		return this.jdbc.sql("SELECT product_id, state FROM job.job WHERE id = :id AND customer_account_id = :customer AND "
				+ LIVE + " FOR KEY SHARE")
			.param("id", jobId)
			.param("customer", customerId)
			.query((rs, n) -> new Earlier(rs.getObject("product_id", UUID.class), JobState.valueOf(rs.getString("state"))))
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
	}

	/** {@link vn.vibefix.job.JobDrafts#hold}: the Job's row {@code FOR KEY SHARE}, before any follow-up row. */
	void hold(UUID jobId) {
		this.jdbc.sql("SELECT id FROM job.job WHERE id = :id FOR KEY SHARE").param("id", jobId).query(UUID.class).list();
	}

	/** A Job another Job continues from or is continued by (R75, R99), whose Product is live. */
	record Continuation(UUID jobId, UUID productId, String title, JobState state) {
	}

	/** The Job this one continues from, while its Product is live. */
	Optional<Continuation> continuesFrom(UUID jobId) {
		return this.jdbc.sql("""
				SELECT e.id, e.product_id, e.title, e.state FROM job.job j JOIN job.job e ON e.id = j.continues_from_job_id
				WHERE j.id = :id AND e.customer_account_id = j.customer_account_id AND e.product_deleted_at IS NULL
				""").param("id", jobId).query(Jobs::continuation).optional();
	}

	/**
	 * The Jobs that continue this one, oldest first, whose Products are live. Both queries name only the same
	 * Customer's Jobs, as every writer of the continuation checks.
	 */
	List<Continuation> continuedBy(UUID jobId) {
		return this.jdbc.sql("""
				SELECT l.id, l.product_id, l.title, l.state FROM job.job j JOIN job.job l ON l.continues_from_job_id = j.id
				WHERE j.id = :id AND l.customer_account_id = j.customer_account_id AND l.product_deleted_at IS NULL
				ORDER BY l.created_at, l.id
				""").param("id", jobId).query(Jobs::continuation).list();
	}

	private static Continuation continuation(ResultSet rs, int n) throws SQLException {
		return new Continuation(rs.getObject("id", UUID.class), rs.getObject("product_id", UUID.class),
				rs.getString("title"), JobState.valueOf(rs.getString("state")));
	}

	private UUID insert(UUID customerId, UUID productId, Draft draft, @Nullable UUID continuesFrom) {
		UUID id = this.ids.newId();
		Instant now = this.clock.instant();
		List<Skill> skills = this.catalog.byIds(draft.skillIds());
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    done_check, job_types, skill_ids, skill_names, budget, deadline, self_mentored, wanted_objects,
				    continues_from_job_id, created_at, updated_at)
				VALUES (:id, :product, :customer, 'DRAFT', :title, :problem, :expected, :appUsers, :doneCheck,
				    CAST(:types AS TEXT[]), CAST(:skillIds AS UUID[]), CAST(:skillNames AS TEXT[]), :budget, :deadline,
				    :selfMentored, CAST(:wanted AS TEXT[]), :continuesFrom, :now, :now)
				""")
			.param("id", id)
			.param("product", productId)
			.param("customer", customerId)
			.params(fields(draft, skills))
			.param("continuesFrom", continuesFrom)
			.param("now", Timestamp.from(now))
			.update();
		this.auditLog.record(AuditEntry.of(AuditActor.user(customerId), "job.drafted", AuditObject.of("job.job", id)));
		return id;
	}

	/**
	 * Saves the Customer's Draft and its Product's first-step answers, in one transaction (AD-49).
	 * @throws ApiException {@code NOT_FOUND} for a Job that is not the Customer's; {@code CONFLICT
	 * JOB_NOT_DRAFT} once published; as {@link #check}
	 */
	@Transactional
	void update(UUID customerId, UUID jobId, ProductDrafts.Details product, Draft draft) {
		Job job = lockDraft(customerId, jobId);
		check(draft, job.skillIds());
		this.products.update(customerId, job.productId(), product);
		List<Skill> skills = this.catalog.byIds(draft.skillIds());
		this.jdbc.sql("""
				UPDATE job.job
				SET title = :title, problem = :problem, expected = :expected, app_users = :appUsers,
				    done_check = :doneCheck, job_types = CAST(:types AS TEXT[]), skill_ids = CAST(:skillIds AS UUID[]),
				    skill_names = CAST(:skillNames AS TEXT[]), budget = :budget, deadline = :deadline,
				    self_mentored = :selfMentored, wanted_objects = CAST(:wanted AS TEXT[]), updated_at = :now
				WHERE id = :id
				""")
			.param("id", jobId)
			.params(fields(draft, skills))
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
	}

	/**
	 * Refuses a Draft that breaks a rule: Assessment with another type, more than 10 Skills, an added
	 * Skill that is inactive, or the Self-mentored mode while it is switched off (FR-85).
	 */
	private void check(Draft draft, List<UUID> kept) {
		if (draft.selfMentored() && !this.selfMentoredJobs) {
			throw new ApiException(ErrorCode.GUARD_FAILED, JobReason.SELF_MENTORED_OFF);
		}
		if (draft.jobTypes().contains(JobType.ASSESSMENT) && draft.jobTypes().size() > 1) {
			throw new ApiException(ErrorCode.VALIDATION, JobReason.ASSESSMENT_ALONE);
		}
		Set<UUID> chosen = new LinkedHashSet<>(draft.skillIds());
		this.catalog.requireAtMost(chosen.size(), MAX_SKILLS);
		Set<UUID> added = new LinkedHashSet<>(chosen);
		added.removeAll(kept);
		this.catalog.requireActive(added);
	}

	private static Map<String, Object> fields(Draft draft, List<Skill> skills) {
		Map<String, Object> fields = new java.util.HashMap<>();
		fields.put("title", draft.title().strip());
		fields.put("problem", blankToNull(draft.problem()));
		fields.put("expected", blankToNull(draft.expected()));
		fields.put("appUsers", blankToNull(draft.appUsers()));
		fields.put("doneCheck", blankToNull(draft.doneCheck()));
		fields.put("types", "{" + String.join(",", draft.jobTypes().stream().sorted().map(Enum::name).toList()) + "}");
		fields.put("skillIds", skills.stream().map(Skill::id).toArray(UUID[]::new));
		fields.put("skillNames", skills.stream().map(Skill::name).toArray(String[]::new));
		fields.put("budget", draft.budget() == null ? null : draft.budget().name());
		fields.put("deadline", draft.deadline() == null ? null : Date.valueOf(draft.deadline()));
		fields.put("selfMentored", draft.selfMentored());
		fields.put("wanted", "{" + String.join(",", draft.wantedObjects().stream().sorted().map(Enum::name).toList()) + "}");
		return fields;
	}

	private static @Nullable String blankToNull(@Nullable String text) {
		return text == null || text.isBlank() ? null : text.strip();
	}

	/** The Customer's Jobs, most recently changed first (CUS-7). */
	@Transactional(readOnly = true)
	List<Job> list(UUID customerId) {
		return this.jdbc.sql("SELECT " + COLUMNS + """
				 FROM job.job WHERE customer_account_id = :customer AND product_deleted_at IS NULL ORDER BY updated_at DESC, id
				""").param("customer", customerId).query(Jobs::job).list();
	}

	/** The Customer's Job. */
	@Transactional(readOnly = true)
	Optional<Job> find(UUID customerId, UUID jobId) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM job.job WHERE id = :id AND customer_account_id = :customer AND " + LIVE)
			.param("id", jobId)
			.param("customer", customerId)
			.query(Jobs::job)
			.optional();
	}

	/** The Job's Skills with their stored names and whether each is still active. */
	List<SkillOnJob> skills(Job job) {
		Map<UUID, Boolean> active = new java.util.HashMap<>();
		this.catalog.byIds(job.skillIds()).forEach(skill -> active.put(skill.id(), skill.active()));
		List<SkillOnJob> skills = new ArrayList<>();
		for (int i = 0; i < job.skillIds().size(); i++) {
			UUID id = job.skillIds().get(i);
			skills.add(new SkillOnJob(id, job.skillNames().get(i), active.getOrDefault(id, false)));
		}
		return skills;
	}

	@Transactional(readOnly = true)
	List<Screenshot> screenshots(UUID jobId) {
		return this.jdbc.sql("""
				SELECT file_id, file_name, size_bytes, added_at FROM job.job_screenshot WHERE job_id = :job
				ORDER BY added_at, file_id
				""")
			.param("job", jobId)
			.query((rs, n) -> new Screenshot(rs.getObject("file_id", UUID.class), rs.getString("file_name"),
					rs.getLong("size_bytes"), rs.getTimestamp("added_at").toInstant()))
			.list();
	}

	/** Checks a screenshot, outside any transaction: an image goes through the sandbox (AD-21). */
	PreparedFile prepareScreenshot(UUID customerId, String fileName, byte[] content) {
		return this.files.prepare(new FileUpload(SCREENSHOT_PURPOSE, customerId, fileName, content,
				Set.of(FileKind.IMAGE, FileKind.PDF)));
	}

	/**
	 * Adds a checked screenshot to the Customer's Draft, within 200 MB per Job.
	 * @throws ApiException {@code NOT_FOUND}; {@code CONFLICT JOB_NOT_DRAFT}; {@code VALIDATION JOB_FILE_QUOTA}
	 */
	@Transactional
	Screenshot addScreenshot(UUID customerId, UUID jobId, PreparedFile file) {
		lockDraft(customerId, jobId);
		long used = this.jdbc.sql("SELECT coalesce(sum(size_bytes), 0) FROM job.job_screenshot WHERE job_id = :job")
			.param("job", jobId)
			.query(Long.class)
			.single();
		if (used + file.size() > FILE_QUOTA_BYTES) {
			throw new ApiException(ErrorCode.VALIDATION, JobReason.JOB_FILE_QUOTA);
		}
		StoredFile stored = this.files.store(file);
		Instant now = this.clock.instant();
		this.jdbc.sql("""
				INSERT INTO job.job_screenshot (job_id, file_id, file_name, size_bytes, added_at)
				VALUES (:job, :file, :name, :size, :now)
				""")
			.param("job", jobId)
			.param("file", stored.id())
			.param("name", stored.fileName())
			.param("size", stored.size())
			.param("now", Timestamp.from(now))
			.update();
		this.jdbc.sql("UPDATE job.job SET updated_at = :now WHERE id = :id")
			.param("id", jobId)
			.param("now", Timestamp.from(now))
			.update();
		return new Screenshot(stored.id(), stored.fileName(), stored.size(), now);
	}

	/** Removes a screenshot from the Customer's Draft and deletes the file. */
	@Transactional
	void removeScreenshot(UUID customerId, UUID jobId, UUID fileId) {
		lockDraft(customerId, jobId);
		int removed = this.jdbc.sql("DELETE FROM job.job_screenshot WHERE job_id = :job AND file_id = :file")
			.param("job", jobId)
			.param("file", fileId)
			.update();
		if (removed == 0) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		this.files.delete(fileId);
	}

	/** The Job holding the screenshot, if any. */
	@Transactional(readOnly = true)
	Optional<UUID> screenshotJob(UUID fileId) {
		return this.jdbc.sql("SELECT job_id FROM job.job_screenshot WHERE file_id = :file")
			.param("file", fileId)
			.query(UUID.class)
			.optional();
	}

	/** Locks the Job row for a transition (AD-4: the Job row comes first in the lock order). */
	Optional<Job> lock(UUID jobId) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM job.job WHERE id = :id AND " + LIVE + " FOR UPDATE")
			.param("id", jobId)
			.query(Jobs::job)
			.optional();
	}

	private Job lockDraft(UUID customerId, UUID jobId) {
		Job job = this.jdbc.sql("SELECT " + COLUMNS + " FROM job.job WHERE id = :id AND customer_account_id = :customer AND " + LIVE
				+ " FOR UPDATE")
			.param("id", jobId)
			.param("customer", customerId)
			.query(Jobs::job)
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		if (job.state() != JobState.DRAFT) {
			throw new ApiException(ErrorCode.CONFLICT, JobReason.JOB_NOT_DRAFT);
		}
		return job;
	}

	static Job job(ResultSet rs, int n) throws SQLException {
		Date deadline = rs.getDate("deadline");
		String budget = rs.getString("budget");
		return new Job(rs.getObject("id", UUID.class), rs.getObject("product_id", UUID.class),
				rs.getObject("customer_account_id", UUID.class), JobState.valueOf(rs.getString("state")),
				rs.getString("title"), rs.getString("problem"), rs.getString("expected"), rs.getString("app_users"),
				rs.getString("done_check"),
				Arrays.stream(strings(rs.getArray("job_types"))).map(JobType::valueOf).sorted().toList(),
				Arrays.stream((Object[]) rs.getArray("skill_ids").getArray()).map(UUID.class::cast).toList(),
				Arrays.asList(strings(rs.getArray("skill_names"))), budget == null ? null : Budget.valueOf(budget),
				deadline == null ? null : deadline.toLocalDate(), rs.getTimestamp("created_at").toInstant(),
				rs.getTimestamp("updated_at").toInstant(), rs.getLong("version"), instant(rs.getTimestamp("opened_at")),
				instant(rs.getTimestamp("lapses_at")), instant(rs.getTimestamp("frozen_at")),
				rs.getObject("agreement_version_no", Integer.class), instant(rs.getTimestamp("hidden_at")),
				rs.getObject("mentor_account_id", UUID.class), rs.getObject("selected_application_id", UUID.class),
				instant(rs.getTimestamp("selected_at")), rs.getBoolean("self_mentored"),
				Arrays.stream(strings(rs.getArray("wanted_objects"))).map(HandoverObject::valueOf).sorted().toList(),
				rs.getObject("has_repositories", Boolean.class));
	}

	private static @Nullable Instant instant(@Nullable Timestamp timestamp) {
		return timestamp == null ? null : timestamp.toInstant();
	}

	private static String[] strings(Array array) throws SQLException {
		return (String[]) array.getArray();
	}

}
