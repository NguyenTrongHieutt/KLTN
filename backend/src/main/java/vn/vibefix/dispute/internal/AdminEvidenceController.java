package vn.vibefix.dispute.internal;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import vn.vibefix.audit.AuditReader;
import vn.vibefix.delivery.DeliveryEvidence;
import vn.vibefix.delivery.DeliveryEvidence.Report;
import vn.vibefix.dispute.internal.Disputes.Dispute;
import vn.vibefix.dispute.internal.EvidencePackage.Tab;
import vn.vibefix.dispute.internal.EvidenceReports.EvidenceReport;
import vn.vibefix.identity.AccountAdministration;
import vn.vibefix.job.AgreementHistory;
import vn.vibefix.job.AgreementHistory.ConfirmedVersion;
import vn.vibefix.job.HandoverObject;
import vn.vibefix.job.JobOversight;
import vn.vibefix.job.JobOversight.MilestoneLine;
import vn.vibefix.payment.Ledger;
import vn.vibefix.payment.Ledger.EvidenceView;
import vn.vibefix.repo.DriftEvidence;
import vn.vibefix.shared.Access;
import vn.vibefix.shared.CurrentCaller;
import vn.vibefix.shared.Gate;

/**
 * ADM-4's Evidence Package (FR-53, FR-63, AD-8, AD-20, AD-31, UX-DR58): the tabs {@code dispute} assembles on
 * demand from the owning modules' queries, each view audited, for the Dispute's assignee only. The Job Chat tab is
 * {@code chat}'s endpoint under the assignee's grant. The handovers' images are read through the file endpoint,
 * whose policy asks {@link HandoverEvidenceReading}. Never the split versions, private feedback, or per-party release
 * entries, and never the Crew Chat, except in a Self-mentored Job's Dispute, whose grant reads it in place of the Job
 * Chat (AD-47, R15).
 */
@RestController
@RequestMapping("/api/v1/admin/disputes/{disputeId}/evidence")
@Access(Gate.ADMINISTRATOR)
class AdminEvidenceController {

	record EvidenceCriterion(UUID criterionId, int number, String statement, String checkSteps) {
	}

	/**
	 * @param dueOn the date this version of the Agreement holds
	 * @param dueInForce on the latest version only, the Milestone's due date in force when it differs from
	 * {@code dueOn}: a rework or late funding moved it without a new version (FR-87, AD-48)
	 */
	record EvidenceMilestone(UUID milestoneId, int number, String title, @Nullable Long priceVnd, @Nullable LocalDate dueOn,
			List<EvidenceCriterion> criteria, @Nullable LocalDate dueInForce, List<HandoverObject> objects) {
	}

	/**
	 * @param approvedAt when the Customer approved it; none for a version the Customer of a Self-mentored Job confirmed
	 * alone, where nobody approved before the one step (AD-47)
	 */
	record EvidenceAgreementVersion(int versionNo, @Nullable Instant approvedAt, Instant confirmedAt, String scope,
			@Nullable Long priceVnd, List<EvidenceMilestone> milestones) {
	}

	/**
	 * One approval or revision request, oldest first.
	 * @param kind {@code AGREEMENT_APPROVED}, {@code AGREEMENT_CONFIRMED}, {@code AGREEMENT_CONFIRMED_ALONE} (the one
	 * step of a Self-mentored Job, in place of the two before it), {@code HANDOVER_ACCEPTED},
	 * {@code HANDOVER_AUTO_ACCEPTED}, {@code HANDOVER_REVISION_REQUESTED}, or {@code HANDOVER_VOIDED}
	 */
	record EvidenceDecision(String kind, Instant at, @Nullable Integer versionNo, @Nullable Integer milestoneNumber,
			@Nullable String milestoneTitle, @Nullable Integer round) {
	}

	/** @param type {@code FUND} or {@code TOPUP_APPLIED}; @param bucket {@code MILESTONE} or {@code CHANGE_REQUEST} */
	record EvidenceMoneyIn(String type, @Nullable String bucket, long amountVnd, Instant at) {
	}

	record EvidenceRefund(long amountVnd, String reason, String status, Instant requestedAt, @Nullable Instant confirmedAt) {
	}

	record EvidencePayments(UUID milestoneId, int number, String title, List<EvidenceMoneyIn> moneyIn,
			List<EvidenceRefund> refunds, long releasedTotalVnd, long releasableVnd) {
	}

	record EvidenceDriftWarning(UUID id, String kind, @Nullable String headSha, @Nullable String fullName,
			List<String> commits, Instant detectedAt, @Nullable Instant reconfirmedAt) {
	}

