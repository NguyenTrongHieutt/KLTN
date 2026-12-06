package vn.vibefix.job.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import vn.vibefix.identity.ActiveAccount;
import vn.vibefix.job.HandoverObject;
import vn.vibefix.job.JobRole;
import vn.vibefix.job.JobRules;
import vn.vibefix.job.internal.Agreements.AccessLevel;
import vn.vibefix.job.internal.Agreements.Content;
import vn.vibefix.job.internal.Agreements.CriterionInput;
import vn.vibefix.job.internal.Agreements.Draft;
import vn.vibefix.job.internal.Agreements.Environment;
import vn.vibefix.job.internal.Agreements.ExternalAccessInput;
import vn.vibefix.job.internal.Agreements.MilestoneInput;
import vn.vibefix.job.internal.Agreements.Problem;
import vn.vibefix.job.internal.Agreements.SaveCommand;
import vn.vibefix.job.internal.Agreements.Version;
import vn.vibefix.job.internal.Agreements.VersionSummary;
import vn.vibefix.job.internal.AgreementReviews.Approval;
import vn.vibefix.job.internal.AgreementReviews.ChangeRequest;
import vn.vibefix.job.internal.AgreementReviews.Comment;
import vn.vibefix.job.internal.AgreementReviews.Confirmed;
import vn.vibefix.job.internal.AgreementReviews.TargetKind;
import vn.vibefix.job.internal.Jobs.Job;
import vn.vibefix.shared.Access;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.Caller;
import vn.vibefix.shared.CurrentCaller;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.Gate;

/**
 * JOB-6 "Thỏa thuận" (FR-16, FR-17, AD-29): the Job's Mentor reads, saves, shares, and confirms the
 * draft; the Customer reads the shared versions, comments, asks for changes, and approves, and finds
 * nothing before the first share (SG-31). Payment shares and {@code crewVersion} never reach the
 * Customer (AD-41).
 */
@RestController
@Access(Gate.SIGNED_IN)
class AgreementController {

	record CriterionRequest(@NotNull UUID id, @NotNull @Size(max = 500) String statement,
			@NotNull @Size(max = 2000) String checkSteps) {
	}

	record MilestoneRequest(@NotNull UUID id, @NotNull @Size(max = 120) String title,
			@Nullable @Min(1000) @Max(1_000_000_000) Long priceVnd, @Nullable LocalDate dueOn,
			@Min(0) @Max(10) int revisionRounds, @NotNull @Size(max = Agreements.MAX_CRITERIA) List<@Valid CriterionRequest> criteria,
			@Nullable Set<@NotNull HandoverObject> objects) {
	}

	record ExternalAccessRequest(@NotNull UUID id, @NotNull @Size(max = 120) String system,
			@NotNull @Size(max = 300) String purpose, @NotNull Environment environment, @NotNull AccessLevel accessLevel) {
	}

	/** "Lưu bản nháp": the whole draft at the revision the editor loaded (AD-23). */
	record SaveRequest(@NotNull Integer revision, @NotNull @Size(max = 4000) String scope,
			@Nullable @Min(1000) @Max(1_000_000_000) Long priceVnd,
			@NotNull @Size(max = Agreements.MAX_SKILLS) List<UUID> skillIds,
			@NotNull @Size(max = Agreements.MAX_MILESTONES) List<@Valid MilestoneRequest> milestones,
			@NotNull @Size(max = Agreements.MAX_EXTERNAL_ACCESS) List<@Valid ExternalAccessRequest> externalAccess) {
	}

	record ShareRequest(@NotNull Integer revision) {
	}

	/** "Góp ý" on the scope ({@code targetId} absent) or one entity of the latest shared version. */
	record AgreementCommentRequest(@NotNull Integer versionNo, @NotNull TargetKind targetKind, @Nullable UUID targetId,
			@NotBlank @Size(max = 1000) String body) {
	}

