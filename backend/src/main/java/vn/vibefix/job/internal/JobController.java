package vn.vibefix.job.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import vn.vibefix.files.PreparedFile;
import vn.vibefix.identity.ActiveAccount;
import vn.vibefix.identity.GitHubGate;
import vn.vibefix.identity.MentorDirectory;
import vn.vibefix.job.HandoverObject;
import vn.vibefix.job.JobSelection;
import vn.vibefix.job.internal.JobLifecycle.Actor;
import vn.vibefix.job.internal.Jobs.Continuation;
import vn.vibefix.job.internal.Jobs.Draft;
import vn.vibefix.job.internal.Jobs.Job;
import vn.vibefix.job.internal.Jobs.Screenshot;
import vn.vibefix.job.internal.Jobs.SkillOnJob;
import vn.vibefix.product.AiTool;
import vn.vibefix.product.ProductDirectory;
import vn.vibefix.product.ProductDrafts;
import vn.vibefix.product.ProductLinks;
import vn.vibefix.shared.Access;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.Caller;
import vn.vibefix.shared.CurrentCaller;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.Gate;

/**
 * CUS-6, CUS-7, and JOB-1 (FR-9, AD-20): a Customer's Jobs with their guided answers, Job Types,
 * Skills, budget range, deadline, and screenshots, published (J1, or J11 for a Self-mentored Job) and withdrawn (J2) through
 * {@link JobLifecycle}. Only the Job's Customer reads, edits, or moves one; any other caller finds
 * nothing.
 */
@RestController
@RequestMapping("/api/v1/jobs")
@Access(Gate.SIGNED_IN)
class JobController {

	/**
	 * CUS-6's first step, "Sản phẩm của bạn" (FR-7, AD-49): the Product the Draft creates, and saves with each save.
	 * @param demoUrl the running demo's {@code https} address, optional
	 */
	record JobProductRequest(@NotBlank @Size(max = 80) String name, @NotBlank @Size(max = 1000) String description,
			@NotNull @NotEmpty Set<@NotNull AiTool> tools,
			@Nullable @Size(max = 300) @Pattern(regexp = "^https://\\S+$") String demoUrl) {

		ProductDrafts.Details details() {
			return new ProductDrafts.Details(this.name, this.description, this.tools, this.demoUrl);
		}

	}

	/**
	 * What CUS-6 sends; every answer but the Product's step and the title may wait until publishing.
	 * @param product the first step, which a new Draft creates its Product from (AD-49)
	 * @param selfMentored "Tôi tự hướng dẫn" (FR-85); absent means a normal Job
	 * @param wantedObjects the answer to "Bạn muốn nhận gì?" (R90), a hint; absent means no answer
	 * @param continuesFromJobId on a new Draft only, "Đăng công việc tiếp nối" (R75): the Customer's Closed Job it
	 * continues from; ignored when a Draft is saved again
	 */
	record JobDraftRequest(@NotNull @Valid JobProductRequest product, @NotBlank @Size(max = 120) String title,
			@Nullable @Size(max = 2000) String problem, @Nullable @Size(max = 2000) String expected,
			@Nullable @Size(max = 1000) String appUsers, @Nullable @Size(max = 1000) String doneCheck,
			@NotNull Set<@NotNull JobType> jobTypes, @NotNull List<@NotNull UUID> skillIds, @Nullable Budget budget,
			@Nullable LocalDate deadline, @Nullable Boolean selfMentored,
			@Nullable Set<@NotNull HandoverObject> wantedObjects, @Nullable UUID continuesFromJobId) {

		Draft draft() {
			return new Draft(this.title, this.problem, this.expected, this.appUsers, this.doneCheck, this.jobTypes,
					this.skillIds, this.budget, this.deadline, Boolean.TRUE.equals(this.selfMentored),
					this.wantedObjects == null ? Set.of() : Set.copyOf(this.wantedObjects));
		}

	}

	record JobCreatedView(UUID id) {
	}

