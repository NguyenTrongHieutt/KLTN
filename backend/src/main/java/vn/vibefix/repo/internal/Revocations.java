package vn.vibefix.repo.internal;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.audit.AuditActor;
import vn.vibefix.audit.AuditEntry;
import vn.vibefix.audit.AuditLog;
import vn.vibefix.audit.AuditObject;
import vn.vibefix.identity.AccountLocked;
import vn.vibefix.identity.Administrators;
import vn.vibefix.job.CrewMemberRemoved;
import vn.vibefix.job.JobBusy;
import vn.vibefix.job.JobBusy.BusyJob;
import vn.vibefix.job.JobTransitioned;
import vn.vibefix.notification.Audience;
import vn.vibefix.notification.NotificationRequest;
import vn.vibefix.notification.Notifications;
import vn.vibefix.notification.Recipient;
import vn.vibefix.notification.TodoRequest;
import vn.vibefix.notification.Todos;
import vn.vibefix.operations.ExternalOperations;
import vn.vibefix.operations.OperationRequest;
import vn.vibefix.operations.OperationStatus;
import vn.vibefix.repo.internal.JobGrants.Grant;
import vn.vibefix.shared.ProcessedEvents;
import vn.vibefix.timers.DeadlineRequest;
import vn.vibefix.timers.Deadlines;

/**
 * Revocation (FR-21, FR-59, FR-82, AD-11, AD-19, R17). J8 or J10 revokes every grant of the Mentor and the Crew on the
 * Job, read included, and leaves the Customer's read on the Intermediary Repository (R5), which lasts until the
 * repositories are deleted; a locked account revokes that person's grants on every Job, the Customer's read included; a
 * member who leaves, or whose lock counted as leaving, revokes their own on that Job; an erased Customer's read is
 * revoked before its rows go. A revoked grant is {@code REVOKING} at once, which supersedes its pending invitation or
 * raise, since those act only on their own status; its operation removes the access and reads the removal back, and
 * Administrators hear if it is still not done 15 minutes later. Reaching Closed or Cancelled also schedules the
 * repositories' deletion 30 days later. Unlocking restores nothing.
 * <p>
 * That deletion date is set here and nowhere else, so this is also where the Customer's duty to fetch the code
 * hangs off it (FR-21, FR-38, D10, Story 23.10b): a Job that ends with its handover work still only in the
 * Intermediary Repository opens {@value #DOWNLOAD_TODO} with that date, schedules
 * {@value DownloadReminder#KEY} for each lead time before it, and, when the closing choice's deadline was what
 * ended the Job, sends {@value #UNCONFIRMED}. One instant decides all three dates. An Assessment Job has no
 * handover work and gets none of it.
 */
@Component
class Revocations {

	static final String REVOKE = "repo.grant_revoke";

	static final String REVOKED = "repo.access_revoked";

	static final String DELAYED = "operations.revocation_delayed";

	/** FR-21, D10: fetch the code before the Intermediary Repository is deleted; it carries the deletion date. */
	static final String DOWNLOAD_TODO = "repo.download_before_deletion";

	/** FR-38, D10: the Job ended without the Customer confirming they have the code (Story 23.10b). */
	static final String UNCONFIRMED = "repo.code_receipt_unconfirmed";

	/** FR-21: Administrators hear of a revocation still retrying this long after its trigger. */
	static final Duration DELAY = Duration.ofMinutes(15);

	/** FR-21: the platform repositories go this long after the Job ends. */
	static final Duration KEEP = Duration.ofDays(30);

	/** FR-21, SG-26: how long before the deletion date each download reminder goes out (AD-7). */
	static final List<Duration> REMINDERS = List.of(Duration.ofDays(7), Duration.ofDays(1));

	/** What J9 calls the way a Code Job's code reached the Customer, in the transition's facts. */
	private static final String FINISH = "finish";

	private static final DateTimeFormatter DAY_MONTH = DateTimeFormatter.ofPattern("dd/MM");

	private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

	private static final Set<String> ENDED = Set.of("CLOSED", "CANCELLED");

	private final JdbcClient jdbc;

	private final JobGrants grants;

	private final RepositoryDeletions deletions;

	/** Looked up on use: what is still only in the Intermediary Repository decides the Customer's fetching duty. */
	private final ObjectProvider<CodeReceipts> receipts;

	/** Looked up on use: the team's last read-back on a Closing Job queues its Final Merge check (Story 24.5b). */
	private final ObjectProvider<FinalMerges> merges;

	private final JobBusy busy;

	private final ExternalOperations operations;

	private final Deadlines deadlines;

	private final Notifications notifications;

