package vn.vibefix.repo.internal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.audit.AuditActor;
import vn.vibefix.audit.AuditEntry;
import vn.vibefix.audit.AuditLog;
import vn.vibefix.audit.AuditObject;
import vn.vibefix.github.PlatformRepositories.PlatformRepository;
import vn.vibefix.identity.GitHubGate;
import vn.vibefix.identity.GitHubLinkBlocker;
import vn.vibefix.identity.GitHubLinkParticipant;
import vn.vibefix.job.JobBusy;
import vn.vibefix.job.JobBusy.BusyJob;
import vn.vibefix.repo.internal.JobGrants.Grant;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;

/**
 * "Xem mã trên GitHub" (R84, AD-11, AD-20, Story 26.6): the Customer's read of the Intermediary Repository as a switch
 * on the Job, kept on its latest Setup attempt ({@code repo.job_setup.customer_read}). J6's first attempt records it on
 * when the Product links a repository and off otherwise; "Thử lại" copies it. The Customer changes it from J6's first
 * attempt while the Job is Starting, then while the latest attempt is {@code DONE}, until the repositories are deleted.
 * <ul>
 * <li>On: the GitHub gate, then, once the attempt is done, a read invitation to the Intermediary Repository, through the
 * same operation as before (read-only on an Assessment Job's copy); during Setup, Setup's resolving transaction grants
 * it.</li>
 * <li>Off: the Customer's live read is revoked and read back (FR-21).</li>
 * </ul>
 * A read that ends without the Customer's command (declined, left, renewals out, an account lock, no linked account
 * when Setup grants) turns the switch off with it, so it never reads on with no read behind it. While the switch is on
 * and available, the Customer cannot unlink GitHub ({@code INTERMEDIARY_READ}, R78, FR-80).
 */
@Component
class IntermediaryReads implements GitHubLinkParticipant {

	/** The GitHub-link blocker this module reports while the switch is on and available. */
	static final String BLOCKER = "INTERMEDIARY_READ";

	/**
	 * The switch as the Job's latest attempt holds it.
	 * @param available whether the Customer may change it now: from J6's first attempt while the Job is Starting, then
	 * while the attempt is {@code DONE}, until the repositories are deleted
	 */
	record Switch(UUID setupId, boolean on, boolean available) {
	}

	private record Latest(UUID setupId, String status, boolean on, boolean deleted) {
	}

	private final JdbcClient jdbc;

	private final JobBusy busy;

	private final GitHubGate gitHub;

	/** Looked up on use: the grants need the directories, which need {@code operations}. */
	private final ObjectProvider<JobGrants> grants;

	/** Looked up on use: the revocations read the grants. */
	private final ObjectProvider<Revocations> revocations;

	/** Looked up on use, as everywhere in this module: the Setup's repositories. */
	private final ObjectProvider<JobSetups> setups;

	private final AuditLog auditLog;

	IntermediaryReads(JdbcClient jdbc, JobBusy busy, GitHubGate gitHub, ObjectProvider<JobGrants> grants,
			ObjectProvider<Revocations> revocations, ObjectProvider<JobSetups> setups, AuditLog auditLog) {
		this.jdbc = jdbc;
		this.busy = busy;
		this.gitHub = gitHub;
		this.grants = grants;
		this.revocations = revocations;
		this.setups = setups;
		this.auditLog = auditLog;
	}

	/** The Job's switch, or none before J6's first attempt and for a Job with no platform repositories. */
	Optional<Switch> of(BusyJob job) {
		return latest(job.jobId(), false).map(latest -> new Switch(latest.setupId(), latest.on(), available(job, latest)));
	}