	/**
	 * CUS-6's link step: the repository's GitHub address, and the version of each of the three statements the
	 * Customer acknowledged (FR-7).
	 */
	record JobRepositoryRequest(@NotBlank @Size(max = 300) String repositoryUrl,
			@Nullable @Size(max = 20) String publicNoticeVersion, @Nullable @Size(max = 20) String copyPermissionVersion,
			@Nullable @Size(max = 20) String detectionNoticeVersion) {
	}

	/** The repository now linked to the Job's Product. */
	record JobRepositoryView(UUID productId, String repositoryFullName) {
	}

	/** What "Đăng tin" sends for a Self-mentored Job: the version of notice N-34 the Customer read (FR-85). */
	record JobPublishRequest(@Nullable @Size(max = 20) String selfMentoredNoticeVersion) {
	}

	record SkillView(UUID id, String name, boolean active) {
	}

	record ScreenshotView(UUID fileId, String fileName, long sizeBytes, Instant addedAt, String url) {

		static ScreenshotView of(Screenshot screenshot) {
			return new ScreenshotView(screenshot.fileId(), screenshot.fileName(), screenshot.sizeBytes(),
					screenshot.addedAt(), "/api/v1/files/" + screenshot.fileId());
		}

	}

	/** The Job's Mentor from J3 on, as the Customer sees them. */
	record JobMentorView(String displayName, @Nullable String githubLogin) {
	}

	/**
	 * A Job this one continues from or is continued by (R75, R99), with its Product, for CUS-4's "Tiếp nối từ" and
	 * "Được tiếp nối bởi".
	 * @param repositoryUrl on {@code continuesFrom} only, the earlier Product's linked repository, which CUS-6's link
	 * step offers pre-filled and never links by itself (R75)
	 */
	record JobContinuationView(UUID jobId, String title, JobState state, UUID productId, String productName,
			@Nullable String repositoryUrl) {
	}

	/**
	 * One Job as CUS-6 edits it and JOB-1 shows it; an Open Job Post has its opening and lapse times,
	 * and from J3 on the Job has its Mentor and the NDA's due time (FR-15). A Self-mentored Job ({@code selfMentored},
	 * FR-85) names no Mentor apart from its Customer and has no NDA. Whether CUS-6 offers the mode is in the session.
	 * @param wantedObjects the Customer's hint of what they want to receive (R90); empty when they answered nothing
	 * @param continuesFrom the Job this one continues from (R75), while its Product is live
	 * @param continuedBy the Jobs that continue this one, oldest first, whose Products are live
	 */
	record JobView(UUID id, UUID productId, String productName, JobState state, String title, @Nullable String problem,
			@Nullable String expected, @Nullable String appUsers, @Nullable String doneCheck, List<JobType> jobTypes,
			List<SkillView> skills, @Nullable Budget budget, @Nullable LocalDate deadline, List<ScreenshotView> screenshots,
			Instant createdAt, Instant updatedAt, long version, @Nullable Instant openedAt, @Nullable Instant lapsesAt,
			@Nullable JobMentorView mentor, @Nullable Instant selectedAt, @Nullable Instant ndaDueAt,
			boolean canCancelSelection, boolean agreementShared, boolean agreementConfirmed, boolean selfMentored,
			List<HandoverObject> wantedObjects, @Nullable JobContinuationView continuesFrom,
			List<JobContinuationView> continuedBy) {
	}

	/** A decision at the Job version the screen loaded (AD-23). */
	record DecisionRequest(@NotNull Long version) {
	}

	/** One Job as CUS-7 lists it. */
	record JobSummaryView(UUID id, UUID productId, String productName, JobState state, String title,
			List<JobType> jobTypes, Instant updatedAt) {
	}

	private final Jobs jobs;

	private final JobLifecycle lifecycle;

	private final ProductDirectory products;

	private final MentorDirectory mentors;

	private final Agreements agreements;

	private final CurrentCaller callers;

	private final Clock clock;

	private final GitHubGate gitHub;

