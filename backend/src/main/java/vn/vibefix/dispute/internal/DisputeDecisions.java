package vn.vibefix.dispute.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.audit.AuditActor;
import vn.vibefix.audit.AuditEntry;
import vn.vibefix.audit.AuditLog;
import vn.vibefix.audit.AuditObject;
import vn.vibefix.dispute.DisputeQueue;
import vn.vibefix.dispute.internal.Disputes.Dispute;
import vn.vibefix.identity.AdministratorStepUp;
import vn.vibefix.job.MilestoneSettlements;
import vn.vibefix.job.MilestoneSettlements.Next;
import vn.vibefix.job.MilestoneSplits;
import vn.vibefix.payment.Ledger;
import vn.vibefix.shared.AdminReadGrants;
import vn.vibefix.shared.AdminReadItem;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.IdGenerator;

/**
 * Taking and deciding Disputes (FR-54, AD-20, AD-31, SG-10): an Administrator takes a Dispute (another may
 * take it over), and only the assignee records a decision after a fresh step-up. The amounts must sum to
 * what the Held Milestone holds; "Tiếp tục" needs a Planned Milestone left. The decision is recorded and
 * audited with its reasoning and totals, and its execution starts at step 0.
 * <p>
 * Taking pushes the Dispute's read grant ({@link AdminReadItem#forDispute()}) down to every module holding
 * Job content; a takeover ends the old one at once, and the decision ends it 30 days later (Story 15.2). The
 * decision is written with its evidence snapshot (Story 15.3).
 */
@Component
class DisputeDecisions implements DisputeQueue {

	record Decision(UUID disputeId, @Nullable UUID milestoneId, @Nullable Long releasableVnd, @Nullable Long releaseVnd,
			@Nullable Long refundVnd, String nextState, String reasoning, Instant decidedAt) {
	}

	record Execution(UUID disputeId, String status, int step, @Nullable String failure) {
	}

	/** How long the assignee still reads the evidence after the decision (AD-20). */
	static final Duration GRANT_AFTER_DECISION = Duration.ofDays(30);

	/** How a decision ended: recorded, or refused by the step-up (thrown after commit). */
	sealed interface Outcome {

		record Recorded() implements Outcome {
		}

		record Refused(ApiException refusal, boolean endSession) implements Outcome {
		}

	}

	private final JdbcClient jdbc;

	private final Disputes disputes;

	private final MilestoneSettlements settlements;

	private final Ledger ledger;

	private final AdministratorStepUp stepUp;

	private final AuditLog auditLog;

	private final Clock clock;

	private final ObjectProvider<DisputeStatements> statements;

	private final List<AdminReadGrants> grants;

	private final IdGenerator ids;

	private final ObjectProvider<EvidenceSnapshots> snapshots;

	private final TakeConflicts conflicts;

	private final MilestoneSplits splits;

