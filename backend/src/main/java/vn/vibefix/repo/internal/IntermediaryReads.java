package vn.vibefix.repo.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
import vn.vibefix.shared.IdGenerator;
import vn.vibefix.shared.RateLimitedException;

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
 * A read that ends without the Customer's command (declined, left, renewals out, an account lock, nobody to invite
 * when the read is granted) turns the switch off with it, so it never reads on with no read behind it. While the switch
 * is on and available, the Customer cannot unlink GitHub ({@code INTERMEDIARY_READ}, R78, FR-80). Each switch-on
 * invites the Customer again and sends an e-mail, so the command turns it on at most {@value #SWITCH_ONS} times per Job
 * in {@link #SWITCH_ON_WINDOW} (the author's decision of 2026-12-10); turning it off is never limited.
 * <p>
 * One lock order holds everywhere: the Job's latest attempt row ({@link #lockFor}) before any of the Customer's grant
 * rows. The command takes it first; so do Setup's resolving transaction, which updates that row, the revocation's
 * read-back, a lapse, a lock, and a Product's deletion before they write a Customer grant.
 */
@Component
class IntermediaryReads implements GitHubLinkParticipant {

	/** The GitHub-link blocker this module reports while the switch is on and available. */
	static final String BLOCKER = "INTERMEDIARY_READ";

	/** Switch-ons per Job in {@link #SWITCH_ON_WINDOW}: the next is refused {@code READ_SWITCH_LIMIT}. */
	static final int SWITCH_ONS = 3;

	/** The rolling window the switch-ons are counted in. */
	static final Duration SWITCH_ON_WINDOW = Duration.ofHours(24);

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

	private final IdGenerator ids;

	private final Clock clock;

	IntermediaryReads(JdbcClient jdbc, JobBusy busy, GitHubGate gitHub, ObjectProvider<JobGrants> grants,
			ObjectProvider<Revocations> revocations, ObjectProvider<JobSetups> setups, AuditLog auditLog, IdGenerator ids,
			Clock clock) {
		this.jdbc = jdbc;
		this.busy = busy;
		this.gitHub = gitHub;
		this.grants = grants;
		this.revocations = revocations;
		this.setups = setups;
		this.auditLog = auditLog;
		this.ids = ids;
		this.clock = clock;
	}

	/** The Job's switch, or none before J6's first attempt and for a Job with no platform repositories. */
	Optional<Switch> of(BusyJob job) {
		return latest(job.jobId(), false).map(latest -> new Switch(latest.setupId(), latest.on(), available(job, latest)));
	}

	/**
	 * The Customer's command. The latest attempt's row is locked first, so a change and Setup's resolving transaction run
	 * one after the other; the same value again changes nothing, but an "on" that finds no live read on a done attempt
	 * invites again. "On" holds the Customer's account row until the end, so an unlink waits for it and then sees the
	 * switch, or this sees the link gone.
	 * @throws ApiException {@code CONFLICT READ_SWITCH_UNAVAILABLE} outside the window, checked first; {@code FORBIDDEN
	 * GITHUB_NOT_LINKED} (or {@code ACCOUNT_LOCKED}) for "on" without a linked GitHub account
	 * @throws RateLimitedException {@code READ_SWITCH_LIMIT} for an off-to-on past {@value #SWITCH_ONS} in
	 * {@link #SWITCH_ON_WINDOW}
	 */
	@Transactional
	void change(BusyJob job, UUID customerId, boolean on) {
		Latest latest = latest(job.jobId(), true).filter(found -> available(job, found))
			.orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, RepoReason.READ_SWITCH_UNAVAILABLE));
		if (on) {
			this.gitHub.requireGitHubLinkedHeld(customerId);
		}
		if (on && !latest.on()) {
			countSwitchOn(job.jobId());
		}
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
	 * The Job's latest attempt row, locked for the rest of the caller's transaction: what a System path takes before it
	 * writes a Customer grant, in the order the command takes them.
	 */
	@Transactional
	void lockFor(UUID jobId) {
		latest(jobId, true);
	}

	/**
	 * An account lock (AD-19): the switch goes off on every Job the account is the Customer of, whatever its read, so
	 * that unlocking restores nothing -- neither a read still being revoked nor one Setup has yet to grant.
	 */
	@Transactional
	void locked(UUID accountId) {
		this.jdbc.sql("SELECT id FROM job.job WHERE customer_account_id = :account ORDER BY id")
			.param("account", accountId)
			.query(UUID.class)
			.list()
			.forEach(jobId -> systemOff(jobId, "repo.read_switch_off_locked"));
	}

	/**
	 * The System turns the switch off because the read ended without the Customer's command, audited by {@code action}:
	 * a read that lapsed, an account lock, or nobody to invite when the read is granted. Nothing else moves.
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

	/**
	 * Counts one switch-on of the Job, under the latest attempt's lock the command holds, so two commands at once count
	 * one after the other. The rows older than the window go first; with {@value #SWITCH_ONS} left, the refusal waits
	 * until the oldest of them leaves the window.
	 */
	private void countSwitchOn(UUID jobId) {
		Instant now = this.clock.instant();
		this.jdbc.sql("DELETE FROM repo.read_switch_on WHERE job_id = :job AND switched_on_at <= :since")
			.param("job", jobId)
			.param("since", Timestamp.from(now.minus(SWITCH_ON_WINDOW)))
			.update();
		List<Instant> recent = this.jdbc
			.sql("SELECT switched_on_at FROM repo.read_switch_on WHERE job_id = :job ORDER BY switched_on_at DESC")
			.param("job", jobId)
			.query((rs, n) -> rs.getTimestamp("switched_on_at").toInstant())
			.list();
		if (recent.size() >= SWITCH_ONS) {
			Instant oldest = recent.get(SWITCH_ONS - 1);
			throw new RateLimitedException(Duration.between(now, oldest.plus(SWITCH_ON_WINDOW)),
					RepoReason.READ_SWITCH_LIMIT);
		}
		this.jdbc.sql("INSERT INTO repo.read_switch_on (id, job_id, switched_on_at) VALUES (:id, :job, :now)")
			.param("id", this.ids.newId())
			.param("job", jobId)
			.param("now", Timestamp.from(now))
			.update();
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
		Optional<JobGrants.Person> customer = grants.customer(job);
		if (customer.isEmpty()) {
			// No linked GitHub account, or an account locked or erased meanwhile: the switch does not stay on for nobody.
			systemOff(job.jobId(), "repo.read_switch_off_customer_unavailable");
			return;
		}
		grants.grant(job, customer.get(), intermediary, false, setup.assessment());
	}

	/** From J6's first attempt while the Job is Starting, then while the attempt is done, until the deletion. */
	private static boolean available(BusyJob job, Latest latest) {
		return !latest.deleted() && ("STARTING".equals(job.state()) || "DONE".equals(latest.status()));
	}

	/**
	 * The Customer's read that is still live: neither being revoked nor ended. A read GitHub granted at once
	 * ({@code MEMBER_DRIFT}) holds access too, so it is revoked like the others.
	 */
	private static boolean live(Grant grant) {
		return grant.customer() && !List.of("REVOKING", "REVOKED", "LAPSED").contains(grant.status());
	}

	/**
	 * The Job's latest attempt, locked when asked. A lock that waited on an attempt "Thử lại" has just replaced reads the
	 * latest again and locks that one, so no change is written to an attempt that is no longer the Job's.
	 */
	private Optional<Latest> latest(UUID jobId, boolean lock) {
		Optional<Latest> found = read(jobId, lock);
		while (lock && found.isPresent()) {
			Optional<Latest> now = read(jobId, false);
			if (now.isEmpty() || now.get().setupId().equals(found.get().setupId())) {
				return found;
			}
			found = read(jobId, true);
		}
		return found;
	}

	private Optional<Latest> read(UUID jobId, boolean lock) {
		return this.jdbc.sql("SELECT id, status, customer_read, deleted_at IS NOT NULL AS deleted FROM repo.job_setup"
				+ " WHERE job_id = :job ORDER BY started_at DESC, id DESC LIMIT 1" + (lock ? " FOR UPDATE" : ""))
			.param("job", jobId)
			.query((rs, n) -> new Latest(rs.getObject("id", UUID.class), rs.getString("status"), rs.getBoolean("customer_read"),
					rs.getBoolean("deleted")))
			.optional();
	}

}