	private final JobRoleReader roles;

	private final ActiveAccount active;

	private final RepositoryLinks repositoryLinks;

	JobController(Jobs jobs, JobLifecycle lifecycle, ProductDirectory products, MentorDirectory mentors,
			Agreements agreements, CurrentCaller callers, Clock clock, GitHubGate gitHub, JobRoleReader roles,
			ActiveAccount active, RepositoryLinks repositoryLinks) {
		this.repositoryLinks = repositoryLinks;
		this.gitHub = gitHub;
		this.active = active;
		this.roles = roles;
		this.jobs = jobs;
		this.agreements = agreements;
		this.lifecycle = lifecycle;
		this.products = products;
		this.mentors = mentors;
		this.callers = callers;
		this.clock = clock;
	}

	/** CUS-7: the Customer's Jobs, most recently changed first. */
	@GetMapping
	List<JobSummaryView> jobs() {
		Map<UUID, String> names = new HashMap<>();
		return this.jobs.list(customer())
			.stream()
			.map(job -> new JobSummaryView(job.id(), job.productId(), productName(names, job.productId()), job.state(),
					job.title(), job.jobTypes(), job.updatedAt()))
			.toList();
	}

	/**
	 * CUS-6 "Lưu nháp" on a new Job: the Draft and its Product, created together (AD-49, R73). No GitHub account is
	 * needed (D1), and at most 5 Drafts a day are created ({@code RATE_LIMITED PRODUCT_LIMIT}, R80). With
	 * {@code continuesFromJobId} it is "Đăng công việc tiếp nối" (AD-20 "Post a follow-up Job", R75): only the
	 * Customer of that Job, which must be Closed; anyone else finds nothing.
	 * @throws ApiException {@code CONFLICT JOB_NOT_CLOSED}; as
	 * {@link Jobs#create(UUID, ProductDrafts.Details, Draft, UUID)}
	 */
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	JobCreatedView create(@Valid @RequestBody JobDraftRequest body) {
		return new JobCreatedView(
				this.jobs.create(customer(), body.product().details(), body.draft(), body.continuesFromJobId()));
	}

