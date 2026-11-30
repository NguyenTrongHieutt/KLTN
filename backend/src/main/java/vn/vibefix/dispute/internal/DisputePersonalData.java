package vn.vibefix.dispute.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import vn.vibefix.job.JobOversight;
import vn.vibefix.job.JobOversight.JobLine;
import vn.vibefix.shared.ErasureBlocker;
import vn.vibefix.shared.PersonalDataParticipant;
import vn.vibefix.shared.PersonalDataSection;

/**
 * {@code dispute}'s part in exports, erasure, and Product deletion (AD-24): a person exports the Disputes
 * they opened and the Team Issues they raised; erasure clears them as the opener, the raiser, the
 * Mentor, or a member of a Self-mentored Job's Crew side (AD-47 exception 7); an open Dispute on a Job whose Customer
 * or Mentor the person is, or on whose stored Crew side they are, blocks it, since its decision needs both parties
 * (Story 20.4), and so does a Team Issue not ended, since its ending names both parties; deleting a Product deletes
 * its Disputes, their Crew sides and its Team Issues. The Job's parties and title come from {@code job}.
 * <p>
 * Split Resolutions are financial records under NFR-10's legal retention (AD-24, A-01): a Product deletion and the retention
 * run never delete them or their statements, an erasure only clears the people, and a person exports their own reasons and
 * statements. {@code job}'s {@code SPLIT_PENDING} blocks a party's erasure while the split is open, so nothing here adds a
 * second blocker.
 */
@Component
class DisputePersonalData implements PersonalDataParticipant {

	static final String DISPUTE_OPEN = "DISPUTE_OPEN";

	static final String TEAM_ISSUE_OPEN = "TEAM_ISSUE_OPEN";

	private final JdbcClient jdbc;

	private final ObjectProvider<JobOversight> jobs;

	DisputePersonalData(JdbcClient jdbc, ObjectProvider<JobOversight> jobs) {
		this.jdbc = jdbc;
		this.jobs = jobs;
	}

	@Override
	public Set<String> tables() {
		return Set.of("dispute.dispute", "dispute.decision", "dispute.execution", "dispute.team_issue", "dispute.statement",
				"dispute.crew_side",
				"dispute.split_resolution", "dispute.split_resolution_statement");
	}

	@Override
	public Optional<PersonalDataSection> export(UUID accountId) {
		List<Map<String, Object>> disputes = this.jdbc.sql("""
				SELECT job_id, reason, status, opened_at FROM dispute.dispute WHERE opener_account_id = :id ORDER BY opened_at, id
				""").param("id", accountId).query((rs, n) -> {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("jobId", rs.getObject("job_id", UUID.class).toString());
			row.put("reason", rs.getString("reason"));
			row.put("status", rs.getString("status"));
			row.put("openedAt", rs.getTimestamp("opened_at").toInstant().toString());
			return row;
		}).list();
		List<Map<String, Object>> issues = this.jdbc.sql("""
				SELECT job_id, reason, phase, raised_at FROM dispute.team_issue WHERE raiser_account_id = :id
				ORDER BY raised_at, id
				""").param("id", accountId).query((rs, n) -> {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("jobId", rs.getObject("job_id", UUID.class).toString());
			row.put("reason", rs.getString("reason"));
			row.put("phase", rs.getString("phase"));
			row.put("raisedAt", rs.getTimestamp("raised_at").toInstant().toString());
			return row;
		}).list();
		List<Map<String, Object>> raised = this.jdbc.sql("""
				SELECT job_id, milestone_number, reason, status, raised_at FROM dispute.split_resolution
				WHERE raiser_account_id = :id ORDER BY raised_at, id
				""").param("id", accountId).query((rs, n) -> {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("jobId", rs.getObject("job_id", UUID.class).toString());
			row.put("milestone", rs.getInt("milestone_number"));
			row.put("reason", rs.getString("reason"));
			row.put("status", rs.getString("status"));
			row.put("raisedAt", rs.getTimestamp("raised_at").toInstant().toString());
			return row;
		}).list();
		List<Map<String, Object>> statements = this.jdbc.sql("""
				SELECT r.job_id, r.milestone_number, s.text, s.submitted_at FROM dispute.split_resolution_statement s
				JOIN dispute.split_resolution r ON r.id = s.resolution_id
				WHERE s.account_id = :id ORDER BY s.submitted_at, s.resolution_id
				""").param("id", accountId).query((rs, n) -> {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("jobId", rs.getObject("job_id", UUID.class).toString());
			row.put("milestone", rs.getInt("milestone_number"));
			row.put("text", rs.getString("text"));
			row.put("submittedAt", rs.getTimestamp("submitted_at").toInstant().toString());
			return row;
		}).list();
		if (disputes.isEmpty() && issues.isEmpty() && raised.isEmpty() && statements.isEmpty()) {
			return Optional.empty();
		}
		Map<String, Object> data = new LinkedHashMap<>();
		if (!disputes.isEmpty()) {
			data.put("disputesOpened", disputes);
		}
		if (!issues.isEmpty()) {
			data.put("teamIssuesRaised", issues);
		}
		if (!raised.isEmpty()) {
			data.put("splitResolutionsRaised", raised);
		}
		if (!statements.isEmpty()) {
			data.put("splitResolutionStatements", statements);
		}
		return Optional.of(new PersonalDataSection("dispute", data));
	}