	/** "Yêu cầu sửa", with the Milestone order when the Customer reordered. */
	record AgreementChangesRequest(@NotNull Long version, @NotNull Integer versionNo, @NotBlank @Size(max = 2000) String note,
			@Nullable @Size(max = Agreements.MAX_MILESTONES) List<UUID> milestoneOrder) {
	}

	/** "Duyệt thỏa thuận": N-6 for a Code Job and the External Access entries marked as live systems. */
	record AgreementApproveRequest(@NotNull Long version, @NotNull Integer versionNo, boolean freezeCommitment,
			@NotNull @Size(max = Agreements.MAX_EXTERNAL_ACCESS) List<UUID> liveAccessIds) {
	}

	/**
	 * "Xác nhận thỏa thuận" at the {@code Job.version} and {@code crewVersion} the screen loaded. The last three fields are
	 * the one step of a Self-mentored Job (AD-47, B-11) and are read there only.
	 * @param revision the draft revision the screen loaded
	 * @param freezeCommitment N-6, which a Code Job needs
	 * @param liveAccessIds the External Access entries marked as live systems
	 */
	record AgreementConfirmRequest(@NotNull Long version, @NotNull Long crewVersion, @Nullable @Min(0) Integer revision,
			@Nullable Boolean freezeCommitment,
			@Nullable @Size(max = Agreements.MAX_EXTERNAL_ACCESS) List<@NotNull UUID> liveAccessIds) {
	}

	record AgreementCommentView(UUID id, int versionNo, TargetKind targetKind, @Nullable UUID targetId, String body,
			Instant createdAt) {
	}

	record AgreementChangeRequestView(int versionNo, String note, @Nullable List<UUID> milestoneOrder, Instant createdAt) {
	}

	/** The confirmed Agreement: version, the approved draft, the confirmers' times, the usernames. */
	record ConfirmedAgreementView(int versionNo, int draftVersionNo, List<String> crew, List<UUID> liveAccessIds,
			boolean freezeCommitted, Instant approvedAt, Instant confirmedAt, Content content) {
	}

	/**
	 * What the Customer said about the latest shared version, for the Mentor's editor.
	 * @param approvedAt when the Customer approved the latest shared version, if they did
	 * @param draftMatchesShared the live draft says what the latest shared version says
	 */
	record AgreementReviewView(@Nullable Integer latestVersionNo, List<AgreementCommentView> comments,
			@Nullable AgreementChangeRequestView changeRequest, @Nullable Instant approvedAt, boolean draftMatchesShared) {
	}

	/** The selected Application's quote, which the draft is compared with (FR-16). */
	record QuoteView(long priceVnd, int timelineDays) {
	}

	/**
	 * The Mentor's editor: the live draft, what keeps it from being shared, and the Customer's review.
	 * @param reworkDays the Job's copied {@code REWORK_DAYS}, for the note on due dates (FR-87)
	 * @param selfMentored a Self-mentored Job (FR-85): the editor's one reader confirms alone, with no share and no review
	 * @param wantedObjects the posting's hint (R90), which a new Milestone starts from; it binds nobody
	 * @param codeAllowed whether a Milestone may name code: the Job's Product has a linked repository (Story 26.2)
	 */
	record AgreementDraftView(int revision, Content content, List<Problem> problems, @Nullable QuoteView quote,
			List<VersionSummary> versions, JobState state, AgreementReviewView review,
			@Nullable ConfirmedAgreementView confirmed, int reworkDays, boolean selfMentored,
			List<HandoverObject> wantedObjects, boolean codeAllowed) {
	}