	private final Todos todos;

	private final Administrators administrators;

	private final AuditLog auditLog;

	private final ProcessedEvents processedEvents;

	private final Clock clock;

	/** Looked up on use: "Xem mã trên GitHub" goes off with a lock, and a read-back may grant anew (Story 26.6). */
	private final ObjectProvider<IntermediaryReads> reads;

	Revocations(JdbcClient jdbc, JobGrants grants, RepositoryDeletions deletions, ObjectProvider<CodeReceipts> receipts,
			ObjectProvider<FinalMerges> merges, JobBusy busy, ExternalOperations operations, Deadlines deadlines,
			Notifications notifications, Todos todos, Administrators administrators, AuditLog auditLog,
			ProcessedEvents processedEvents, Clock clock, ObjectProvider<IntermediaryReads> reads) {
		this.reads = reads;
		this.jdbc = jdbc;
		this.grants = grants;
		this.deletions = deletions;
		this.receipts = receipts;
		this.merges = merges;
		this.busy = busy;
		this.operations = operations;
		this.deadlines = deadlines;
		this.notifications = notifications;
		this.todos = todos;
		this.administrators = administrators;
		this.auditLog = auditLog;
		this.processedEvents = processedEvents;
		this.clock = clock;
	}

	@ApplicationModuleListener
	void onJobTransitioned(JobTransitioned event) {
		transitioned(event);
	}

	/** What the transition listener does, in the caller's transaction. Replay-safe. */
	@Transactional
	void transitioned(JobTransitioned event) {
		boolean revoke = "J8".equals(event.transition()) || "J10".equals(event.transition());
		boolean ended = ENDED.contains(event.to());
		if ((!revoke && !ended)
				|| !this.processedEvents.markProcessed("repo.Revocations.onJobTransitioned", event.eventId())) {
			return;
		}
		if (revoke) {
			// R17: the team loses every access; the Customer keeps reading the Intermediary until it is deleted (R5).
			this.grants.ofJob(event.jobId()).stream().filter(Grant::team).forEach(this::revoke);
		}
		if (ended && !this.deletions.pending(event.jobId()).isEmpty()) {
			Instant deleteAt = this.clock.instant().plus(KEEP);
			this.deadlines.schedule(new DeadlineRequest(RepositoryDeletion.KEY, event.jobId(), "0", event.jobId(),
					deleteAt));
			fetchBeforeDeletion(event, deleteAt);
		}
	}

	/**
	 * FR-21, FR-38, D10 (Story 23.10b): the Job ended with its handover work still only in the Intermediary
	 * Repository, so the Customer is asked to fetch it before {@code deleteAt} -- the to-do naming that date, and a
	 * reminder at each lead time still in the future. A Job the closing choice's deadline ended
	 * ({@code finish=UNCONFIRMED}) also hears that it ended without their confirmation; a Job Cancelled at J10 never
	 * had a choice to miss, so it gets the duty without that notice. The date is exact only here, on the line that
	 * schedules the deletion itself.
	 */
	private void fetchBeforeDeletion(JobTransitioned event, Instant deleteAt) {
		BusyJob job = this.busy.job(event.jobId()).orElse(null);
		if (job == null || !this.receipts.getObject().unfetched(event.jobId())) {
			return;
		}
		String date = DAY_MONTH.format(deleteAt.atZone(VIETNAM));
		String link = FinalMergeAuthorizations.link(job.jobId());
		this.todos.open(new TodoRequest(DOWNLOAD_TODO, job.customerId(), Audience.CUSTOMER, job.jobId(),
				Map.of("job", job.title(), "date", date), link, deleteAt, job.jobId()));
		for (Duration before : REMINDERS) {
			Instant remindAt = deleteAt.minus(before);
			if (remindAt.isAfter(this.clock.instant())) {
				this.deadlines.schedule(new DeadlineRequest(DownloadReminder.KEY, job.jobId(),
						String.valueOf(before.toDays()), job.jobId(), remindAt));
			}
		}
		if ("UNCONFIRMED".equals(event.facts().get(FINISH))) {
			this.notifications.send(new NotificationRequest(UNCONFIRMED, key(job.jobId() + ":unconfirmed"),
					List.of(new Recipient(job.customerId(), Audience.CUSTOMER)),
					Map.of("job", job.title(), "date", date), link, job.jobId(), null));
		}
	}

	@ApplicationModuleListener
	void onAccountLocked(AccountLocked event) {
		locked(event);
	}