	record EvidenceAuditEntry(UUID id, Instant occurredAt, boolean system, @Nullable String actorName, String action) {
	}

	record EvidenceAuditPage(List<EvidenceAuditEntry> items, long total, int page, int size) {
	}

	private final EvidencePackage evidence;

	private final AgreementHistory agreements;

	private final DeliveryEvidence deliveries;

	private final Ledger ledger;

	private final JobOversight jobs;

	private final DriftEvidence drift;

	private final AuditReader audit;

	private final AccountAdministration accounts;

	private final CurrentCaller callers;

	AdminEvidenceController(EvidencePackage evidence, AgreementHistory agreements, DeliveryEvidence deliveries, Ledger ledger,
			JobOversight jobs, DriftEvidence drift, AuditReader audit, AccountAdministration accounts, CurrentCaller callers) {
		this.evidence = evidence;
		this.agreements = agreements;
		this.deliveries = deliveries;
		this.ledger = ledger;
		this.jobs = jobs;
		this.drift = drift;
		this.audit = audit;
		this.accounts = accounts;
		this.callers = callers;
	}

	/** "Phiên bản thỏa thuận": every confirmed Agreement version, the first first. */
	@GetMapping("/agreement")
	List<EvidenceAgreementVersion> agreement(@PathVariable UUID disputeId) {
		Dispute dispute = view(disputeId, Tab.AGREEMENT);
		List<ConfirmedVersion> versions = this.agreements.confirmedVersions(dispute.jobId());
		int latest = versions.stream().mapToInt(ConfirmedVersion::versionNo).max().orElse(0);
		// FR-87, AD-48: the live Milestones hold the due dates in force, which no Agreement version records.
		Map<UUID, LocalDate> inForce = new HashMap<>();
		this.jobs.job(dispute.jobId())
			.map(JobOversight.JobLine::milestones)
			.orElse(List.of())
			.forEach(milestone -> inForce.put(milestone.id(), milestone.dueOn()));
		return versions.stream()
			.map(version -> new EvidenceAgreementVersion(version.versionNo(), version.alone() ? null : version.approvedAt(),
					version.confirmedAt(), version.scope(), version.priceVnd(), version.milestones()
						.stream()
						.map(milestone -> new EvidenceMilestone(milestone.milestoneId(), milestone.number(), milestone.title(),
								milestone.priceVnd(), milestone.dueOn(), milestone.criteria()
									.stream()
									.map(criterion -> new EvidenceCriterion(criterion.criterionId(), criterion.number(),
											criterion.statement(), criterion.checkSteps()))
									.toList(),
								version.versionNo() == latest ? moved(milestone.dueOn(), inForce.get(milestone.milestoneId()))
										: null, milestone.objects()))
						.toList()))
			.toList();
	}

	/**
	 * How one confirmed Agreement version came to be: the Customer's approval and then the Mentor's confirmation, or the
	 * one step of the Customer who mentors the Job, which is never told as two parties' steps (AD-47).
	 */
	static List<EvidenceDecision> agreementDecisions(ConfirmedVersion version) {
		if (version.alone()) {
			return List.of(new EvidenceDecision("AGREEMENT_CONFIRMED_ALONE", version.confirmedAt(), version.versionNo(), null,
					null, null));
		}
		return List.of(
				new EvidenceDecision("AGREEMENT_APPROVED", version.approvedAt(), version.versionNo(), null, null, null),
				new EvidenceDecision("AGREEMENT_CONFIRMED", version.confirmedAt(), version.versionNo(), null, null, null));
	}

	/** The due date in force when it is not the agreed one; {@code null} when they are the same or none is in force. */
	private static @Nullable LocalDate moved(@Nullable LocalDate agreed, @Nullable LocalDate inForce) {
		return inForce == null || inForce.equals(agreed) ? null : inForce;
	}

	/**
	 * "Tiêu chí trong báo cáo bàn giao": every handover of the Job, each with its criteria reported and checked, the
	 * Mentor's notes, the preview or why there is none, its images and its links (Story 24.3b).
	 */
	@GetMapping("/criteria")
	List<EvidenceReport> criteria(@PathVariable UUID disputeId) {
		Dispute dispute = view(disputeId, Tab.CRITERIA);
		List<Report> reports = this.deliveries.reports(dispute.jobId());
		// In a Self-mentored Job a member hands over, and the package says which one (AD-31, AD-47, R15).
		Set<UUID> members = new HashSet<>();
		if (dispute.selfMentored()) {
			reports.stream().map(Report::handedOverBy).filter(Objects::nonNull).forEach(members::add);
		}
		Map<UUID, String> names = members.isEmpty() ? Map.of() : this.accounts.names(members);
		return reports.stream().map(report -> EvidenceReports.of(report, names)).toList();
	}