	/**
	 * A shared version as the Customer reads it.
	 * @param crew the GitHub usernames of the {@code ACTIVE} members, in the order they joined: never a pick, a name,
	 * a profile or a share (FR-75, R15, A-05)
	 * @param agreementStartedAt J4's time, from which the timeline is compared with the quote
	 * @param changeRequested an open change request names this version
	 * @param approvedAt when the Customer approved this version, if they did
	 * @param reworkDays the Job's copied {@code REWORK_DAYS}, for the note on due dates (FR-87)
	 */
	record AgreementVersionView(int versionNo, Instant sharedAt, Content content,
			List<VersionSummary> versions, @Nullable QuoteView quote, List<String> crew,
			int latestVersionNo, @Nullable Instant agreementStartedAt, List<AgreementCommentView> comments,
			boolean changeRequested, @Nullable Instant approvedAt, @Nullable ConfirmedAgreementView confirmed,
			int reworkDays) {
	}

	private final Agreements agreements;

	private final Jobs jobs;

	private final ActiveAccount gate;

	private final CurrentCaller callers;

	private final JdbcClient jdbc;

	private final CrewService crews;

	private final AgreementReviews reviews;

	private final JobRoleReader roles;

	private final JobRules rules;

	AgreementController(Agreements agreements, Jobs jobs, ActiveAccount gate, CurrentCaller callers, JdbcClient jdbc,
			CrewService crews, AgreementReviews reviews, JobRoleReader roles, JobRules rules) {
		this.roles = roles;
		this.rules = rules;
		this.crews = crews;
		this.reviews = reviews;
		this.agreements = agreements;
		this.jobs = jobs;
		this.gate = gate;
		this.callers = callers;
		this.jdbc = jdbc;
	}

	@GetMapping("/api/v1/mentor/jobs/{jobId}/agreement")
	AgreementDraftView draft(@PathVariable UUID jobId) {
		Job job = mentorJob(mentorOf(jobId), jobId);
		Draft draft = this.agreements.draft(job).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		return view(job, draft);
	}

	@PutMapping("/api/v1/mentor/jobs/{jobId}/agreement")
	AgreementDraftView save(@PathVariable UUID jobId, @Valid @RequestBody SaveRequest body) {
		UUID mentor = mentorOf(jobId);
		Draft draft = this.agreements.save(mentor, jobId, new SaveCommand(body.revision(), body.scope(), body.priceVnd(),
				body.skillIds(),
				body.milestones().stream().map(milestone -> new MilestoneInput(milestone.id(), milestone.title(),
						milestone.priceVnd(), milestone.dueOn(), milestone.revisionRounds(),
						milestone.criteria().stream()
							.map(criterion -> new CriterionInput(criterion.id(), criterion.statement(), criterion.checkSteps()))
							.toList(), milestone.objects())).toList(),
				body.externalAccess().stream().map(access -> new ExternalAccessInput(access.id(), access.system(),
						access.purpose(), access.environment(), access.accessLevel())).toList()));
		return view(mentorJob(mentor, jobId), draft);
	}

	/** "Gửi cho khách hàng" (FR-16). A Self-mentored Job has no share step: its Customer finds nothing here (B-11). */
	@PostMapping("/api/v1/mentor/jobs/{jobId}/agreement/share")
	AgreementDraftView share(@PathVariable UUID jobId, @Valid @RequestBody ShareRequest body) {
		UUID mentor = mentorOf(jobId);
		if (this.roles.roleOf(jobId, this.callers.get()).isSelfMentor()) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		this.agreements.share(mentor, jobId, body.revision());
		Job job = mentorJob(mentor, jobId);
		return view(job, this.agreements.draft(job).orElseThrow());
	}

	/**
	 * "Xác nhận thỏa thuận" (FR-17): the confirmed Agreement version 1, waiting for no Crew condition (R7). In a
	 * Self-mentored Job it is the one step, on the live draft, with the Freeze Commitment for a Code Job (AD-47, B-11).
	 */
	@PostMapping("/api/v1/mentor/jobs/{jobId}/agreement/confirm")
	AgreementDraftView confirmAgreement(@PathVariable UUID jobId, @Valid @RequestBody AgreementConfirmRequest body) {
		UUID mentor = mentorOf(jobId);
		this.reviews.confirm(mentor, jobId, body.version(), body.crewVersion(), new AgreementReviews.Alone(body.revision(),
				Boolean.TRUE.equals(body.freezeCommitment()), body.liveAccessIds() == null ? List.of() : body.liveAccessIds()));
		Job job = mentorJob(mentor, jobId);
		return view(job, this.agreements.draft(job).orElseThrow());
	}

