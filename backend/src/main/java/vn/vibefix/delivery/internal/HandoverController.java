package vn.vibefix.delivery.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import vn.vibefix.delivery.internal.Decisions.Check;
import vn.vibefix.delivery.internal.DeliveryAccess.Kind;
import vn.vibefix.delivery.internal.DeliveryAccess.Viewer;
import vn.vibefix.delivery.internal.Handovers.CodeRecord;
import vn.vibefix.delivery.internal.Handovers.CriterionMark;
import vn.vibefix.delivery.internal.Handovers.Draft;
import vn.vibefix.delivery.internal.Handovers.Evidence;
import vn.vibefix.delivery.internal.Handovers.Handover;
import vn.vibefix.delivery.internal.Handovers.Link;
import vn.vibefix.delivery.internal.Handovers.Pending;
import vn.vibefix.delivery.internal.Handovers.Preflight;
import vn.vibefix.delivery.internal.Handovers.Preview;
import vn.vibefix.delivery.internal.HandoverScreenshots.Screenshot;
import vn.vibefix.identity.MentorDirectory;
import vn.vibefix.identity.MentorDirectory.MentorCard;
import vn.vibefix.identity.PersonDirectory;
import vn.vibefix.identity.PersonDirectory.PersonCard;
import vn.vibefix.job.AgreementCriteria.MilestoneInForce;
import vn.vibefix.job.HandoverObject;
import vn.vibefix.job.MilestoneHandovers;
import vn.vibefix.job.MilestoneHandovers.Rounds;
import vn.vibefix.files.PreparedFile;
import vn.vibefix.payment.Ledger;
import vn.vibefix.repo.HandoverBranches;
import vn.vibefix.repo.HandoverCopies;
import vn.vibefix.scanning.SensitiveChanges;
import vn.vibefix.shared.Access;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.CurrentCaller;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.Gate;
import vn.vibefix.shared.IdGenerator;

/**
 * JOB-5 "Bàn giao" (FR-10, FR-32, AD-20, AD-23, UX-DR53, UX-DR54): the Job's handovers, the Mentor's
 * preflight and "Gửi bàn giao", and the Delivery Report, under {@code /api/v1/boards/{boardId}} like the
 * Job's other Active-phase reads (the path carries the Job's ID). The Customer, the Mentor, and the active
 * Crew read; only the Mentor hands over. In a Self-mentored Job an active Crew member hands over, the report names
 * them, and the Customer may return the handover (FR-86, AD-47 exceptions 1 and 2, Story 25.5).
 */
@RestController
@Access(Gate.SIGNED_IN)
class HandoverController {

	record HandoverMilestoneView(UUID milestoneId, int number, String title) {
	}

	/**
	 * One handover in the list.
	 * @param round the n-th handover of its Milestone
	 * @param checkBy when the Customer should have checked by
	 * @param returned a {@code VOIDED} handover the Customer of a Self-mentored Job returned (FR-86), which the list
	 * names apart from one voided at acceptance
	 */
	record HandoverSummaryView(UUID id, int number, String milestoneTitle, int round, String status, Instant createdAt,
			Instant checkBy, boolean auto, boolean returned) {
	}

	/**
	 * JOB-5's list.
	 * @param audience {@code CUSTOMER}, {@code MENTOR}, or {@code CREW}
	 * @param waiting for whoever hands over, the Milestone that waits for a handover
	 * @param canHandOver the reader makes this Job's handovers: its Mentor, or in a Self-mentored Job an active Crew
	 * member (FR-32)
	 * @param selfMentored a Self-mentored Job, where the members hand over and no Mentor does
	 */
	record HandoverListView(UUID jobId, String title, String audience, boolean assessment,
			@Nullable HandoverMilestoneView waiting, List<HandoverSummaryView> handovers, boolean canHandOver,
			boolean selfMentored) {
	}

	record HandoverCriterionInputView(UUID criterionId, int number, String statement, String checkSteps) {
	}

	/**
	 * The "Tạo bàn giao" form.
	 * @param version the Job's version, which the handover carries (AD-23)
	 * @param problems what would refuse the handover now, as reason codes
	 * @param sensitiveChanges the Sensitive Changes in the commits a handover of code would hand over (UX-DR54)
	 * @param commitCount how many commits a handover of code would hand over
	 * @param previewRequired the Job Types change the running Product: a handover of code needs a preview, or a reason
	 * and a "Bản ghi / video" link; a handover without code asks none (readiness J3)
	 * @param screenshots the Mentor's uploads waiting for this handover
	 * @param objects what the Milestone delivers in the version in force (AD-50): the form asks for each, and only for
	 * them
	 * @param files the uploader's files waiting for this handover, its object "Tệp" (Story 26.4)
	 */
	record HandoverPreflightView(HandoverMilestoneView milestone, String state, long version, boolean assessment,
			List<HandoverCriterionInputView> criteria, List<String> problems,
			List<SensitiveChangeView> sensitiveChanges, int commitCount, boolean previewRequired,
			List<HandoverScreenshotView> screenshots, List<HandoverObject> objects, List<HandoverFileView> files) {
	}