	@GetMapping("/{jobId}")
	JobView job(@PathVariable UUID jobId) {
		return view(this.jobs.find(customerOf(jobId), jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND)));
	}

	/** CUS-6 "Lưu nháp" on the Customer's Draft, with its Product's first step (AD-49). */
	@PutMapping("/{jobId}")
	JobView update(@PathVariable UUID jobId, @Valid @RequestBody JobDraftRequest body) {
		UUID customer = customerOf(jobId);
		this.jobs.update(customer, jobId, body.product().details(), body.draft());
		return view(this.jobs.find(customer, jobId).orElseThrow());
	}

	/**
	 * The link step of the posting form and the Job page (AD-49, R76, R82): a GitHub repository of the Customer's
	 * becomes the Source Repository of the Job's Product, with the three statements, in place of the one it had. The
	 * Job's Customer only, the combined role included; anyone else finds nothing. Then GitHub must be linked (FR-80)
	 * and the Job must be in a link window (a Draft, Open, Selecting, or in Agreement with no confirmed version; or
	 * Closing with its closing choice open and no repository, once, Story 26.8), before anything is counted or read;
	 * the link, its "Kiểm tra" limit and its order are {@link ProductLinks#link}'s. Under the Job's lock the window
	 * and the GitHub link, with the account's standing, are checked again; at the closing choice, where a link is
	 * never taken back, the account is held until the link commits, so GitHub cannot be unlinked beside it.
	 * @throws ApiException {@code FORBIDDEN GITHUB_NOT_LINKED}; {@code GUARD_FAILED REPOSITORY_LINK_FIXED}; at the
	 * closing choice also {@code GUARD_FAILED WORKFLOW_FILES_CHANGED}, {@code GUARD_FAILED GITHUB_UNAVAILABLE} and
	 * {@code GUARD_FAILED REPOSITORY_HAS_RUNNING_JOB}; as {@link ProductLinks#link}
	 */
	@PutMapping("/{jobId}/repository")
	JobRepositoryView linkRepository(@PathVariable UUID jobId, @Valid @RequestBody JobRepositoryRequest body) {
		UUID customer = customerOf(jobId);
		this.gitHub.requireGitHubLinked(customer);
		ProductLinks.Linked linked = this.repositoryLinks.link(customer, jobId, new ProductLinks.Link(body.repositoryUrl(),
				body.publicNoticeVersion(), body.copyPermissionVersion(), body.detectionNoticeVersion()),
				() -> this.gitHub.requireGitHubLinked(customer), () -> this.gitHub.requireGitHubLinkedHeld(customer));
		return new JobRepositoryView(linked.productId(), linked.repositoryFullName());
	}

	/**
	 * Removes the Job's repository link in the same window (AD-49, R82); the Job's Customer only. A Job with no link
	 * answers the same and nothing changes. No GitHub gate: an account with a linked repository cannot unlink GitHub.
	 * @throws ApiException {@code GUARD_FAILED REPOSITORY_LINK_FIXED} outside the window
	 */
	@DeleteMapping("/{jobId}/repository")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void unlinkRepository(@PathVariable UUID jobId) {
		this.repositoryLinks.unlink(customerOf(jobId), jobId);
	}

	/**
	 * CUS-6 "Đăng tin", after N-3: J1 makes a normal Job's Draft an Open Job Post (FR-9), with or without a linked
	 * GitHub account (D1, R78). A Self-mentored Job's Draft takes J11 instead, after N-34, and enters Agreement at
	 * once (FR-85): the mode records the Customer as the Job's Mentor, so GitHub must be linked (FR-80, R79). The step
	 * checks the Draft's mode again under the Job's lock.
	 */
	@PostMapping("/{jobId}/publish")
	JobView publish(@PathVariable UUID jobId, @Valid @RequestBody(required = false) @Nullable JobPublishRequest body) {
		UUID customer = customerOf(jobId);
		Job job = this.jobs.find(customer, jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		if (!job.selfMentored()) {
			return transition(jobId, Transition.J1);
		}
		this.gitHub.requireGitHubLinked(customer);
		String notice = body == null ? null : body.selfMentoredNoticeVersion();
		this.lifecycle.apply(Transition.J11, jobId, Actor.user(customer), Trigger.USER,
				notice == null ? Map.of() : Map.of("noticeVersion", notice));
		return view(this.jobs.find(customer, jobId).orElseThrow());
	}

	/** JOB-1 "Rút tin": J2 returns the Open Job Post to Draft (FR-9). */
	@PostMapping("/{jobId}/withdraw")
	JobView withdraw(@PathVariable UUID jobId) {
		return transition(jobId, Transition.J2);
	}

	/**
	 * JOB-1 "Hủy lựa chọn" (FR-15): once the signature period passed without a signature, J5 returns
	 * the Job to Open at the version the screen loaded.
	 */
	@PostMapping("/{jobId}/selection/cancel")
	JobView cancelSelection(@PathVariable UUID jobId, @Valid @RequestBody DecisionRequest body) {
		UUID customer = customerOf(jobId);
		this.jobs.find(customer, jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		this.lifecycle.apply(Transition.J5, jobId, Actor.user(customer), Trigger.USER, body.version(), Map.of());
		return view(this.jobs.find(customer, jobId).orElseThrow());
	}

	private JobView transition(UUID jobId, Transition transition) {
		UUID customer = customerOf(jobId);
		this.jobs.find(customer, jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		this.lifecycle.apply(transition, jobId, Actor.user(customer), Trigger.USER);
		return view(this.jobs.find(customer, jobId).orElseThrow());
	}

	/** CUS-6 screenshots: an image or a PDF of at most 10 MB, within 200 MB per Job (FR-9, NFR-3). */
	@PostMapping(path = "/{jobId}/screenshots", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	ScreenshotView addScreenshot(@PathVariable UUID jobId, @RequestPart("file") MultipartFile file) {
		UUID customer = customerOf(jobId);
		this.jobs.find(customer, jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		byte[] content;
		try {
			content = file.getBytes();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename();
		PreparedFile prepared = this.jobs.prepareScreenshot(customer, name, content);
		return ScreenshotView.of(this.jobs.addScreenshot(customer, jobId, prepared));
	}

	@DeleteMapping("/{jobId}/screenshots/{screenshotId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void removeScreenshot(@PathVariable UUID jobId, @PathVariable UUID screenshotId) {
		this.jobs.removeScreenshot(customerOf(jobId), jobId, screenshotId);
	}

	private JobView view(Job job) {
		List<SkillView> skills = this.jobs.skills(job)
			.stream()
			.map((SkillOnJob skill) -> new SkillView(skill.id(), skill.name(), skill.active()))
			.toList();
		return new JobView(job.id(), job.productId(), productName(new HashMap<>(), job.productId()), job.state(),
				job.title(), job.problem(), job.expected(), job.appUsers(), job.doneCheck(), job.jobTypes(), skills,
				job.budget(), job.deadline(), this.jobs.screenshots(job.id()).stream().map(ScreenshotView::of).toList(),
				job.createdAt(), job.updatedAt(), job.version(), job.openedAt(), job.lapsesAt(),
				// A Self-mentored Job has no Mentor apart from its Customer, and no NDA to sign.
				job.selfMentored() ? null : mentor(job), job.selectedAt(),
				job.selectedAt() == null || job.selfMentored() ? null : job.selectedAt().plus(JobSelection.NDA_PERIOD),
				job.state() == JobState.SELECTING && job.selectedAt() != null
						&& !this.clock.instant().isBefore(job.selectedAt().plus(JobSelection.NDA_PERIOD)),
				this.agreements.shared(job.id()), job.agreementVersionNo() != null, job.selfMentored(),
				job.wantedObjects(),
				this.jobs.continuesFrom(job.id()).flatMap(earlier -> continuation(earlier, true)).orElse(null),
				this.jobs.continuedBy(job.id()).stream().flatMap(later -> continuation(later, false).stream()).toList());
	}

	/** A Job of the continuation with its Product's name, while that Product is live; its link only when asked. */
	private Optional<JobContinuationView> continuation(Continuation job, boolean withRepository) {
		return this.products.find(job.productId())
			.map(product -> new JobContinuationView(job.jobId(), job.title(), job.state(), product.id(), product.name(),
					withRepository && product.linked() ? "https://github.com/" + product.repositoryFullName() : null));
	}

	private @Nullable JobMentorView mentor(Job job) {
		if (job.mentorId() == null) {
			return null;
		}
		return this.mentors.cards(List.of(job.mentorId()))
			.stream()
			.findFirst()
			.map(card -> new JobMentorView(card.displayName(), card.githubLogin()))
			.orElse(null);
	}

	private String productName(Map<UUID, String> names, UUID productId) {
		return names.computeIfAbsent(productId,
				id -> this.products.find(id).map(ProductDirectory.ProductInfo::name).orElse(""));
	}

	/**
	 * A user drafting or listing their own Jobs outside any Job, on CUS-6 and CUS-7: an unlocked user (AD-19, read
	 * on every request), whose queries are scoped to their own Products and Jobs; an Administrator, who drafts
	 * nothing, finds nothing (Story 20.3).
	 */
	private UUID customer() {
		Caller caller = this.callers.get();
		if (!caller.isUser()) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		UUID customer = caller.requireAccountId();
		this.active.requireActiveAccount(customer);
		return customer;
	}

	/** The Job's Customer calling, by their role in the Job (AD-43); anyone else finds nothing. */
	private UUID customerOf(UUID jobId) {
		Caller caller = this.callers.get();
		if (!this.roles.roleOf(jobId, caller).isCustomer()) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		return caller.requireAccountId();
	}

}