	/** "Góp ý" (FR-16). */
	@PostMapping("/api/v1/jobs/{jobId}/agreement/comments")
	@ResponseStatus(HttpStatus.CREATED)
	AgreementCommentView commentOnAgreement(@PathVariable UUID jobId, @Valid @RequestBody AgreementCommentRequest body) {
		return commentView(this.reviews.comment(reviewerOf(jobId), jobId, body.versionNo(), body.targetKind(),
				body.targetId(), body.body()));
	}

	/** "Yêu cầu sửa" (FR-16). */
	@PostMapping("/api/v1/jobs/{jobId}/agreement/changes")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void requestAgreementChanges(@PathVariable UUID jobId, @Valid @RequestBody AgreementChangesRequest body) {
		this.reviews.requestChanges(reviewerOf(jobId), jobId, body.version(), body.versionNo(), body.note(),
				body.milestoneOrder());
	}

	/** "Duyệt thỏa thuận" (FR-17). */
	@PostMapping("/api/v1/jobs/{jobId}/agreement/approve")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void approveAgreement(@PathVariable UUID jobId, @Valid @RequestBody AgreementApproveRequest body) {
		this.reviews.approve(reviewerOf(jobId), jobId, body.version(), body.versionNo(), body.freezeCommitment(),
				body.liveAccessIds());
	}