	@Override
	public void eraseAccount(UUID accountId) {
		this.jdbc.sql("UPDATE dispute.dispute SET opener_account_id = NULL WHERE opener_account_id = :id")
			.param("id", accountId)
			.update();
		this.jdbc.sql("UPDATE dispute.decision SET admin_account_id = NULL WHERE admin_account_id = :id")
			.param("id", accountId)
			.update();
		this.jdbc.sql("UPDATE dispute.statement SET account_id = NULL WHERE account_id = :id").param("id", accountId).update();
		// The Dispute keeps that it had a Crew side, without the person.
		this.jdbc.sql("UPDATE dispute.crew_side SET member_account_id = NULL WHERE member_account_id = :id")
			.param("id", accountId)
			.update();
		this.jdbc.sql("UPDATE dispute.team_issue SET raiser_account_id = NULL WHERE raiser_account_id = :id")
			.param("id", accountId)
			.update();
		for (String column : List.of("mentor_account_id", "assigned_admin_id", "decided_by_admin_id")) {
			this.jdbc.sql("UPDATE dispute.team_issue SET %s = NULL WHERE %s = :id".formatted(column, column))
				.param("id", accountId)
				.update();
		}
		// A Split Resolution stays with its text and its decision record, without the person (A-01).
		for (String column : List.of("raiser_account_id", "assigned_admin_id", "decided_by_admin_id")) {
			this.jdbc.sql("UPDATE dispute.split_resolution SET %s = NULL WHERE %s = :id".formatted(column, column))
				.param("id", accountId)
				.update();
		}
		this.jdbc.sql("UPDATE dispute.split_resolution_statement SET account_id = NULL WHERE account_id = :id")
			.param("id", accountId)
			.update();
	}

	@Override
	public void deleteProduct(UUID productId) {
		for (String table : List.of("dispute.execution", "dispute.decision", "dispute.statement", "dispute.crew_side")) {
			this.jdbc.sql("DELETE FROM %s WHERE dispute_id IN (SELECT id FROM dispute.dispute WHERE product_id = :id)"
				.formatted(table)).param("id", productId).update();
		}
		this.jdbc.sql("DELETE FROM dispute.dispute WHERE product_id = :id").param("id", productId).update();
		this.jdbc.sql("DELETE FROM dispute.team_issue WHERE product_id = :id").param("id", productId).update();
	}

	/**
	 * Each open Dispute on a Job whose Customer or Mentor the account is, or on whose Crew side it is
	 * ({@code DISPUTE_OPEN}), and each Job with a
	 * Team Issue not ended that the account raised or answers ({@code TEAM_ISSUE_OPEN}), each with its Job's title.
	 */
	@Override
	public List<ErasureBlocker> erasureBlockers(UUID accountId) {
		List<ErasureBlocker> blockers = new ArrayList<>();
		// A side of an open Dispute: the Job's Customer or Mentor, or in a Self-mentored Job a member of the Crew side
		// stored on it (AD-47 exception 7), who may still have to state.
		Set<UUID> onCrewSide = Set.copyOf(this.jdbc.sql("""
				SELECT d.job_id FROM dispute.dispute d JOIN dispute.crew_side s ON s.dispute_id = d.id
				WHERE d.status = 'OPEN' AND s.member_account_id = :id
				""").param("id", accountId).query(UUID.class).list());
		this.jdbc.sql("SELECT job_id FROM dispute.dispute WHERE status = 'OPEN' ORDER BY job_id")
			.query(UUID.class)
			.list()
			.forEach(jobId -> this.jobs.getObject()
				.job(jobId)
				.filter(job -> accountId.equals(job.customerId()) || accountId.equals(job.mentorId())
						|| onCrewSide.contains(jobId))
				.ifPresent(job -> blockers.add(new ErasureBlocker("dispute", DISPUTE_OPEN, jobId, job.title()))));
		this.jdbc.sql("""
				SELECT DISTINCT job_id FROM dispute.team_issue
				WHERE phase <> 'ENDED' AND (raiser_account_id = :id OR mentor_account_id = :id) ORDER BY job_id
				""")
			.param("id", accountId)
			.query(UUID.class)
			.list()
			.forEach(jobId -> blockers.add(new ErasureBlocker("dispute", TEAM_ISSUE_OPEN, jobId,
					this.jobs.getObject().job(jobId).map(JobLine::title).orElse(null))));
		return blockers;
	}

}