	/**
	 * A locked person's grants end on every Job (AD-19), and a Customer's "Xem mã trên GitHub" goes off with their read
	 * (R84, Story 26.6): unlocking restores nothing. Replay-safe.
	 */
	@Transactional
	void locked(AccountLocked event) {
		if (!this.processedEvents.markProcessed("repo.Revocations.onAccountLocked", event.eventId())) {
			return;
		}
		// The switches first: their rows are locked before any Customer grant row, as the command locks them.
		this.reads.getObject().locked(event.accountId());
		this.jdbc.sql("""
				SELECT id FROM repo.job_grant WHERE account_id = :account AND status NOT IN ('REVOKING', 'REVOKED', 'LAPSED')
				""")
			.param("account", event.accountId())
			.query(UUID.class)
			.list()
			.forEach(grantId -> this.grants.find(grantId).ifPresent(this::revoke));
	}

	/**
	 * "Xem mã trên GitHub" turned off (R84, Story 26.6): the Customer's live read ends as any revocation does, removed and
	 * read back, and nobody is told.
	 */
	void revokeRead(Grant grant) {
		revoke(grant);
	}

	@ApplicationModuleListener
	void onCrewMemberRemoved(CrewMemberRemoved event) {
		removed(event);
	}

	/**
	 * A member left the Job (FR-82), or a lock counted as leaving: their grant ends. Replay-safe, and a grant the lock's own
	 * listener already revoked changes nothing.
	 */
	@Transactional
	void removed(CrewMemberRemoved event) {
		if (!this.processedEvents.markProcessed("repo.Revocations.onCrewMemberRemoved", event.eventId())) {
			return;
		}
		this.grants.ofJob(event.jobId())
			.stream()
			.filter(grant -> grant.team() && grant.accountId().equals(event.studentId()))
			.forEach(this::revoke);
	}

	/**
	 * The account is being erased (AD-24, FR-59): before {@code repo}'s erasure deletes its rows, every live read the
	 * Customer holds on an Intermediary Repository is revoked on GitHub and read back. The operation keeps no name: its
	 * payload holds the grant, the Job, and the repository, never the person, and an Intermediary Repository's only
	 * grantee is its Customer, so it removes every collaborator and invitation there and reads it back empty (FR-19).
	 * Nothing is told to the person. As for any revocation, Administrators hear if it is still not done 15 minutes later:
	 * that Deadline names the grant and reads the operation, since no grant row is left to read.
	 */
	@Transactional
	void erased(UUID accountId) {
		List<UUID> live = this.jdbc.sql("""
				SELECT id FROM repo.job_grant WHERE account_id = :account AND role = 'CUSTOMER' AND status NOT IN ('REVOKED', 'LAPSED')
				""").param("account", accountId).query(UUID.class).list();
		for (UUID grantId : live) {
			Grant grant = this.grants.find(grantId).orElse(null);
			if (grant == null) {
				continue;
			}
			audit("repo.grant_revoking", grant);
			this.todos.close(grant.acceptTodo(), grant.accountId(), grant.id());
			Map<String, Object> payload = Map.of("grantId", grant.id().toString(), "jobId", grant.jobId().toString(),
					"repositoryId", grant.repositoryId(), "repositoryName", grant.repositoryName());
			this.operations.request(new OperationRequest(REVOKE, erasedCause(grant.id()), payload, null, null, 0));
			this.deadlines.schedule(new DeadlineRequest(RevocationDelay.KEY, grant.id(), RevocationDelay.ERASED,
					grant.jobId(), this.clock.instant().plus(DELAY)));
		}
	}

	/** The causing record of an erased Customer's revocation, which keys its operation. */
	static UUID erasedCause(UUID grantId) {
		return key(grantId + ":erased");
	}

	/** Whether an erased Customer's revocation of {@code grantId} read back as gone. */
	boolean erasedRevocationDone(UUID grantId) {
		return this.operations.find(REVOKE + ":" + erasedCause(grantId))
			.map(ticket -> ticket.status() == OperationStatus.SUCCEEDED)
			.orElse(true);
	}

	/**
	 * An erased Customer's read on the Intermediary Repository read back as gone: audited by the grant and the Job, whose
	 * {@code repo.grant_revoking} entry names the account.
	 */
	@Transactional
	void erasedRevoked(UUID grantId, UUID jobId) {
		this.auditLog.record(AuditEntry.of(AuditActor.system(), "repo.grant_revoked", AuditObject.of("repo.job_grant", grantId))
			.forJob(jobId));
	}