	/** One screenshot: read through {@code /api/v1/files/{fileId}}. */
	record HandoverScreenshotView(UUID fileId, String fileName, long size) {
	}

	/**
	 * One file of a handover, its object "Tệp" (AD-50, R92, Story 26.4): downloaded through {@code /api/v1/files/{fileId}}
	 * as an attachment, never opened, rendered or run in the browser, and never scanned by the platform.
	 * @param fileName the stored name, with the uploaded extension kept when it is a listed one
	 * @param available whether its bytes are still kept: an erasure of its uploader's account deletes them, and the
	 * report still names the file
	 */
	record HandoverFileView(UUID fileId, String fileName, long size, boolean available) {
	}

	/**
	 * A link to try the change, with its domain for N-11 (AD-35).
	 * @param checkedAt when the preview last responded; for the Mentor and the Crew only
	 */
	record HandoverLinkView(String url, String domain, @Nullable Instant checkedAt) {
	}

	/** The preview, or why a preview is impossible (FR-32); the recording that shows the change then is a link. */
	record HandoverPreviewView(@Nullable HandoverLinkView preview, @Nullable String noPreviewReason) {
	}

	/**
	 * One link the Mentor put on the handover (D3, FR-10, FR-32, Story 24.3), with its domain for N-11 (AD-35). The
	 * domain is read from the URL's text: vibefix never requests the link (AD-32).
	 * @param kind {@code VIDEO} ("Bản ghi / video"), {@code DOCUMENT} ("Tài liệu"), or {@code DELIVERABLE} ("Sản phẩm
	 * bàn giao"), the object "Liên kết" (AD-50, Story 26.4)
	 */
	record HandoverEvidenceLinkView(Handovers.Link.Kind kind, String label, String url, String domain) {
	}

	/**
	 * One link of "Gửi bàn giao" (D3, Story 24.3): {@code https} only, as the preview link, with a short label.
	 * @param label the Mentor's own words, stored as written
	 */
	record HandoverEvidenceLinkRequest(@NotNull Handovers.Link.Kind kind,
			@NotNull @Size(max = Handovers.MAX_LINK_URL) @Pattern(regexp = Handovers.LINK_URL_PATTERN) String url,
			@NotBlank @Size(max = Handovers.MAX_LINK_LABEL) String label) {
	}

	/** "Kiểm tra đường dẫn" on the form. */
	record PreviewCheckRequest(@NotNull @Size(max = 500) @Pattern(regexp = "^https://\\S+$") String url) {
	}

	/** @param reason why it did not respond, as the check's code */
	record PreviewCheckView(boolean reachable, String domain, @Nullable String reason) {
	}

	/** One Sensitive Change: the path, shown in mono, and its kind, which the screen explains plainly. */
	record SensitiveChangeView(String path, SensitiveChanges.Kind kind) {
	}

	/** One commit of a Code handover, as "Chi tiết kỹ thuật" lists it (NFR-3: text only). */
	record HandoverCommitView(String sha, String message) {
	}

	/**
	 * What a Code Job's handover copied (FR-32, AD-11, AD-33).
	 * @param unattributed commits whose author GitHub resolved to no account
	 * @param truncated GitHub listed only part of the commits; the changed paths are the run's own full list
	 * @param sensitiveChangeCount how many Sensitive Changes the range held, which may be more than are listed
	 * @param diff the pull request's changes on GitHub, for the Customer, the Mentor and the Crew (FR-32, Story 23.8b)
	 * @param branch {@code handover/{id}} in the Intermediary Repository; both are empty while vibefix keeps no
	 * record of the Intermediary
	 * @param teamCodeConfirmedAt when the Mentor ticked N-33 (FR-25, R28, Story 23.8b), so the Customer's own line
	 * quotes a confirmation this handover really holds; empty for one recorded before that story
	 */
	record HandoverCodeView(String handoverCommit, int pullNumber, List<HandoverCommitView> commits, int unattributed,
			boolean truncated, List<SensitiveChangeView> sensitiveChanges, int sensitiveChangeCount,
			@Nullable HandoverLinkView diff, @Nullable HandoverLinkView branch, @Nullable Instant teamCodeConfirmedAt) {
	}