	/**
	 * The Customer's command. The latest attempt's row is locked first, so a change and Setup's resolving transaction run
	 * one after the other; the same value again changes nothing, but an "on" that finds no live read on a done attempt
	 * invites again.
	 * @throws ApiException {@code CONFLICT READ_SWITCH_UNAVAILABLE} outside the window; {@code FORBIDDEN
	 * GITHUB_NOT_LINKED} (or {@code ACCOUNT_LOCKED}) for "on" without a linked GitHub account
	 */
	@Transactional
	void change(BusyJob job, UUID customerId, boolean on) {
		if (on) {
			this.gitHub.requireGitHubLinked(customerId);
		}
		Latest latest = latest(job.jobId(), true).filter(found -> available(job, found))
			.orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, RepoReason.READ_SWITCH_UNAVAILABLE));
		if (latest.on() != on) {
			this.jdbc.sql("UPDATE repo.job_setup SET customer_read = :on WHERE id = :id")
				.param("on", on)
				.param("id", latest.setupId())
				.update();
			this.auditLog.record(AuditEntry.of(AuditActor.user(customerId), on ? "repo.read_switch_on" : "repo.read_switch_off",
					AuditObject.of("repo.job_setup", latest.setupId())).forJob(job.jobId()));
		}
		if (on) {
			grantIfDone(job, latest.setupId());
			return;
		}
		Revocations revocations = this.revocations.getObject();
		this.grants.getObject().ofJob(job.jobId()).stream().filter(IntermediaryReads::live).forEach(revocations::revokeRead);
	}

	/**
	 * The System turns the switch off because the read ended without the Customer's command, audited by {@code action}:
	 * a read that lapsed, an account lock, or no linked account when Setup granted. Nothing else moves.
	 */
	@Transactional
	void systemOff(UUID jobId, String action) {
		Latest latest = latest(jobId, true).orElse(null);
		if (latest == null || !latest.on()) {
			return;
		}
		this.jdbc.sql("UPDATE repo.job_setup SET customer_read = FALSE WHERE id = :id").param("id", latest.setupId()).update();
		this.auditLog.record(AuditEntry.of(AuditActor.system(), action, AuditObject.of("repo.job_setup", latest.setupId()))
			.forJob(jobId));
	}

	/**
	 * A revocation of the Customer's read read back while the switch is on: they turned it off and on again before GitHub
	 * confirmed the first, so the read is granted anew now.
	 */
	@Transactional
	void revoked(UUID jobId) {
		BusyJob job = this.busy.job(jobId).orElse(null);
		Latest latest = latest(jobId, true).orElse(null);
		if (job == null || latest == null || !latest.on() || !available(job, latest)) {
			return;
		}
		grantIfDone(job, latest.setupId());
	}

	/** Whether the switch of a Setup's Job is on, read under the row lock its resolving transaction holds. */
	boolean on(UUID setupId) {
		return this.jdbc.sql("SELECT customer_read FROM repo.job_setup WHERE id = :id")
			.param("id", setupId)
			.query(Boolean.class)
			.optional()
			.orElse(false);
	}

	/**
	 * Each Job of the account whose switch is on and available: unlinking GitHub would leave its read invitation, or
	 * the one Setup is about to send, naming an account the person no longer links (R78, R84, FR-80).
	 */
	@Override
	public List<GitHubLinkBlocker> githubLinkBlockers(UUID accountId) {
		return this.jdbc.sql("""
				SELECT j.id, j.title FROM job.job j
				JOIN LATERAL (SELECT status, customer_read, deleted_at FROM repo.job_setup s WHERE s.job_id = j.id
				              ORDER BY s.started_at DESC, s.id DESC LIMIT 1) latest ON TRUE
				WHERE j.customer_account_id = :id AND latest.customer_read AND latest.deleted_at IS NULL
				  AND (j.state = 'STARTING' OR latest.status = 'DONE')
				ORDER BY j.created_at, j.id
				""")
			.param("id", accountId)
			.query((rs, n) -> new GitHubLinkBlocker("repo", BLOCKER, rs.getObject("id", UUID.class), rs.getString("title")))
			.list();
	}

	/** The Customer's read once the attempt is done; during Setup its resolving transaction grants it. */
	private void grantIfDone(BusyJob job, UUID setupId) {
		JobSetups.Setup setup = this.setups.getObject().find(setupId).orElse(null);
		if (setup == null || !"DONE".equals(setup.status())) {
			return;
		}
		PlatformRepository intermediary = setup.intermediary();
		if (intermediary == null) {
			return;
		}
		JobGrants grants = this.grants.getObject();
		grants.customer(job).ifPresent(person -> grants.grant(job, person, intermediary, false, setup.assessment()));
	}

	/** From J6's first attempt while the Job is Starting, then while the attempt is done, until the deletion. */
	private static boolean available(BusyJob job, Latest latest) {
		return !latest.deleted() && ("STARTING".equals(job.state()) || "DONE".equals(latest.status()));
	}

	/** The Customer's read that is still live: neither being revoked nor ended. */
	private static boolean live(Grant grant) {
		return grant.customer() && List.of("INVITING", "INVITED", "ACCEPTED").contains(grant.status());
	}

	private Optional<Latest> latest(UUID jobId, boolean lock) {
		return this.jdbc.sql("SELECT id, status, customer_read, deleted_at IS NOT NULL AS deleted FROM repo.job_setup"
				+ " WHERE job_id = :job ORDER BY started_at DESC, id DESC LIMIT 1" + (lock ? " FOR UPDATE" : ""))
			.param("job", jobId)
			.query((rs, n) -> new Latest(rs.getObject("id", UUID.class), rs.getString("status"), rs.getBoolean("customer_read"),
					rs.getBoolean("deleted")))
			.optional();
	}

}