	DisputeDecisions(JdbcClient jdbc, Disputes disputes, MilestoneSettlements settlements, Ledger ledger, AdministratorStepUp stepUp,
			AuditLog auditLog, Clock clock, ObjectProvider<DisputeStatements> statements, List<AdminReadGrants> grants,
			IdGenerator ids, ObjectProvider<EvidenceSnapshots> snapshots, TakeConflicts conflicts, MilestoneSplits splits) {
		this.splits = splits;
		this.conflicts = conflicts;
		this.statements = statements;
		this.snapshots = snapshots;
		this.grants = grants;
		this.ids = ids;
		this.jdbc = jdbc;
		this.disputes = disputes;
		this.settlements = settlements;
		this.ledger = ledger;
		this.stepUp = stepUp;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Override
	public List<Waiting> awaiting() {
		return this.jdbc.sql("""
				SELECT d.id, d.opened_at FROM dispute.dispute d
				WHERE d.status = 'OPEN' AND NOT EXISTS (SELECT 1 FROM dispute.decision x WHERE x.dispute_id = d.id)
				ORDER BY d.opened_at, d.id
				""").query((rs, n) -> new Waiting(rs.getObject("id", UUID.class), rs.getTimestamp("opened_at").toInstant())).list();
	}

	@Override
	public List<FailedExecution> executionsFailed() {
		return this.jdbc.sql("""
				SELECT d.id, d.job_id, x.step, x.failure, x.updated_at FROM dispute.execution x
				JOIN dispute.dispute d ON d.id = x.dispute_id
				WHERE x.status = 'EXECUTION_FAILED' ORDER BY x.updated_at, d.id
				""").query((rs, n) -> new FailedExecution(rs.getObject("id", UUID.class), rs.getObject("job_id", UUID.class),
				rs.getInt("step"), rs.getString("failure"), rs.getTimestamp("updated_at").toInstant())).list();
	}

	@Override
	public List<Waiting> teamIssuesEscalated() {
		return this.jdbc.sql("SELECT id, escalated_at FROM dispute.team_issue WHERE phase = 'ESCALATED' ORDER BY escalated_at, id")
			.query((rs, n) -> new Waiting(rs.getObject("id", UUID.class), rs.getTimestamp("escalated_at").toInstant()))
			.list();
	}

	@Override
	public List<Waiting> splitResolutionsOpen() {
		return this.jdbc.sql("SELECT id, raised_at FROM dispute.split_resolution WHERE status = 'OPEN' ORDER BY raised_at, id")
			.query((rs, n) -> new Waiting(rs.getObject("id", UUID.class), rs.getTimestamp("raised_at").toInstant()))
			.list();
	}

	/**
	 * "Nhận xử lý": the Administrator takes the Dispute, over another if need be, and reads its evidence under
	 * a new grant; the assignee taking it again changes nothing.
	 * @throws ApiException {@code NOT_FOUND}; {@code CONFLICT ALREADY_DECIDED}; {@code GUARD_FAILED CONFLICT_OF_INTEREST}
	 */
	@Transactional
	void take(UUID disputeId, UUID administrator) {
		Dispute dispute = this.disputes.find(disputeId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		Assignment current = this.jdbc
			.sql("SELECT assigned_admin_id, grant_id FROM dispute.dispute WHERE id = :id FOR UPDATE")
			.param("id", disputeId)
			.query((rs, n) -> new Assignment(rs.getObject("assigned_admin_id", UUID.class), rs.getObject("grant_id", UUID.class)))
			.single();
		if (decision(disputeId).isPresent()) {
			throw new ApiException(ErrorCode.CONFLICT, DisputeReason.ALREADY_DECIDED);
		}
		if (administrator.equals(current.adminId()) && current.grantId() != null) {
			return;
		}
		this.conflicts.refuseIfLinked(administrator, this.conflicts.involvedInJob(dispute.jobId()), "dispute.dispute", disputeId,
				dispute.jobId());
		Instant now = this.clock.instant();
		UUID previous = current.grantId();
		if (previous != null) {
			this.grants.forEach(module -> module.endAdminRead(previous, now));
		}
		UUID grant = this.ids.newId();
		this.grants.forEach(
				module -> module.grantAdminRead(grant, administrator, dispute.jobId(),
						dispute.selfMentored() ? AdminReadItem.forSelfMentoredDispute() : AdminReadItem.forDispute(), disputeId));
		this.jdbc.sql("UPDATE dispute.dispute SET assigned_admin_id = :admin, assigned_at = :now, grant_id = :grant WHERE id = :id")
			.param("id", disputeId)
			.param("admin", administrator)
			.param("now", Timestamp.from(now))
			.param("grant", grant)
			.update();
		this.auditLog.record(AuditEntry.of(AuditActor.user(administrator), "dispute.dispute_taken",
				AuditObject.of("dispute.dispute", disputeId)).forJob(dispute.jobId()));
	}

	/**
	 * Whether a decision on the Held Milestone can only refund (FR-54, AD-29, AD-31): it has no would-be split party,
	 * which only a Self-mentored Job's Milestone can lack. {@link #decide} refuses a release on it.
	 */
	boolean refundOnly(UUID milestoneId) {
		return !this.splits.hasWouldBeSplitParty(milestoneId);
	}

	/**
	 * The assignee's decision, after the step-up, in one transaction with its execution row.
	 * @throws ApiException {@code CONFLICT NOT_ASSIGNED} for an Administrator who did not take it (SG-31: every
	 * Administrator sees the Dispute, so the refusal is no {@code FORBIDDEN}); {@code CONFLICT ALREADY_DECIDED};
	 * {@code VALIDATION AMOUNTS_MISMATCH}, {@code NO_SPLIT_PARTY} or {@code NOTHING_TO_CONTINUE}; {@code VALIDATION}
	 */
	@Transactional
	Outcome decide(UUID disputeId, UUID administrator, @Nullable Long releaseVnd, @Nullable Long refundVnd, Next next,
			String reasoning, String stepUpCode) {
		Dispute dispute = this.disputes.find(disputeId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		if (!administrator.equals(assignee(disputeId))) {
			throw new ApiException(ErrorCode.CONFLICT, DisputeReason.NOT_ASSIGNED);
		}
		if (decision(disputeId).isPresent() || !"OPEN".equals(dispute.status())) {
			throw new ApiException(ErrorCode.CONFLICT, DisputeReason.ALREADY_DECIDED);
		}
		if (!this.statements.getObject().decidable(dispute)) {
			throw new ApiException(ErrorCode.GUARD_FAILED, DisputeReason.STATEMENT_PERIOD_OPEN,
					Map.of("until", dispute.statementDueAt().toString()));
		}
		String text = reasoning.strip();
		if (text.isEmpty() || text.length() > 4000) {
			throw new ApiException(ErrorCode.VALIDATION);
		}
		UUID milestone = dispute.milestoneId();
		Long releasable = milestone == null ? null : this.ledger.releasable(milestone);
		if (milestone != null && (releaseVnd == null || refundVnd == null || releaseVnd < 0 || refundVnd < 0
				|| releaseVnd + refundVnd != releasable)) {
			throw new ApiException(ErrorCode.VALIDATION, DisputeReason.AMOUNTS_MISMATCH,
					Map.of("releasableVnd", releasable));
		}
		// AD-29, AD-31 (review M-01): nothing is released on a Milestone with no would-be split party, which only a
		// Self-mentored Job can have. Refused here, before the step-up and before the decision is recorded: a recorded
		// decision is final, and its execution would fail in M8's guard on every retry with the Job frozen.
		if (milestone != null && releaseVnd > 0 && !this.splits.hasWouldBeSplitParty(milestone)) {
			throw new ApiException(ErrorCode.VALIDATION, DisputeReason.NO_SPLIT_PARTY);
		}
		if (next == Next.CONTINUE && !this.settlements.plannedRemains(dispute.jobId())) {
			throw new ApiException(ErrorCode.VALIDATION, DisputeReason.NOTHING_TO_CONTINUE);
		}
		AdministratorStepUp.Result stepUp = this.stepUp.check(administrator, stepUpCode);
		if (!stepUp.passed()) {
			return new Outcome.Refused(stepUp.refusal(), stepUp.endSession());
		}
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO dispute.decision (dispute_id, admin_account_id, milestone_id, releasable_vnd, release_vnd, refund_vnd,
				    next_state, reasoning, decided_at, evidence_snapshot)
				VALUES (:id, :admin, :milestone, :releasable, :release, :refund, :next, :reasoning, :now, CAST(:snapshot AS JSONB))
				""")
			.param("id", disputeId)
			.param("admin", administrator)
			.param("milestone", milestone)
			.param("releasable", releasable)
			.param("release", milestone == null ? null : releaseVnd)
			.param("refund", milestone == null ? null : refundVnd)
			.param("next", next.name())
			.param("reasoning", text)
			.param("now", now)
			.param("snapshot", EvidenceSnapshots.json(this.snapshots.getObject().take(dispute, now.toInstant())))
			.update();
		this.jdbc.sql("INSERT INTO dispute.execution (dispute_id, status, step, updated_at) VALUES (:id, 'RUNNING', 0, :now)")
			.param("id", disputeId)
			.param("now", now)
			.update();
		this.auditLog.record(AuditEntry.of(AuditActor.user(administrator), "dispute.decision_recorded",
				AuditObject.of("dispute.dispute", disputeId)).forJob(dispute.jobId()));
		UUID grant = this.jdbc.sql("SELECT grant_id FROM dispute.dispute WHERE id = :id")
			.param("id", disputeId)
			.query((rs, n) -> rs.getObject("grant_id", UUID.class))
			.single();
		if (grant != null) {
			Instant ends = now.toInstant().plus(GRANT_AFTER_DECISION);
			this.grants.forEach(module -> module.endAdminRead(grant, ends));
		}
		return new Outcome.Recorded();
	}

	/**
	 * Whether {@code administrator} reads the Dispute's Evidence Package now: its assignee, under the grant
	 * their take opened, until 30 days after the decision.
	 */
	boolean evidenceReadable(UUID disputeId, UUID administrator) {
		Assignment current = this.jdbc.sql("SELECT assigned_admin_id, grant_id FROM dispute.dispute WHERE id = :id")
			.param("id", disputeId)
			.query((rs, n) -> new Assignment(rs.getObject("assigned_admin_id", UUID.class), rs.getObject("grant_id", UUID.class)))
			.optional()
			.orElse(null);
		if (current == null || current.grantId() == null || !administrator.equals(current.adminId())) {
			return false;
		}
		return decision(disputeId).map(decided -> this.clock.instant().isBefore(decided.decidedAt().plus(GRANT_AFTER_DECISION)))
			.orElse(true);
	}

	private record Assignment(@Nullable UUID adminId, @Nullable UUID grantId) {
	}

	@Nullable UUID assignee(UUID disputeId) {
		return this.jdbc.sql("SELECT assigned_admin_id FROM dispute.dispute WHERE id = :id")
			.param("id", disputeId)
			.query(UUID.class)
			.optional()
			.orElse(null);
	}

	Optional<Decision> decision(UUID disputeId) {
		return this.jdbc.sql("SELECT * FROM dispute.decision WHERE dispute_id = :id").param("id", disputeId).query((rs, n) -> {
			UUID milestone = rs.getObject("milestone_id", UUID.class);
			return new Decision(disputeId, milestone, milestone == null ? null : rs.getLong("releasable_vnd"),
					milestone == null ? null : rs.getLong("release_vnd"), milestone == null ? null : rs.getLong("refund_vnd"),
					rs.getString("next_state"), rs.getString("reasoning"), rs.getTimestamp("decided_at").toInstant());
		}).optional();
	}

	Optional<Execution> execution(UUID disputeId) {
		return this.jdbc.sql("SELECT * FROM dispute.execution WHERE dispute_id = :id")
			.param("id", disputeId)
			.query((rs, n) -> new Execution(disputeId, rs.getString("status"), rs.getInt("step"), rs.getString("failure")))
			.optional();
	}

}