	/**
	 * A handover the Mentor sent, while the runner copies it and once it ended (FR-32, AD-46, Story 23.8a).
	 * @param id the submission, which is the handover's own ID once it is recorded
	 * @param state {@code PENDING}, {@code DONE}, or {@code REFUSED}
	 * @param reason why it was refused, as a reason code
	 * @param reasonModule the module whose reason enum {@code reason} belongs to, so the screen reads it from
	 * {@code reason.{module}} (AD-23): {@code delivery} for the copy's own refusals, {@code job} for M2's
	 * @param handoverId the handover recorded from it, for {@code DONE}
	 * @param runStatus the copy run on the runner as vibefix last read it ({@code QUEUED}, {@code IN_PROGRESS},
	 * {@code COMPLETED}); none before the run is dispatched (Story 23.8b)
	 * @param runConclusion what GitHub concluded, once it completed or vibefix stopped waiting for it. No run link
	 * is ever named here: nobody but an Administrator is linked to a run on the runner (AD-46)
	 */
	record HandoverSubmissionView(UUID id, UUID jobId, UUID milestoneId, int number, String state, @Nullable String reason,
			@Nullable String reasonModule, @Nullable UUID handoverId, @Nullable String runStatus,
			@Nullable String runConclusion) {
	}

	record HandoverCriterionMarkRequest(@NotNull UUID criterionId, boolean met,
			@NotNull @Size(max = Handovers.MAX_NOTE) String note) {
	}

	/**
	 * "Gửi bàn giao". The notes and the no-preview reason are stored as written (D5); a {@code sensitive} field an
	 * older client still sends is ignored.
	 * @param version the Job's version the form loaded
	 * @param links the Mentor's links in their order, at most {@value Handovers#MAX_LINKS}; the size bound here is only
	 * the request's outer limit, so the eleventh is refused {@code TOO_MANY_LINKS} by the rule that names it
	 * @param screenshotIds the uploads the handover carries, at most {@value HandoverScreenshots#MAX}; bounded here by
	 * how many may wait, so the sixth is refused {@code TOO_MANY_SCREENSHOTS}
	 * @param teamCodeNoticeVersion the version of N-33's Mentor checkbox the form showed, which a handover of code must
	 * name and records (FR-25, R28); a handover without code confirms nothing and sends none (Story 26.4)
	 * @param fileIds the uploads the handover carries as its object "Tệp", at most {@value HandoverFiles#MAX}; the size
	 * bound here is only the request's outer limit, so the sixth is refused {@code TOO_MANY_FILES} by the rule that
	 * names it
	 */
	record HandoverRequest(@NotNull UUID milestoneId, @NotNull Long version,
			@NotNull @Size(max = 100) List<@Valid HandoverCriterionMarkRequest> criteria,
			@Nullable @Size(max = 500) @Pattern(regexp = "^https://\\S+$") String previewUrl,
			@Nullable @Size(max = 500) String noPreviewReason,
			@Nullable @Size(max = 100) List<@Valid @NotNull HandoverEvidenceLinkRequest> links,
			@Nullable @Size(max = HandoverScreenshots.MAX_PENDING) List<@NotNull UUID> screenshotIds,
			@Nullable @Pattern(regexp = Handovers.NOTICE_VERSION_PATTERN) String teamCodeNoticeVersion,
			@Nullable @Size(max = 20) List<@NotNull UUID> fileIds) {
	}

	/** One criterion as the Mentor marked it: their own statement, never a criterion done (AD-33). */
	record HandoverCriterionView(UUID criterionId, int number, String statement, String checkSteps, boolean met,
			String note) {
	}

	/** The Customer's mark on one criterion, once the handover is decided. */
	record HandoverCheckView(UUID criterionId, boolean met, @Nullable String comment) {
	}

	/**
	 * What the Customer decides with, while the handover waits for them.
	 * @param releaseVnd what acceptance releases to the Mentor's Crew, in test-mode VND
	 * @param revisionAllowed a Revision Round is left (FR-34)
	 * @param reworkDueOn the due date in force a revision request made now would give the Milestone (FR-87); the
	 * dialog shows it and computes no date itself; absent for a Milestone with no due date
	 * @param returnLimit in a Self-mentored Job whose copied {@code HANDOVER_RETURN_LIMIT} is above 0, that limit:
	 * "Trả lại bàn giao" is offered (FR-86). Absent in a normal Job and for a limit of 0, where it is not (R50)
	 * @param returnsLeft with {@code returnLimit}, how many returns the Milestone has left; at 0 the action is shown
	 * disabled with its reason (R65)
	 */
	record HandoverDecisionView(long releaseVnd, boolean revisionAllowed, @Nullable LocalDate reworkDueOn,
			@Nullable Integer returnLimit, @Nullable Integer returnsLeft) {
	}

	/**
	 * "Trả lại bàn giao" (FR-86).
	 * @param version the Job's version the check loaded (AD-23)
	 * @param reason why, in the Customer's words, which the members read as written
	 */
	record HandoverReturnRequest(@NotNull Long version, @NotBlank @Size(max = Handovers.MAX_NOTE) String reason) {
	}