	/** "Duyệt và yêu cầu sửa": Agreement approvals and confirmations, and how each handover was decided. */
	@GetMapping("/decisions")
	List<EvidenceDecision> decisions(@PathVariable UUID disputeId) {
		Dispute dispute = view(disputeId, Tab.DECISIONS);
		List<EvidenceDecision> lines = new ArrayList<>();
		for (ConfirmedVersion version : this.agreements.confirmedVersions(dispute.jobId())) {
			lines.addAll(agreementDecisions(version));
		}
		for (Report report : this.deliveries.reports(dispute.jobId())) {
			if (report.voidedAt() != null) {
				lines.add(handover("HANDOVER_VOIDED", report.voidedAt(), report));
			}
			else if (report.decidedAt() != null) {
				String kind = switch (report.status()) {
					case "ACCEPTED" -> report.auto() ? "HANDOVER_AUTO_ACCEPTED" : "HANDOVER_ACCEPTED";
					default -> "HANDOVER_REVISION_REQUESTED";
				};
				lines.add(handover(kind, report.decidedAt(), report));
			}
		}
		lines.sort(Comparator.comparing(EvidenceDecision::at));
		return lines;
	}

	/**
	 * "Thanh toán": {@code payment.evidenceView} of the disputed Milestone, or of every live Milestone when the
	 * Dispute names none.
	 */
	@GetMapping("/payments")
	List<EvidencePayments> payments(@PathVariable UUID disputeId) {
		Dispute dispute = view(disputeId, Tab.PAYMENTS);
		List<MilestoneLine> milestones = this.jobs.job(dispute.jobId()).map(JobOversight.JobLine::milestones).orElse(List.of());
		return milestones.stream()
			.filter(milestone -> dispute.milestoneId() == null || milestone.id().equals(dispute.milestoneId()))
			.map(milestone -> {
				EvidenceView view = this.ledger.evidenceView(milestone.id());
				return new EvidencePayments(milestone.id(), milestone.number(), milestone.title(),
						view.moneyIn()
							.stream()
							.map(line -> new EvidenceMoneyIn(line.type(), line.bucket(), line.amountVnd(), line.at()))
							.toList(),
						view.refunds()
							.stream()
							.map(refund -> new EvidenceRefund(refund.amountVnd(), refund.reason(), refund.status(),
									refund.requestedAt(), refund.confirmedAt()))
							.toList(),
						view.releasedTotal(), view.releasable());
			})
			.toList();
	}

	/** "Cảnh báo thay đổi": the Drift Warnings with the commits that triggered them. */
	@GetMapping("/drift")
	List<EvidenceDriftWarning> drift(@PathVariable UUID disputeId) {
		Dispute dispute = view(disputeId, Tab.DRIFT);
		return this.drift.driftWarnings(dispute.jobId())
			.stream()
			.map(warning -> new EvidenceDriftWarning(warning.id(), warning.kind(), warning.headSha(), warning.fullName(),
					warning.commits(), warning.detectedAt(), warning.reconfirmedAt()))
			.toList();
	}

	/** "Nhật ký kiểm toán": the Job's Audit Log, newest first, 50 entries a page. */
	@GetMapping("/audit")
	EvidenceAuditPage audit(@PathVariable UUID disputeId, @RequestParam(defaultValue = "0") int page) {
		Dispute dispute = view(disputeId, Tab.AUDIT);
		AuditReader.Page found = this.audit.search(dispute.jobId(), null, Math.max(page, 0));
		Set<UUID> actors = new HashSet<>();
		found.items().forEach(entry -> {
			if (entry.actorAccountId() != null) {
				actors.add(entry.actorAccountId());
			}
		});
		Map<UUID, String> names = this.accounts.names(actors);
		return new EvidenceAuditPage(found.items()
			.stream()
			.map(entry -> new EvidenceAuditEntry(entry.id(), entry.occurredAt(), entry.actorAccountId() == null,
					entry.actorAccountId() == null ? null : names.get(entry.actorAccountId()), entry.action()))
			.toList(), found.total(), found.page(), found.size());
	}

	private Dispute view(UUID disputeId, Tab tab) {
		return this.evidence.view(disputeId, this.callers.get().requireAccountId(), tab);
	}

	private static EvidenceDecision handover(String kind, Instant at, Report report) {
		return new EvidenceDecision(kind, at, null, report.milestoneNumber(), report.milestoneTitle(), report.round());
	}

}