	/**
	 * An erased Customer's revocation still not read back 15 minutes after the erasure: every Administrator hears, once,
	 * as for any delayed revocation; the person is named by no login, since their account is erased.
	 */
	@Transactional
	void erasureDelayed(UUID grantId, UUID jobId) {
		this.auditLog.record(AuditEntry.of(AuditActor.system(), "repo.revocation_delayed",
				AuditObject.of("repo.job_grant", grantId)).forJob(jobId));
		List<Recipient> admins = this.administrators.activeIds().stream().map(id -> new Recipient(id, Audience.ADMIN)).toList();
		if (!admins.isEmpty()) {
			this.notifications.send(new NotificationRequest(DELAYED, key(grantId + ":erased:delayed"), admins,
					Map.of("login", ERASED_LOGIN, "job", title(jobId)), "/quan-tri", null, null));
		}
	}

	/** What a delayed revocation's alert names in place of an erased Customer's GitHub login. */
	static final String ERASED_LOGIN = "khach-hang-da-xoa-tai-khoan";

	/** The grant ends: {@code REVOKING} at once, its invitation to-do closed, the operation, and the alert. */
	private void revoke(Grant grant) {
		int updated = this.jdbc.sql("""
				UPDATE repo.job_grant SET status = 'REVOKING' WHERE id = :id AND status NOT IN ('REVOKING', 'REVOKED', 'LAPSED')
				""").param("id", grant.id()).update();
		if (updated == 0) {
			return;
		}
		audit("repo.grant_revoking", grant);
		this.todos.close(grant.acceptTodo(), grant.accountId(), grant.id());
		this.operations.request(new OperationRequest(REVOKE, key(grant.id() + ":revoke"),
				Map.of("grantId", grant.id().toString()), null, null, 0));
		this.deadlines.schedule(new DeadlineRequest(RevocationDelay.KEY, grant.id(), "0", grant.jobId(),
				this.clock.instant().plus(DELAY)));
	}

	/**
	 * Read back as gone: {@code REVOKED}, audited per person and repository, and the person hears; the Customer, whose
	 * read a lock or their own "Xem mã trên GitHub" revokes this way, is not told (no {@value #REVOKED}: that text is about
	 * the Working Repository), and is granted anew if the switch is on again by now (Story 26.6).
	 * A team grant's read-back may be the last one a Closing Job's Final Merge check waits on, which it then queues in
	 * this same transaction (Story 24.5b).
	 */
	@Transactional
	void revoked(Grant grant) {
		if (grant.customer()) {
			// Story 26.6: the switch's row before the Customer's grant row, the order the command takes them in.
			this.reads.getObject().lockFor(grant.jobId());
		}
		int updated = this.jdbc.sql("""
				UPDATE repo.job_grant SET status = 'REVOKED', revoked_at = :now WHERE id = :id AND status = 'REVOKING'
				""").param("now", Timestamp.from(this.clock.instant())).param("id", grant.id()).update();
		if (updated == 0) {
			return;
		}
		audit("repo.grant_revoked", grant);
		if (grant.customer()) {
			// Story 26.6: the Customer turned "Xem mã trên GitHub" on again before GitHub confirmed this revocation.
			this.reads.getObject().revoked(grant.jobId());
			return;
		}
		this.merges.getObject().teamRevoked(grant.jobId());
		Audience audience = "MENTOR".equals(grant.role()) ? Audience.MENTOR : Audience.CREW_EVER_ACTIVE;
		this.notifications.send(new NotificationRequest(REVOKED, key(grant.id() + ":revoked"),
				List.of(new Recipient(grant.accountId(), audience)), Map.of("job", title(grant.jobId())),
				"/cong-viec/" + grant.jobId(), grant.jobId(), null));
	}

	/** Still {@code REVOKING} 15 minutes after its trigger: every Administrator hears, once. */
	@Transactional
	void delayed(Grant grant) {
		audit("repo.revocation_delayed", grant);
		List<Recipient> admins = this.administrators.activeIds().stream().map(id -> new Recipient(id, Audience.ADMIN)).toList();
		if (!admins.isEmpty()) {
			this.notifications.send(new NotificationRequest(DELAYED, key(grant.id() + ":delayed"), admins,
					Map.of("login", grant.login(), "job", title(grant.jobId())), "/quan-tri", null, null));
		}
	}

	private String title(UUID jobId) {
		return this.busy.job(jobId).map(BusyJob::title).orElse("");
	}

	private void audit(String action, Grant grant) {
		this.auditLog.record(AuditEntry.of(AuditActor.system(), action, AuditObject.of("repo.job_grant", grant.id()),
				AuditObject.of("identity.account", grant.accountId())).forJob(grant.jobId()));
	}

	private static UUID key(String text) {
		return UUID.nameUUIDFromBytes(text.getBytes(StandardCharsets.UTF_8));
	}

}