	/**
	 * A handover the Customer of a Self-mentored Job returned (FR-86): when, and the reason as written.
	 * @param reason absent once the Job's data was retired (NFR-10), as the handover's other texts are
	 */
	record HandoverReturnView(Instant at, @Nullable String reason) {
	}

	record HandoverCheckRequest(@NotNull UUID criterionId, boolean met, @Nullable @Size(max = Handovers.MAX_NOTE) String comment) {
	}

	/**
	 * "Nghiệm thu giai đoạn" or "Yêu cầu sửa". The comments are stored as written (D5); a {@code sensitive} field an
	 * older client still sends is ignored.
	 * @param version the Job's version the check loaded (AD-23)
	 * @param checks the Customer's marks; a revision names those "Chưa đạt"
	 */
	record HandoverDecisionRequest(@NotNull Long version, @Nullable @Size(max = 100) List<@Valid HandoverCheckRequest> checks) {
	}

	/**
	 * The Delivery Report.
	 * @param version the Job's version, which a decision carries (AD-23)
	 * @param roundsLeft the Milestone's Revision Rounds left (FR-34)
	 * @param decision for the Customer while the handover waits for them
	 * @param checks the Customer's marks once decided
	 * @param auto accepted by Auto-acceptance (FR-35)
	 * @param code a Code Job's Handover Commit, its range, and Sensitive Changes
	 * @param links the Mentor's links in their order, which every reader of the report sees whole (FR-33)
	 * @param acceptance a Code Job's acceptance while the handover waits: {@code MERGING} under the busy
	 * marker, {@code FAILED} when its merge did not go through (FR-33), or {@code VOIDED} when its merge
	 * answered 409 and M3 applied, until the handover itself shows {@code VOIDED}
	 * @param daysLate how many days after the Milestone's due date in force the handover came (FR-87, UX-DR129); the
	 * report says so when above 0, to every reader
	 * @param mentorName who handed over: the Mentor, or in a Self-mentored Job the member, by the name the Crew reads
	 * @param byMember a Self-mentored Job's handover, which a Crew member made (UX-DR126): the report says "Bàn giao
	 * bởi" and "Thành viên tự nhận xét"
	 * @param returned for a handover the Customer returned, when and why; every reader of the report sees it
	 * @param objects what the Milestone delivers in the version in force (AD-50, Story 26.4): the report shows each
	 * object's part, the code part only with "Mã nguồn", and an acceptance without it merges nothing
	 * @param files the handover's files, its object "Tệp", downloads only; the report says the platform scans none
	 */
	record DeliveryReportView(UUID id, UUID jobId, String jobTitle, int number, String milestoneTitle, int round,
			String status, String mentorName, Instant createdAt, Instant checkBy, boolean assessment, String audience,
			List<HandoverCriterionView> criteria, long version, int roundsLeft,
			@Nullable HandoverDecisionView decision, @Nullable Instant decidedAt, List<HandoverCheckView> checks,
			boolean auto, @Nullable HandoverCodeView code, HandoverPreviewView preview,
			List<HandoverScreenshotView> screenshots, List<HandoverEvidenceLinkView> links, @Nullable String acceptance,
			@Nullable Integer daysLate, boolean byMember, @Nullable HandoverReturnView returned,
			List<HandoverObject> objects, List<HandoverFileView> files) {
	}

	private final DeliveryAccess access;

	private final Handovers handovers;

	private final Decisions decisions;

	private final MilestoneHandovers jobs;

	private final Ledger ledger;

	private final MentorDirectory mentors;

	private final CurrentCaller callers;

	private final CodeHandovers code;

	private final HandoverSubmissions submissions;

	private final IdGenerator ids;

	private final PreviewChecks previews;

	private final HandoverScreenshots screenshots;

	private final AcceptanceMerges merges;

	private final HandoverBranches branches;

	private final Clock clock;

	private final PersonDirectory people;

	private final HandoverFiles files;

	HandoverController(DeliveryAccess access, Handovers handovers, Decisions decisions, MilestoneHandovers jobs, Ledger ledger,
			MentorDirectory mentors, CurrentCaller callers, CodeHandovers code, HandoverSubmissions submissions,
			IdGenerator ids, PreviewChecks previews, HandoverScreenshots screenshots, AcceptanceMerges merges,
			HandoverBranches branches, Clock clock, PersonDirectory people, HandoverFiles files) {
		this.files = files;
		this.people = people;
		this.branches = branches;
		this.clock = clock;
		this.merges = merges;
		this.code = code;
		this.submissions = submissions;
		this.ids = ids;
		this.previews = previews;
		this.screenshots = screenshots;
		this.access = access;
		this.handovers = handovers;
		this.decisions = decisions;
		this.jobs = jobs;
		this.ledger = ledger;
		this.mentors = mentors;
		this.callers = callers;
	}