	/** The Customer's Thỏa thuận tab: a shared version, the latest by default. */
	@GetMapping("/api/v1/jobs/{jobId}/agreement")
	AgreementVersionView customer(@PathVariable UUID jobId, @RequestParam(required = false) @Nullable Integer version) {
		Job job = this.jobs.find(customerOf(jobId), jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		Version shared = this.agreements.version(job.id(), version).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		int latest = this.agreements.version(job.id(), null).map(Version::versionNo).orElse(shared.versionNo());
		// AD-20, A-05: the Customer sees the active members' GitHub usernames only, never a pick.
		List<String> usernames = this.crews.activeUsernames(job.id());
		return new AgreementVersionView(shared.versionNo(), shared.sharedAt(), shared.content(),
				this.agreements.versions(job.id()), quote(job.id()), usernames, latest,
				startedAt(job.id()), this.reviews.comments(job.id(), shared.versionNo()).stream().map(this::commentView).toList(),
				this.reviews.openChangeRequest(job.id()).filter(request -> request.versionNo() == shared.versionNo()).isPresent(),
				this.reviews.approval(job.id(), shared.versionNo()).map(Approval::approvedAt).orElse(null),
				this.reviews.confirmed(job.id()).map(this::confirmedView).orElse(null), reworkDays(job.id()));
	}

	private AgreementDraftView view(Job job, Draft draft) {
		Version shared = this.agreements.version(job.id(), null).orElse(null);
		Integer latest = shared == null ? null : shared.versionNo();
		AgreementReviewView review = new AgreementReviewView(latest,
				latest == null ? List.of() : this.reviews.comments(job.id(), latest).stream().map(this::commentView).toList(),
				this.reviews.openChangeRequest(job.id()).map(this::changeRequestView).orElse(null),
				latest == null ? null : this.reviews.approval(job.id(), latest).map(Approval::approvedAt).orElse(null),
				shared != null && this.reviews.draftMatchesShared(job, shared));
		boolean codeAllowed = this.agreements.codeAllowed(job);
		return new AgreementDraftView(draft.revision(), draft.content(), this.agreements.problems(draft.content(), codeAllowed),
				quote(job.id()), this.agreements.versions(job.id()), job.state(), review,
				this.reviews.confirmed(job.id()).map(this::confirmedView).orElse(null), reworkDays(job.id()),
				job.selfMentored(), job.wantedObjects(), codeAllowed);
	}

	/** The days a rework gets at least (FR-87), as the Job was published with them. */
	private int reworkDays(UUID jobId) {
		return this.rules.value(jobId, DueDates.REWORK_RULE, DueDates.DEFAULT_REWORK_DAYS);
	}

	private AgreementCommentView commentView(Comment comment) {
		return new AgreementCommentView(comment.id(), comment.versionNo(), comment.targetKind(), comment.targetId(), comment.body(),
				comment.createdAt());
	}

	private AgreementChangeRequestView changeRequestView(ChangeRequest request) {
		return new AgreementChangeRequestView(request.versionNo(), request.note(), request.milestoneOrder(), request.createdAt());
	}

	private ConfirmedAgreementView confirmedView(Confirmed confirmed) {
		return new ConfirmedAgreementView(confirmed.versionNo(), confirmed.draftVersionNo(), confirmed.crew(),
				confirmed.liveAccessIds(), confirmed.freezeCommitted(), confirmed.approvedAt(), confirmed.confirmedAt(),
				confirmed.content());
	}

	/** J4's time: the Agreement deadline less the Agreement period (FR-40). */
	private @Nullable Instant startedAt(UUID jobId) {
		return this.jdbc.sql("SELECT agreement_due_at FROM job.job WHERE id = :id")
			.param("id", jobId)
			.query(Timestamp.class)
			.optional()
			.map(due -> due.toInstant().minus(StallDeadlines.period(this.jdbc, jobId, JobState.AGREEMENT)))
			.orElse(null);
	}

	/** The Job's Customer calling, by their role in the Job (AD-43); anyone else finds nothing. */
	private UUID customerOf(UUID jobId) {
		Caller caller = this.callers.get();
		if (!this.roles.roleOf(jobId, caller).isCustomer()) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		return caller.requireAccountId();
	}

	/**
	 * The Customer who reviews a Mentor's draft, calling: the Customer of a normal Job. The Customer of a Self-mentored
	 * Job drafts and confirms alone, so the review steps find nothing for them (AD-47 exception 3, B-11).
	 */
	private UUID reviewerOf(UUID jobId) {
		Caller caller = this.callers.get();
		JobRole role = this.roles.roleOf(jobId, caller);
		if (!role.isCustomer() || role.isSelfMentor()) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		return caller.requireAccountId();
	}

	private @Nullable QuoteView quote(UUID jobId) {
		return this.jdbc.sql("""
				SELECT quote_price_vnd, quote_timeline_days FROM job.job
				WHERE id = :id AND quote_price_vnd IS NOT NULL AND quote_timeline_days IS NOT NULL
				""").param("id", jobId)
			.query((rs, n) -> new QuoteView(rs.getLong("quote_price_vnd"), rs.getInt("quote_timeline_days")))
			.optional()
			.orElse(null);
	}

	private Job mentorJob(UUID mentor, UUID jobId) {
		return this.jdbc.sql("SELECT " + Jobs.COLUMNS + " FROM job.job WHERE id = :id AND mentor_account_id = :mentor AND " + Jobs.LIVE)
			.param("id", jobId)
			.param("mentor", mentor)
			.query(Jobs::job)
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
	}

	/** The Job's Mentor calling, by their role in the Job (AD-43), unlocked; anyone else finds nothing. */
	private UUID mentorOf(UUID jobId) {
		Caller caller = this.callers.get();
		if (!this.roles.roleOf(jobId, caller).isMentor()) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		UUID mentor = caller.requireAccountId();
		this.gate.requireActiveAccount(mentor);
		return mentor;
	}

}