	@GetMapping("/api/v1/boards/{boardId}/handovers")
	HandoverListView handovers(@PathVariable("boardId") UUID jobId) {
		Viewer viewer = this.access.reader(jobId, this.callers.get());
		HandoverMilestoneView waiting = viewer.handsOver()
				? this.handovers.waiting(jobId)
					.map(milestone -> new HandoverMilestoneView(milestone.milestoneId(), milestone.number(), milestone.title()))
					.orElse(null)
				: null;
		return new HandoverListView(jobId, viewer.job().title(), viewer.kind().name(), viewer.job().assessment(), waiting,
				this.handovers.of(jobId)
					.stream()
					.map(handover -> new HandoverSummaryView(handover.id(), handover.number(), handover.milestoneTitle(),
							handover.round(), handover.status(), handover.createdAt(), handover.checkBy(), handover.auto(),
							handover.returned()))
					.toList(),
				viewer.handsOver(), viewer.job().selfMentored());
	}

	/**
	 * The preflight for "Tạo bàn giao" (UX-DR54), for whoever hands over: the Mentor, or a member of a Self-mentored Job.
	 * @param milestoneId the Milestone to hand over; by default the one waiting, else the first in force
	 */
	@GetMapping("/api/v1/boards/{boardId}/handovers/preflight")
	HandoverPreflightView preflight(@PathVariable("boardId") UUID jobId,
			@RequestParam(required = false) @Nullable UUID milestoneId) {
		Viewer mentor = this.access.maker(jobId, this.callers.get());
		UUID target = milestoneId != null ? milestoneId
				: this.handovers.waiting(jobId)
					.or(() -> this.handovers.milestones(jobId).stream().findFirst())
					.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND))
					.milestoneId();
		// AD-50 fact 3 (Story 26.4): a handover of code reads GitHub, here, outside the preflight's transaction; any other
		// only waits for a copy in progress.
		CodeHandovers.Check code = Handovers.carriesCode(mentor, this.handovers.milestone(jobId, target))
				? this.code.check(jobId) : this.code.withoutCode(jobId);
		Preflight preflight = this.handovers.preflight(mentor, target, code);
		return new HandoverPreflightView(
				new HandoverMilestoneView(preflight.milestone().milestoneId(), preflight.milestone().number(),
						preflight.milestone().title()),
				preflight.state(), preflight.jobVersion(), preflight.assessment(),
				preflight.criteria()
					.stream()
					.map(c -> new HandoverCriterionInputView(c.criterionId(), c.number(), c.statement(), c.checkSteps()))
					.toList(),
				preflight.problems(),
				preflight.sensitive().stream().map(change -> new SensitiveChangeView(change.path(), change.kind())).toList(),
				preflight.commitCount(), mentor.job().previewRequired(),
				this.screenshots.pending(jobId, mentor.accountId()).stream().map(HandoverController::screenshotView).toList(),
				preflight.milestone().objects(),
				this.files.pending(jobId, mentor.accountId()).stream().map(this::fileView).toList());
	}

	/** "Kiểm tra đường dẫn": the preview check before sending (UX-DR27); "Gửi bàn giao" checks again. */
	@PostMapping("/api/v1/boards/{boardId}/handovers/preview-check")
	PreviewCheckView checkPreview(@PathVariable("boardId") UUID jobId, @Valid @RequestBody PreviewCheckRequest body) {
		this.access.maker(jobId, this.callers.get());
		PreviewChecks.Result result = this.previews.check(body.url());
		return new PreviewCheckView(result.reachable(), result.domain(), result.reason());
	}

	/** A screenshot for the next handover: an image of at most the upload limit, re-encoded (AD-21). */
	@PostMapping(path = "/api/v1/boards/{boardId}/handovers/screenshots", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	HandoverScreenshotView addScreenshot(@PathVariable("boardId") UUID jobId, @RequestPart("file") MultipartFile file) {
		Viewer mentor = this.access.maker(jobId, this.callers.get());
		byte[] content;
		try {
			content = file.getBytes();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		PreparedFile prepared = this.screenshots.prepare(mentor.accountId(),
				file.getOriginalFilename() == null ? "" : file.getOriginalFilename(), content);
		return screenshotView(this.screenshots.add(mentor, prepared));
	}

	/** Removes an upload that no handover carries yet. */
	@DeleteMapping("/api/v1/boards/{boardId}/handovers/screenshots/{fileId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void removeScreenshot(@PathVariable("boardId") UUID jobId, @PathVariable UUID fileId) {
		this.screenshots.remove(this.access.maker(jobId, this.callers.get()), fileId);
	}

	private static HandoverScreenshotView screenshotView(Screenshot screenshot) {
		return new HandoverScreenshotView(screenshot.fileId(), screenshot.fileName(), screenshot.size());
	}

	/**
	 * A file for the next handover's object "Tệp" (AD-50, R92, Story 26.4): at most 10 MB, a PDF, an image, plain text
	 * or an archive by its content, the uploaded extension kept when it is a listed one; nothing opens or scans it.
	 */
	@PostMapping(path = "/api/v1/boards/{boardId}/handovers/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	HandoverFileView addFile(@PathVariable("boardId") UUID jobId, @RequestPart("file") MultipartFile file) {
		Viewer maker = this.access.maker(jobId, this.callers.get());
		byte[] content;
		try {
			content = file.getBytes();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		PreparedFile prepared = this.files.prepare(maker.accountId(),
				file.getOriginalFilename() == null ? "" : file.getOriginalFilename(), content);
		return fileView(this.files.add(maker, prepared));
	}

	/** Removes a file that no handover carries yet. */
	@DeleteMapping("/api/v1/boards/{boardId}/handovers/files/{fileId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void removeFile(@PathVariable("boardId") UUID jobId, @PathVariable UUID fileId) {
		this.files.remove(this.access.maker(jobId, this.callers.get()), fileId);
	}

	private HandoverFileView fileView(HandoverFiles.HandoverFile file) {
		return new HandoverFileView(file.fileId(), file.fileName(), file.size(), this.files.available(file.fileId()));
	}

	/**
	 * "Gửi bàn giao" (FR-32, AD-11, AD-46, AD-50, Stories 23.8a and 26.4). A handover of code is kept pending: the
	 * runner copies the Handover Commit into {@code handover/{id}} of the Intermediary, and M2 follows when it has, so
	 * the answer is the submission and its state. Any other handover, an Assessment's and one of files or links, is
	 * recorded at once with M2, once no other handover of the Job is being copied.
	 * @throws ApiException {@code VALIDATION NOTICE_REQUIRED} when a handover of code names another version of N-33 than
	 * the one in force, so the Mentor reads the current text and ticks it again (FR-25, R28); {@code GUARD_FAILED
	 * HANDOVER_COPYING} for a handover without code while another is being copied
	 */
	@PostMapping("/api/v1/boards/{boardId}/handovers")
	@ResponseStatus(HttpStatus.ACCEPTED)
	HandoverSubmissionView handOver(@PathVariable("boardId") UUID jobId, @Valid @RequestBody HandoverRequest body) {
		Viewer mentor = this.access.maker(jobId, this.callers.get());
		boolean code = Handovers.carriesCode(mentor, this.handovers.milestone(jobId, body.milestoneId()));
		// N-33 (FR-25, FR-32, R28): vibefix scans no team code, so a handover of code carries the Mentor's duty
		// confirmation at the version in force. A handover without code confirms nothing (AD-50 fact 3, Story 26.4).
		Handovers.TeamCodeConfirmation teamCode = null;
		if (code) {
			if (!this.handovers.noticeVersion().equals(body.teamCodeNoticeVersion())) {
				throw new ApiException(ErrorCode.VALIDATION, DeliveryReason.NOTICE_REQUIRED);
			}
			teamCode = new Handovers.TeamCodeConfirmation(mentor.accountId(), this.handovers.noticeVersion(),
					this.clock.instant());
		}
		Draft draft = this.handovers.draft(mentor, body.milestoneId(),
				body.criteria().stream().map(c -> new CriterionMark(c.criterionId(), c.met(), c.note())).toList(),
				new Evidence(body.previewUrl(), body.noPreviewReason(),
						body.links() == null ? List.of()
								: body.links().stream().map(link -> new Link(link.kind(), link.url(), link.label())).toList(),
						body.screenshotIds() == null ? List.of() : body.screenshotIds(),
						body.fileIds() == null ? List.of() : body.fileIds()));
		// AD-32: the preview responds now, or nothing is written and nothing is copied.
		if (draft.previewUrl() != null) {
			PreviewChecks.Result result = this.previews.check(draft.previewUrl());
			if (!result.reachable()) {
				throw new ApiException(ErrorCode.GUARD_FAILED, DeliveryReason.PREVIEW_UNREACHABLE,
						java.util.Map.of("domain", result.domain()));
			}
		}
		if (!code) {
			// Its M2 would move the Job's version under a copy in progress, which would then be refused.
			this.code.requireNotCopying(jobId);
			Handover handover = this.handovers.record(Pending.of(mentor, draft, body.version(), this.ids.newId(), null), null, null);
			return new HandoverSubmissionView(handover.id(), jobId, handover.milestoneId(), handover.number(), "DONE", null,
					null, handover.id(), null, null);
		}
		// A Code Job's Handover Commit is copied on the runner's Actions between the draft and M2 (AD-11, AD-46).
		UUID submission = this.code.handOver(mentor, draft, body.version(), teamCode);
		return submissionView(this.submissions.find(submission).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND)));
	}

	/**
	 * The Job's latest handover submission, for the form that sent it and for JOB-5's run status row (Stories 23.8a
	 * and 23.8b): pending with the copy run's state, refused with its reason, or done with the handover's ID. The
	 * Mentor and the Crew read it; the Customer is told nothing until the pull request is open (UX-DR115).
	 * @throws ApiException {@code FORBIDDEN TEAM_ONLY} for the Customer
	 */
	@GetMapping("/api/v1/boards/{boardId}/handovers/submission")
	HandoverSubmissionView submission(@PathVariable("boardId") UUID jobId) {
		Viewer viewer = this.access.reader(jobId, this.callers.get());
		if (viewer.kind() == Kind.CUSTOMER) {
			throw new ApiException(ErrorCode.FORBIDDEN, DeliveryReason.TEAM_ONLY);
		}
		return submissionView(this.submissions.latest(jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND)));
	}

	private HandoverSubmissionView submissionView(HandoverSubmissions.Submission submission) {
		// AD-46: the run's own state, never its link; nobody but an Administrator is linked to a run on the runner.
		HandoverCopies.RunState run = this.submissions.runState(submission.id()).orElse(null);
		return new HandoverSubmissionView(submission.id(), submission.jobId(), submission.milestoneId(),
				submission.milestoneNumber(), submission.status(), submission.reason(), submission.reasonModule(),
				"DONE".equals(submission.status()) ? submission.id() : null, run == null ? null : run.status(),
				run == null ? null : run.conclusion());
	}

	/** The Delivery Report (UX-DR53). */
	@GetMapping("/api/v1/handovers/{handoverId}")
	DeliveryReportView handover(@PathVariable UUID handoverId) {
		Handover handover = this.handovers.find(handoverId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		Viewer viewer = this.access.reader(handover.jobId(), this.callers.get());
		return report(viewer, handover);
	}

	/** "Nghiệm thu giai đoạn": M5 with the split release (FR-33, FR-42, AD-5). */
	@PostMapping("/api/v1/handovers/{handoverId}/accept")
	DeliveryReportView accept(@PathVariable UUID handoverId, @Valid @RequestBody HandoverDecisionRequest body) {
		Handover handover = this.handovers.find(handoverId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		Viewer viewer = this.access.reader(handover.jobId(), this.callers.get());
		Handover decided = this.decisions.accept(viewer, handoverId, body.version(), checks(body));
		return report(this.access.reader(handover.jobId(), this.callers.get()), decided);
	}

	/** "Yêu cầu sửa ({n} tiêu chí)": M4, one Revision Round (FR-33, FR-34). */
	@PostMapping("/api/v1/handovers/{handoverId}/revision")
	DeliveryReportView requestRevision(@PathVariable UUID handoverId, @Valid @RequestBody HandoverDecisionRequest body) {
		Handover handover = this.handovers.find(handoverId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		Viewer viewer = this.access.reader(handover.jobId(), this.callers.get());
		Handover decided = this.decisions.requestRevision(viewer, handoverId, body.version(), checks(body));
		return report(this.access.reader(handover.jobId(), this.callers.get()), decided);
	}

	/**
	 * "Trả lại bàn giao" (FR-86, AD-47 exception 2): M3 by the Customer of a Self-mentored Job, with a reason. No
	 * Revision Round is used. A normal Job has no such command, so there it finds nothing, for its Customer too.
	 */
	@PostMapping("/api/v1/handovers/{handoverId}/return")
	DeliveryReportView returnHandover(@PathVariable UUID handoverId, @Valid @RequestBody HandoverReturnRequest body) {
		Handover handover = this.handovers.find(handoverId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		Viewer viewer = this.access.reader(handover.jobId(), this.callers.get());
		Handover returned = this.decisions.returnHandover(viewer, handoverId, body.version(), body.reason());
		return report(this.access.reader(handover.jobId(), this.callers.get()), returned);
	}

	private static List<Check> checks(HandoverDecisionRequest body) {
		return body.checks() == null ? List.of()
				: body.checks().stream().map(c -> new Check(c.criterionId(), c.met(), c.comment())).toList();
	}

	private DeliveryReportView report(Viewer viewer, Handover handover) {
		boolean byMember = viewer.job().selfMentored();
		String mentor = handover.mentorId() == null ? "" : byMember
				// UX-DR126: the member who handed over, by the name the Crew reads; the Customer recruited them.
				? this.people.cards(List.of(handover.mentorId())).stream().findFirst().map(PersonCard::shownName).orElse("")
				: this.mentors.cards(List.of(handover.mentorId())).stream().findFirst().map(MentorCard::displayName).orElse("");
		MilestoneHandovers.Returns returns = this.jobs.returns(handover.milestoneId()).orElse(null);
		int roundsLeft = this.jobs.rounds(handover.milestoneId()).map(Rounds::left).orElse(0);
		String acceptance = "SUBMITTED".equals(handover.status())
				? this.merges.latestStatus(handover.id())
					.filter(status -> status.equals("MERGING") || status.equals("FAILED") || status.equals("VOIDED"))
					.orElse(null)
				: null;
		HandoverDecisionView decision = viewer.kind() == Kind.CUSTOMER && "SUBMITTED".equals(handover.status())
				&& !"MERGING".equals(acceptance) && !"VOIDED".equals(acceptance)
						? new HandoverDecisionView(this.ledger.releasable(handover.milestoneId()), roundsLeft > 0,
								this.jobs.reworkDueOn(handover.milestoneId()).orElse(null),
								returns == null ? null : returns.limit(), returns == null ? null : returns.left())
						: null;
		return new DeliveryReportView(handover.id(), handover.jobId(), viewer.job().title(), handover.number(),
				handover.milestoneTitle(), handover.round(), handover.status(), mentor, handover.createdAt(),
				handover.checkBy(), viewer.job().assessment(), viewer.kind().name(),
				this.handovers.criteria(handover.id())
					.stream()
					.map(c -> new HandoverCriterionView(c.criterionId(), c.number(), c.statement(), c.checkSteps(), c.met(),
							c.note()))
					.toList(),
				viewer.job().version(), roundsLeft, decision, handover.decidedAt(),
				this.decisions.checks(handover.id())
					.stream()
					.map(c -> new HandoverCheckView(c.criterionId(), c.met(), c.comment()))
					.toList(),
				handover.auto(),
				this.handovers.code(handover.id())
					.map(found -> codeView(handover.id(), found, this.branches.intermediaryUrl(handover.jobId()).orElse(null)))
					.orElse(null),
				previewView(viewer, this.handovers.preview(handover.id()).orElse(new Preview(null, null, null))),
				this.screenshots.of(handover.id()).stream().map(HandoverController::screenshotView).toList(),
				this.handovers.links(handover.id()).stream().map(HandoverController::linkView).toList(), acceptance,
				handover.daysLate(), byMember,
				handover.returned() && handover.voidedAt() != null
						? new HandoverReturnView(handover.voidedAt(), handover.returnReason()) : null,
				this.handovers.milestones(handover.jobId())
					.stream()
					.filter(milestone -> milestone.milestoneId().equals(handover.milestoneId()))
					.findFirst()
					.map(MilestoneInForce::objects)
					.orElse(List.of()),
				this.files.of(handover.id()).stream().map(this::fileView).toList());
	}

	/** N-11 needs the domain beside each link; the check's time is for the Mentor and the Crew. */
	private static HandoverPreviewView previewView(Viewer viewer, Preview preview) {
		boolean team = viewer.kind() != Kind.CUSTOMER;
		return new HandoverPreviewView(
				preview.previewUrl() == null ? null
						: new HandoverLinkView(preview.previewUrl(), PreviewChecks.domain(preview.previewUrl()),
								team ? preview.previewCheckedAt() : null),
				preview.noPreviewReason());
	}

	/**
	 * A Mentor's link with its host as typed, in ASCII, as its domain: nothing is requested to name it (AD-32, AD-35),
	 * and no look-alike Unicode name stands in for an {@code xn--} one. A stored link always has a host; the URL
	 * stands in only for a row no rule wrote.
	 */
	private static HandoverEvidenceLinkView linkView(Link link) {
		return new HandoverEvidenceLinkView(link.kind(), link.label(), link.url(),
				Handovers.linkHost(link.url()).orElse(link.url()));
	}

	/**
	 * A Code handover's part of the report (FR-32, Story 23.8b), with the two GitHub links "Chi tiết kỹ thuật"
	 * shows everyone who reads it: the pull request's changes and the {@code handover/{id}} branch, each in the
	 * Intermediary Repository.
	 * @param intermediary the Intermediary's page on GitHub, or {@code null} while vibefix keeps no record of it
	 */
	private static HandoverCodeView codeView(UUID handoverId, CodeRecord code, @Nullable String intermediary) {
		return new HandoverCodeView(code.commit(), code.pullNumber(),
				code.commits().stream().map(c -> new HandoverCommitView(c.sha(), c.message())).toList(),
				code.unattributed(), code.truncated(),
				code.sensitive().stream().map(change -> new SensitiveChangeView(change.path(), change.kind())).toList(),
				code.sensitiveCount(),
				outside(intermediary == null ? null : intermediary + "/pull/" + code.pullNumber() + "/files"),
				outside(intermediary == null ? null : intermediary + "/tree/" + HandoverCopies.branch(handoverId)),
				code.teamCodeConfirmedAt());
	}

	/** An outside link with its domain beside it, as every other one shows it (AD-35); none for no URL. */
	private static @Nullable HandoverLinkView outside(@Nullable String url) {
		return url == null ? null : new HandoverLinkView(url, PreviewChecks.domain(url), null);
	}

}
