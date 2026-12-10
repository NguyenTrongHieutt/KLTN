package vn.vibefix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import vn.vibefix.authz.JobContent;
import vn.vibefix.identity.internal.AdministratorTestSupport;
import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.job.JobRole;
import vn.vibefix.job.JobRoles;
import vn.vibefix.job.MentorWork;
import vn.vibefix.job.MilestoneSplitFinalized;
import vn.vibefix.job.MilestoneSplitFinalized.Finality;
import vn.vibefix.job.MilestoneSplits;
import vn.vibefix.shared.ErasureBlocker;
import vn.vibefix.shared.ErasureOutcome;
import vn.vibefix.shared.PersonalData;
import vn.vibefix.shared.PersonalDataParticipant;
import vn.vibefix.shared.PersonalDataSection;
import vn.vibefix.support.HeldCrewJob;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.PostgresTestDatabase;

/**
 * AD-24, SG-37: every table that can hold personal data has a {@link PersonalDataParticipant}. A
 * table qualifies when a column names a person ({@link #PERSONAL_COLUMN}: an account ID under any of
 * the role names, a GitHub user ID, an email address, a session principal), or when it is one of the
 * side stores whose payloads name accounts: the event publication registry, the session tables, and
 * every table of {@code operations}. {@code audit} is exempt, because it holds internal IDs only.
 * <p>
 * It also proves what is kept (AD-24, A-01, Story 22.1): the ledger is kept, only the split tables, the Payment Orders
 * and the refunds are anonymized, and a Product deletion, an erasure or the retention run with an open split leaves its
 * evidence in {@code chat}, {@code work} and {@code delivery}, each with its deferral, and a bare Job row nobody sees,
 * until the Job's last split is final.
 */
class PersonalDataCoverageIT extends IntegrationTest {

	static final Set<String> EXEMPT_SCHEMAS = Set.of("audit");

	static final Set<String> SIDE_STORES = Set.of("platform.event_publication", "platform.event_publication_archive",
			"platform.spring_session", "platform.spring_session_attributes");

	static final String SIDE_STORE_SCHEMA = "operations";

	/** Column names that identify a person. */
	static final Pattern PERSONAL_COLUMN = Pattern.compile(
			"(?:.*_)?(?:account|customer|mentor|student|admin|administrator|author|raiser|subject|user|github_user)_id"
					+ "|(?:.*_)?email|principal_name");

	@Autowired
	private ApplicationContext context;

	@Autowired
	private PersonalData personalData;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private TransactionTemplate transactions;

	@Autowired
	private ApplicationEventPublisher events;

	@Autowired
	private MilestoneSplits splits;

	@Autowired
	private JobRoles roles;

	@Autowired
	private MentorWork mentorWork;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Test
	void everyTableWithPersonalDataHasAParticipant() throws Exception {
		Set<String> tables = tablesHoldingPersonalData();
		Set<String> covered = new HashSet<>();
		this.context.getBeansOfType(PersonalDataParticipant.class).values().forEach(p -> covered.addAll(p.tables()));

		assertThat(tables).as("the event publication registry is checked").contains("platform.event_publication");
		assertThat(violations(tables, covered, allTables())).isEmpty();
	}

	@Test
	void theCheckFindsATableWithoutAParticipantAndAParticipantOfNoTable() {
		assertThat(violations(Set.of("identity.account", "platform.event_publication"),
				Set.of("platform.event_publication", "team.gone"),
				Set.of("identity.account", "platform.event_publication")))
			.containsExactly("identity.account holds account IDs but no PersonalDataParticipant covers it",
					"a PersonalDataParticipant covers team.gone, which does not exist");
	}

	@Test
	void personalColumnsAreRecognizedByName() {
		for (String column : List.of("account_id", "student_account_id", "member_account_id", "mentor_id", "customer_id",
				"raiser_id", "author_id", "github_user_id", "assignee_github_user_id", "email", "school_email",
				"principal_name")) {
			assertThat(PERSONAL_COLUMN.matcher(column).matches()).as(column).isTrue();
		}
		for (String column : List.of("id", "job_id", "product_id", "listener_id", "event_id", "publication_id",
				"emails_sent", "correlation_id")) {
			assertThat(PERSONAL_COLUMN.matcher(column).matches()).as(column).isFalse();
		}
	}

	@Test
	void theSplitTablesAreCoveredAndTheRuntimeRoleCannotDeleteFromThem() throws Exception {
		Set<String> covered = new HashSet<>();
		this.context.getBeansOfType(PersonalDataParticipant.class).values().forEach(p -> covered.addAll(p.tables()));
		for (String table : List.of("job.milestone_split", "job.milestone_split_party", "job.milestone_split_version",
				"job.milestone_split_share")) {
			assertThat(covered).contains(table);
			assertThat(query("SELECT has_table_privilege('%s', '%s', 'DELETE')".formatted(PostgresTestDatabase.APP, table)))
				.as("%s is never deleted", table)
				.containsExactly("f");
		}
	}

	/** Story 22.3 (AD-24, A-01): a Split Resolution and its statements are never deleted. */
	@Test
	void theSplitResolutionTablesAreCoveredAndTheRuntimeRoleCannotDeleteFromThem() throws Exception {
		Set<String> covered = new HashSet<>();
		this.context.getBeansOfType(PersonalDataParticipant.class).values().forEach(p -> covered.addAll(p.tables()));
		for (String table : List.of("dispute.split_resolution", "dispute.split_resolution_statement")) {
			assertThat(covered).contains(table);
			assertThat(query("SELECT has_table_privilege('%s', '%s', 'DELETE')".formatted(PostgresTestDatabase.APP, table)))
				.as("%s is never deleted", table)
				.containsExactly("f");
		}
	}

	@Test
	void theRuntimeRoleCannotDeleteTheRecordsUnderLegalRetention() throws Exception {
		for (String table : List.of("payment.ledger_entry", "payment.ledger_account", "payment.payment_order", "payment.refund")) {
			assertThat(query("SELECT has_table_privilege('%s', '%s', 'DELETE')".formatted(PostgresTestDatabase.APP, table)))
				.as("%s is never deleted", table)
				.containsExactly("f");
		}
	}

	@Test
	void aProductDeletionWithAnOpenSplitKeepsItsEvidenceAndItsMoneyAndFinishesWhenTheSplitIsFinal() throws Exception {
		HeldCrewJob world = closedJob();
		UUID split = world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy());
		Evidence evidence = evidence(world);
		wordsOnTheJob();
		confirmedRefund(world, 250_000);
		long ledger = count("SELECT count(*) FROM payment.ledger_entry");
		String order = text("SELECT id::text FROM payment.payment_order");
		this.mvc.perform(get("/api/v1/payments/history").with(as(world.lan(), Role.CUSTOMER)))
			.andExpect(jsonPath("$.refundedVnd").value(250_000));

		this.transactions.executeWithoutResult(status -> this.personalData.deleteProduct(world.product()));

		// She sees the Product deleted at once, and nobody else sees the Job.
		assertThat(this.roles.roleOf(world.job(), world.lan())).isEqualTo(JobRole.NONE);
		assertThat(this.roles.roleOf(world.job(), world.hung())).isEqualTo(JobRole.NONE);
		this.mvc.perform(get("/api/v1/jobs/" + world.job()).with(as(world.lan(), Role.CUSTOMER))).andExpect(status().isNotFound());
		this.mvc.perform(get("/api/v1/jobs/" + world.job() + "/funding").with(as(world.lan(), Role.CUSTOMER)))
			.andExpect(status().isNotFound());
		this.mvc.perform(get("/api/v1/payment-orders/" + order).with(as(world.lan(), Role.CUSTOMER))).andExpect(status().isNotFound());
		this.mvc.perform(get("/api/v1/payments/history").with(as(world.lan(), Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.jobs").isEmpty())
			.andExpect(jsonPath("$.releasedVnd").value(0))
			.andExpect(jsonPath("$.refundedVnd").value(0));
		assertThat(count("SELECT count(*) FROM notification.notification WHERE account_id = '" + world.lan() + "'")).isZero();

		// A bare row, the split, and the money stay.
		assertThat(text("SELECT title || ':' || (product_deleted_at IS NOT NULL)"
				+ " || ':' || (problem IS NULL AND expected IS NULL AND app_users IS NULL AND done_check IS NULL)"
				+ " || ':' || (budget IS NULL AND deadline IS NULL)"
				+ " || ':' || (cardinality(job_types) = 0 AND cardinality(skill_ids) = 0 AND cardinality(skill_names) = 0)"
				+ " || ':' || (NOT recruiting AND recruiting_since IS NULL AND open_slots = 0 AND recruit_note IS NULL)"
				+ " || ':' || (cardinality(recruit_skill_ids) = 0 AND cardinality(recruit_skill_names) = 0)"
				+ " || ':' || (hidden_at IS NULL AND hidden_reason IS NULL) FROM job.job"))
			.isEqualTo("Sửa lỗi đặt bàn:true:true:true:true:true:true:true");
		assertThat(count("SELECT count(*) FROM job.milestone")).isZero();
		assertThat(count("SELECT count(*) FROM job.crew_row")).isZero();
		assertThat(count("SELECT count(*) FROM job.milestone_split_party WHERE split_id = '" + split + "'")).isEqualTo(2);
		assertThat(count("SELECT count(*) FROM payment.ledger_entry")).isEqualTo(ledger);
		assertThat(count("SELECT count(*) FROM payment.ledger_account")).isOne();
		assertThat(count("SELECT count(*) FROM payment.payment_order")).isOne();

		// The evidence stays, each module's deferral says what waits, and the rest of what they hold has gone.
		assertThat(this.splits.hasOpenSplit(world.job())).isTrue();
		assertDeferred(world, "DELETE");
		assertThat(this.jdbc.sql("SELECT kind FROM chat.chat").query(String.class).list()).containsExactly("CREW");
		assertThat(count("SELECT count(*) FROM chat.message")).isOne();
		assertThat(count("SELECT count(*) FROM delivery.handover")).isOne();
		assertThat(count("SELECT author_github_id FROM delivery.handover_commit")).isEqualTo(4242);
		assertFilesWhileDeferred(evidence);
		assertWhatTheHandoversSaidWaits();

		// The split becomes final: the pool is paid out, and what waited goes, the bare row last.
		finish(world, split, Map.of(world.hung(), 20, world.vy(), 80));

		assertThat(count("SELECT count(*) FROM job.job")).isZero();
		assertNoDeferrals();
		assertThat(count("SELECT count(*) FROM chat.chat")).isZero();
		assertThat(count("SELECT count(*) FROM chat.message")).isZero();
		assertThat(count("SELECT count(*) FROM delivery.handover")).isZero();
		assertThat(count("SELECT count(*) FROM delivery.handover_commit")).isZero();
		assertThat(count("SELECT count(*) FROM job.milestone_split_party WHERE split_id = '" + split + "'")).isEqualTo(2);
		assertThat(count("SELECT count(*) FROM job.milestone_split_version")).isOne();
		assertThat(this.jdbc.sql("SELECT amount_vnd FROM payment.ledger_entry WHERE entry_type = 'RELEASE' ORDER BY amount_vnd")
			.query(Long.class).list()).containsExactly(HeldCrewJob.PRICE * 20 / 100, HeldCrewJob.PRICE * 80 / 100);
		assertFilesFinished(evidence);
		assertWhatTheHandoversSaidIsGone();
		this.mvc.perform(get("/api/v1/balance").with(as(world.vy(), Role.STUDENT)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.balanceVnd").value(HeldCrewJob.PRICE * 80 / 100))
			.andExpect(jsonPath("$.lines[0].number").value(1));
		// The Job's title is gone for good; its split still says the Milestone's number and who its Mentor was.
		this.mvc.perform(get("/api/v1/balance").with(as(world.hung(), Role.MENTOR)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.lines[0].jobTitle").value(""))
			.andExpect(jsonPath("$.lines[0].milestoneTitle").value(""))
			.andExpect(jsonPath("$.lines[0].number").value(1))
			.andExpect(jsonPath("$.lines[0].crew[0].amountVnd").value(HeldCrewJob.PRICE * 80 / 100))
			.andExpect(jsonPath("$.sentToCrewVnd").value(HeldCrewJob.PRICE * 80 / 100));
	}

	/** A bare row is in no list and no count, whoever asks, and it is not the Mentor's history (AD-20, AD-24). */
	@Test
	void aBareRowIsInNoListAndNoCount() throws Exception {
		HeldCrewJob world = closedJob();
		world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy());
		UUID administrator = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương").accountId();
		RequestPostProcessor admin = as(administrator, Role.ADMINISTRATOR);
		String closed = "$.groups[?(@.group == 'jobsByState')].counts[?(@.key == 'CLOSED')].value";
		assertThat(jobLists(world, admin)).allSatisfy(body -> assertThat(body).contains(world.job().toString()));
		this.mvc.perform(get("/api/v1/admin/jobs/" + world.job()).with(admin)).andExpect(status().isOk());
		this.mvc.perform(get("/api/v1/admin/statistics").with(admin)).andExpect(jsonPath(closed).value(1));
		assertThat(this.mentorWork.workHistory(List.of(world.hung())).get(world.hung())).containsEntry("ASSESSMENT", 1);
		assertThat(this.mentorWork.experiencedIn(List.of("ASSESSMENT"))).contains(world.hung());

		this.transactions.executeWithoutResult(status -> this.personalData.deleteProduct(world.product()));
		// With its types back, only the bare row's own filter keeps it out of the history.
		this.jdbc.sql("UPDATE job.job SET job_types = ARRAY['ASSESSMENT']").update();

		assertThat(jobLists(world, admin)).allSatisfy(body -> assertThat(body).doesNotContain(world.job().toString()));
		this.mvc.perform(get("/api/v1/admin/jobs/" + world.job()).with(admin)).andExpect(status().isNotFound());
		this.mvc.perform(get("/api/v1/admin/statistics").with(admin)).andExpect(jsonPath(closed).isEmpty());
		assertThat(this.mentorWork.workHistory(List.of(world.hung())).getOrDefault(world.hung(), Map.of())).isEmpty();
		assertThat(this.mentorWork.experiencedIn(List.of("ASSESSMENT"))).doesNotContain(world.hung());
	}

	private List<String> jobLists(HeldCrewJob world, RequestPostProcessor admin) throws Exception {
		List<String> bodies = new ArrayList<>();
		for (var list : Map.of("/api/v1/jobs", as(world.lan(), Role.CUSTOMER), "/api/v1/my-jobs", as(world.hung(), Role.MENTOR),
				"/api/v1/mentor/jobs", as(world.hung(), Role.MENTOR), "/api/v1/admin/jobs", admin).entrySet()) {
			bodies.add(this.mvc.perform(get(list.getKey()).with(list.getValue()))
				.andExpect(status().isOk())
				.andReturn()
				.getResponse()
				.getContentAsString());
		}
		bodies.add(this.mvc.perform(get("/api/v1/my-jobs").with(as(world.lan(), Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString());
		return bodies;
	}

	/** The words on a bare row go, and the Mentor's export stops naming its Crew recruitment (AD-24). */
	@Test
	void aBareRowLeavesTheMentorsExport() {
		HeldCrewJob world = closedJob();
		world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy());
		wordsOnTheJob();
		assertThat(jobExport(world.hung())).contains("crewRecruitments");

		this.transactions.executeWithoutResult(status -> this.personalData.deleteProduct(world.product()));
		assertThat(jobExport(world.hung())).doesNotContain("crewRecruitments");

		// However a note came to be on the bare row, the filter keeps it out.
		this.jdbc.sql("UPDATE job.job SET recruit_note = 'Còn sót'").update();
		assertThat(jobExport(world.hung())).doesNotContain("crewRecruitments").doesNotContain("Còn sót");
	}

	@Test
	void aProductDeletionWithNoOpenSplitDeletesAtOnceButKeepsTheMoneyAndTheFinalSplit() {
		HeldCrewJob world = closedJob();
		UUID split = world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy());
		evidence(world);
		finalizeRows(split, Map.of(world.hung(), 20, world.vy(), 80));
		long ledger = count("SELECT count(*) FROM payment.ledger_entry");

		this.transactions.executeWithoutResult(status -> this.personalData.deleteProduct(world.product()));

		assertThat(count("SELECT count(*) FROM job.job")).isZero();
		assertNoDeferrals();
		assertThat(count("SELECT count(*) FROM chat.chat")).isZero();
		assertThat(count("SELECT count(*) FROM delivery.handover")).isZero();
		assertWhatTheHandoversSaidIsGone();
		assertThat(count("SELECT count(*) FROM job.milestone_split")).isOne();
		assertThat(count("SELECT count(*) FROM payment.ledger_entry")).isEqualTo(ledger);
	}

	@Test
	void theRetentionRunWithNoOpenSplitRetiresAtOnceAndKeepsTheHandovers() {
		HeldCrewJob world = closedJob();
		UUID split = world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy());
		Evidence evidence = evidence(world);
		finalizeRows(split, Map.of(world.hung(), 20, world.vy(), 80));

		this.transactions.executeWithoutResult(status -> this.personalData.retireJobData(world.product()));

		assertNoDeferrals();
		assertThat(count("SELECT count(*) FROM chat.chat")).isZero();
		assertThat(count("SELECT count(*) FROM delivery.handover_commit")).isZero();
		assertThat(count("SELECT count(*) FROM delivery.handover")).isOne();
		assertFilesFinished(evidence);
		assertWhatTheHandoversSaidIsGone();
	}

	@Test
	void theRetentionRunWithAnOpenSplitKeepsItsEvidenceAndFinishesWhenTheSplitIsFinal() {
		HeldCrewJob world = closedJob();
		UUID split = world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy());
		Evidence evidence = evidence(world);

		this.transactions.executeWithoutResult(status -> this.personalData.retireJobData(world.product()));

		assertThat(text("SELECT state || ':' || (product_deleted_at IS NULL) FROM job.job")).isEqualTo("CLOSED:true");
		assertDeferred(world, "RETIRE");
		assertThat(this.jdbc.sql("SELECT kind FROM chat.chat").query(String.class).list()).containsExactly("CREW");
		assertThat(count("SELECT count(*) FROM delivery.handover_commit")).isOne();
		assertFilesWhileDeferred(evidence);
		assertWhatTheHandoversSaidWaits();

		finish(world, split, Map.of(world.hung(), 20, world.vy(), 80));

		assertFilesFinished(evidence);
		assertWhatTheHandoversSaidIsGone();
		assertNoDeferrals();
		assertThat(count("SELECT count(*) FROM chat.chat")).isZero();
		assertThat(count("SELECT count(*) FROM delivery.handover_commit")).isZero();
		assertThat(count("SELECT count(*) FROM delivery.handover")).as("a retirement leaves each handover row").isOne();
		assertThat(count("SELECT count(*) FROM job.job")).as("the Product stays, and so does its Job").isOne();
	}

	@Test
	void aDeletionAfterARetirementOutranksItWhileTheSplitIsOpen() {
		HeldCrewJob world = closedJob();
		UUID split = world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy());
		evidence(world);

		this.transactions.executeWithoutResult(status -> this.personalData.retireJobData(world.product()));
		this.transactions.executeWithoutResult(status -> this.personalData.deleteProduct(world.product()));
		assertDeferred(world, "DELETE");

		finish(world, split, Map.of(world.hung(), 20, world.vy(), 80));
		assertThat(count("SELECT count(*) FROM delivery.handover")).isZero();
	}

	@Test
	void aLaterSplitOfTheJobKeepsTheEvidenceUntilItToIsFinal() {
		HeldCrewJob world = closedJob();
		UUID first = world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy());
		UUID secondMilestone = UUID.randomUUID();
		UUID second = world.split(this.jdbc, this.clock.instant(), secondMilestone, world.vy());
		evidence(world);
		this.transactions.executeWithoutResult(status -> this.personalData.deleteProduct(world.product()));

		finalizeRows(first, Map.of(world.hung(), 20, world.vy(), 80));
		publish(world, first, world.milestone(), Map.of(world.hung(), 20, world.vy(), 80));
		awaitListeners();
		assertDeferred(world, "DELETE");
		assertThat(count("SELECT count(*) FROM job.job")).as("the second split is open").isOne();
		assertThat(count("SELECT count(*) FROM chat.chat")).isOne();

		finalizeRows(second, Map.of(world.hung(), 20, world.vy(), 80));
		publish(world, second, secondMilestone, Map.of(world.hung(), 20, world.vy(), 80));
		awaitListeners();
		assertNoDeferrals();
		assertThat(count("SELECT count(*) FROM job.job")).isZero();
		assertThat(count("SELECT count(*) FROM chat.chat")).isZero();
	}

	/** Under way, a finalization holds the Job row: the read waits for it and then sees it final (AD-4). */
	@Test
	void aFinalizationUnderWayIsWaitedForAndSeenSoItCannotSlipPastADeferral() throws Exception {
		HeldCrewJob world = closedJob();
		UUID split = world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy());
		AtomicReference<CompletableFuture<Set<UUID>>> read = new AtomicReference<>();

		this.transactions.executeWithoutResult(status -> {
			this.jdbc.sql("SELECT id FROM job.job WHERE id = :id FOR UPDATE").param("id", world.job()).query(UUID.class).single();
			finalizeRows(split, Map.of(world.hung(), 20, world.vy(), 80));
			read.set(CompletableFuture.supplyAsync(() -> this.splits.openSplitJobs(world.product())));
			await().during(Duration.ofMillis(500)).atMost(Duration.ofSeconds(5)).until(() -> !read.get().isDone());
		});

		assertThat(read.get().get(15, TimeUnit.SECONDS)).isEmpty();
	}

	/** The guarantee's second half: while a deferral is uncommitted, a finalization cannot take the Job row. */
	@Test
	void whileAReadOfOpenSplitsIsUncommittedAFinalizationCannotLockTheJobRow() {
		HeldCrewJob world = closedJob();
		world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy());

		this.transactions.executeWithoutResult(status -> {
			assertThat(this.splits.openSplitJobs(world.product())).containsExactly(world.job());
			CompletableFuture<UUID> finalization = CompletableFuture
				.supplyAsync(() -> this.jdbc.sql("SELECT id FROM job.job WHERE id = :id FOR UPDATE NOWAIT").param("id", world.job()).query(UUID.class).single());
			assertThatThrownBy(() -> finalization.get(15, TimeUnit.SECONDS)).hasStackTraceContaining("could not obtain lock");
		});
	}

	@Test
	void anAccountWaitsOnAnOpenSplitItIsAPartyOfAndOnceAJob() {
		HeldCrewJob world = closedJob();
		world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy());
		world.split(this.jdbc, this.clock.instant(), UUID.randomUUID(), world.vy());

		assertThat(this.personalData.erasureBlockers(world.vy())).extracting(ErasureBlocker::reason, ErasureBlocker::jobId)
			.containsExactly(org.assertj.core.groups.Tuple.tuple("SPLIT_PENDING", world.job()));
		assertThat(this.personalData.erasureBlockers(world.hung())).extracting(ErasureBlocker::reason).containsExactly("SPLIT_PENDING");
		assertThat(this.personalData.erasureBlockers(world.lan())).as("the Customer is no party").isEmpty();
		assertThat(erase(world.vy())).isInstanceOf(ErasureOutcome.Blocked.class);
		assertThat(jobExport(world.vy())).as("the membership the blocker cites, with no version yet")
			.contains("milestoneSplitParts")
			.contains("status=AWAITING_DRAFT")
			.contains("versionNo=null")
			.contains("percent=null");

		// After the Product goes, the split still waits: the blocker keeps the title and links to no page.
		this.transactions.executeWithoutResult(status -> this.personalData.deleteProduct(world.product()));
		assertThat(this.personalData.erasureBlockers(world.vy())).containsExactly(new ErasureBlocker("job", "SPLIT_PENDING", null, "Sửa lỗi đặt bàn"));
		assertThat(erase(world.vy())).isInstanceOf(ErasureOutcome.Blocked.class);
	}

	@Test
	void aMilestoneFundedExactlyWhenAMemberLeftWaitsForThem() {
		HeldCrewJob world = closedJob();
		this.jdbc.sql("UPDATE job.milestone SET state = 'FUNDED', accepted_at = NULL").update();
		this.jdbc.sql("UPDATE job.crew_row SET window_end = (SELECT funded_at FROM job.milestone) WHERE member_account_id = :vy")
			.param("vy", world.vy())
			.update();

		assertThat(this.personalData.erasureBlockers(world.vy())).extracting(ErasureBlocker::reason).containsExactly("MILESTONE_PENDING");
	}

	/** Another member's confirmation of the version multiplies no row and lends the exporter no date (Story 22.2). */
	@Test
	@SuppressWarnings("unchecked")
	void anExportHasOneRowPerVersionWithTheExportersOwnConfirmation() {
		HeldCrewJob world = closedJob();
		UUID split = world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy(), world.minh());
		finish(world, split, Map.of(world.hung(), 20, world.vy(), 40, world.minh(), 40));
		Instant vy = this.clock.instant().plus(Duration.ofHours(1));
		Instant minh = this.clock.instant().plus(Duration.ofHours(2));
		confirmed(split, world.vy(), vy);
		confirmed(split, world.minh(), minh);

		PersonalDataSection section = this.transactions.execute(status -> this.personalData.export(world.vy()))
			.stream()
			.filter(found -> "job".equals(found.module()))
			.findFirst()
			.orElseThrow();

		List<Map<String, Object>> parts = (List<Map<String, Object>>) section.data().get("milestoneSplitParts");
		assertThat(parts).hasSize(1);
		assertThat(parts.getFirst()).containsEntry("versionNo", 1).containsEntry("percent", 40)
			.containsEntry("confirmedAt", vy.toString());
	}

	private void confirmed(UUID split, UUID party, Instant at) {
		this.jdbc.sql("""
				INSERT INTO job.milestone_split_confirmation (split_id, version_no, party_id, confirmed_at)
				SELECT :split, 1, id, :at FROM job.milestone_split_party WHERE split_id = :split AND party_account_id = :party
				""").param("split", split).param("at", Timestamp.from(at)).param("party", party).update();
	}

	@Test
	void anErasureOfAPartyOfAFinalSplitAnonymizesThePersonAndKeepsEveryRow() {
		HeldCrewJob world = closedJob();
		UUID split = world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy());
		finish(world, split, Map.of(world.hung(), 20, world.vy(), 80));
		// The member's confirmation, which names the party row and no account (Story 22.2).
		this.jdbc.sql("""
				INSERT INTO job.milestone_split_confirmation (split_id, version_no, party_id, confirmed_at)
				SELECT :split, 1, id, now() FROM job.milestone_split_party WHERE split_id = :split AND party_account_id = :party
				""").param("split", split).param("party", world.vy()).update();
		long ledger = count("SELECT count(*) FROM payment.ledger_entry");

		PersonalDataSection section = this.transactions.execute(status -> this.personalData.export(world.vy()))
			.stream()
			.filter(found -> "job".equals(found.module()))
			.findFirst()
			.orElseThrow();
		assertThat(section.toString()).contains("milestoneSplitParts").contains("percent=80").doesNotContain("percent=20");
		assertThat(section.toString()).contains("confirmedAt=").doesNotContain("confirmedAt=null");

		assertThat(erase(world.vy())).isInstanceOf(ErasureOutcome.Erased.class);
		assertThat(erase(world.hung())).isInstanceOf(ErasureOutcome.Erased.class);

		assertThat(count("SELECT count(*) FROM job.milestone_split_party WHERE split_id = '" + split + "'")).isEqualTo(2);
		assertThat(count("SELECT count(*) FROM job.milestone_split_party WHERE party_account_id IS NOT NULL")).isZero();
		assertThat(count("SELECT count(*) FROM job.milestone_split WHERE mentor_account_id IS NOT NULL")).isZero();
		assertThat(count("SELECT count(*) FROM job.milestone_split_version WHERE author_account_id IS NOT NULL")).isZero();
		assertThat(count("SELECT count(*) FROM job.milestone_split_share")).isEqualTo(2);
		assertThat(count("SELECT count(*) FROM job.milestone_split_confirmation")).as("it stays, naming nobody now").isOne();
		assertThat(count("SELECT count(*) FROM payment.ledger_entry")).as("the RELEASE entries stay").isEqualTo(ledger);
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'RELEASE'")).isEqualTo(2);
	}

	@Test
	void anErasureOfACustomerKeepsTheMoneyWithoutThemAndAnOpenSplitsJobWithNobody() throws Exception {
		HeldCrewJob world = closedJob();
		UUID split = world.split(this.jdbc, this.clock.instant(), world.milestone(), world.vy());
		evidence(world);
		confirmedRefund(world, 250_000);
		long ledger = count("SELECT count(*) FROM payment.ledger_entry");
		String order = text("SELECT id::text FROM payment.payment_order");

		assertThat(erase(world.lan())).isInstanceOf(ErasureOutcome.Erased.class);

		assertThat(text("SELECT customer_account_id::text || ':' || (product_deleted_at IS NOT NULL) FROM job.job"))
			.isEqualTo(new UUID(0, 0) + ":true");
		assertThat(count("SELECT count(*) FROM payment.payment_order WHERE customer_account_id IS NULL")).isOne();
		assertThat(count("SELECT count(*) FROM payment.refund WHERE customer_account_id IS NULL")).isOne();
		assertThat(count("SELECT count(*) FROM payment.ledger_entry")).isEqualTo(ledger);
		this.mvc.perform(get("/api/v1/payment-orders/" + order).with(as(world.hung(), Role.MENTOR))).andExpect(status().isNotFound());
		assertDeferred(world, "DELETE");

		finish(world, split, Map.of(world.hung(), 20, world.vy(), 80));
		assertThat(count("SELECT count(*) FROM job.job")).isZero();
		assertNoDeferrals();
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'RELEASE'")).isEqualTo(2);
	}

	/**
	 * Story 23.8a: a handover submission is working state whose draft names the Mentor and the Customer, so an
	 * erasure of either deletes the row whole, and a Product deletion takes it with the copy it asked {@code repo}
	 * for, which hangs from the Job's Setup.
	 */
	@Test
	void anErasureAndAProductDeletionTakeAHandoverSubmissionAndItsCopy() {
		HeldCrewJob world = closedJob();
		submissionAndCopy(world, world.hung(), world.lan());
		submissionAndCopy(world, world.hung(), world.lan());

		assertThat(count("SELECT count(*) FROM delivery.handover_submission")).isEqualTo(2);
		assertThat(count("SELECT count(*) FROM repo.handover_copy")).isEqualTo(2);
		assertThat(erase(world.lan())).isInstanceOf(ErasureOutcome.Erased.class);
		assertThat(count("SELECT count(*) FROM delivery.handover_submission")).as("the Customer's go whole").isZero();

		submissionAndCopy(world, world.hung(), null);
		assertThat(erase(world.hung())).isInstanceOf(ErasureOutcome.Erased.class);
		assertThat(count("SELECT count(*) FROM delivery.handover_submission")).as("and so do the Mentor's").isZero();

		submissionAndCopy(world, null, null);
		this.transactions.executeWithoutResult(status -> this.personalData.deleteProduct(world.product()));

		assertThat(count("SELECT count(*) FROM delivery.handover_submission")).isZero();
		assertThat(count("SELECT count(*) FROM repo.handover_copy")).isZero();
	}

	/**
	 * Story 26.4 (AD-24, R92): a handover's files are their uploader's, as its images are. Erasing the Mentor deletes the
	 * file no handover took, row and bytes, and keeps the attached file's row without the person; {@code files} deletes
	 * the bytes of every upload of an erased account, so the report names it as no longer available.
	 */
	@Test
	void anErasureTakesTheMentorsWaitingFileAndKeepsTheAttachedOneWithoutThePerson() {
		HeldCrewJob world = closedJob();
		Evidence evidence = evidence(world);
		UUID waiting = storedFile(world.hung(), "ban-nhap.pdf");
		this.jdbc.sql("""
				INSERT INTO delivery.handover_file (file_id, job_id, product_id, account_id, file_name, size_bytes, uploaded_at)
				VALUES (:file, :job, :product, :account, 'ban-nhap.pdf', 2048, :at)
				""").param("file", waiting).param("job", world.job()).param("product", world.product())
			.param("account", world.hung()).param("at", Timestamp.from(this.clock.instant())).update();

		assertThat(erase(world.hung())).isInstanceOf(ErasureOutcome.Erased.class);

		assertThat(count("SELECT count(*) FROM delivery.handover_file WHERE handover_id IS NULL")).as("the waiting one goes")
			.isZero();
		assertThat(text("SELECT (account_id IS NULL) || ' ' || file_name FROM delivery.handover_file"))
			.as("the attached one stays, without the person").isEqualTo("true huong-dan.pdf");
		assertThat(count("SELECT count(*) FROM files.stored_file WHERE id IN ('" + waiting + "', '" + evidence.handoverFile()
				+ "') AND deleted_at IS NULL")).as("the bytes of both go with the account's uploads").isZero();
	}

	/**
	 * The author's decision of 2026-12-10 (Story 26.4, review R4): a file of a handover the Customer accepted stays after
	 * its uploader's erasure: its stored row is neither deleted nor marked deleted, so its bytes stay for the Delivery
	 * Report, and it no longer names the uploader.
	 */
	@Test
	void anErasureKeepsTheFileOfAnAcceptedHandoverWithoutItsUploader() {
		HeldCrewJob world = closedJob();
		Evidence evidence = evidence(world);
		UUID waiting = storedFile(world.hung(), "ban-nhap.pdf");
		this.jdbc.sql("UPDATE files.stored_file SET purpose = 'delivery.handover_file' WHERE id IN (:kept, :waiting)")
			.param("kept", evidence.handoverFile()).param("waiting", waiting).update();
		this.jdbc.sql("UPDATE delivery.handover SET status = 'ACCEPTED', decided_at = :at WHERE id = :id")
			.param("id", evidence.handover())
			.param("at", Timestamp.from(this.clock.instant()))
			.update();

		assertThat(erase(world.hung())).isInstanceOf(ErasureOutcome.Erased.class);

		assertThat(text("SELECT (account_id IS NULL) || ' ' || file_name FROM delivery.handover_file"))
			.as("the row stays, without the person").isEqualTo("true huong-dan.pdf");
		assertThat(text("SELECT (account_id IS NULL) || ' ' || (deleted_at IS NULL) FROM files.stored_file WHERE id = '"
				+ evidence.handoverFile() + "'")).as("the bytes stay, the uploader goes").isEqualTo("true true");
		assertThat(count("SELECT count(*) FROM files.stored_file WHERE id = '" + waiting + "'"))
			.as("an upload no handover carries goes as before").isZero();
		assertThat(count("SELECT count(*) FROM files.stored_file WHERE account_id = '" + world.hung() + "'")).isZero();
	}

	/**
	 * The author's decision of 2026-12-10: a file of a handover the Customer has not accepted goes with its uploader's
	 * other uploads, and the report names it as no longer available.
	 */
	@Test
	void anErasureTakesTheFileOfAHandoverNotAccepted() {
		HeldCrewJob world = closedJob();
		Evidence evidence = evidence(world);
		this.jdbc.sql("UPDATE files.stored_file SET purpose = 'delivery.handover_file' WHERE id = :id")
			.param("id", evidence.handoverFile()).update();

		assertThat(erase(world.hung())).isInstanceOf(ErasureOutcome.Erased.class);

		assertThat(text("SELECT (account_id IS NULL) || ' ' || file_name FROM delivery.handover_file"))
			.isEqualTo("true huong-dan.pdf");
		assertThat(count("SELECT count(*) FROM files.stored_file WHERE id = '" + evidence.handoverFile() + "'"))
			.as("the row goes with the account's uploads").isZero();
	}

	/**
	 * FR-25, R28 (Story 23.8b): a Code handover keeps the Mentor's N-33 duty confirmation. The Mentor exports it,
	 * and their erasure clears who ticked it while the version and the time stay, as the handover's own record of
	 * what was confirmed.
	 */
	@Test
	void anErasureKeepsTheMentorsDutyConfirmationWithoutThePerson() {
		HeldCrewJob world = closedJob();
		teamCodeHandover(world);

		PersonalDataSection section = this.transactions.execute(status -> this.personalData.export(world.hung()))
			.stream()
			.filter(found -> "delivery".equals(found.module()))
			.findFirst()
			.orElseThrow();
		assertThat(section.toString()).contains("teamCodeConfirmations").contains("noticeVersion=1.0");

		assertThat(erase(world.hung())).isInstanceOf(ErasureOutcome.Erased.class);

		assertThat(text("""
				SELECT (team_code_account_id IS NULL) || ' ' || team_code_notice_version
				    || ' ' || (team_code_confirmed_at IS NOT NULL)
				FROM delivery.handover
				""")).as("the person goes, the confirmation stays").isEqualTo("true 1.0 true");
	}

	/**
	 * Story 24.3 (AD-24): the Mentor's export lists the links of the handovers they made, as they wrote them, and the
	 * preview link or the reason there is none.
	 */
	@Test
	void theMentorsExportListsTheLinksOfTheirHandovers() {
		HeldCrewJob world = closedJob();
		evidence(world);
		this.jdbc.sql("""
				INSERT INTO delivery.handover (id, job_id, product_id, milestone_id, milestone_number, milestone_title, round,
				    mentor_account_id, status, job_version, transition_id, check_by, created_at, preview_url, preview_checked_at)
				VALUES (:id, :job, :product, :milestone, 1, 'Giai đoạn 1', 2, :mentor, 'SUBMITTED', 6, :transition, :at, :at,
				    :preview, :at)
				""")
			.param("id", UUID.randomUUID())
			.param("job", world.job())
			.param("product", world.product())
			.param("milestone", world.milestone())
			.param("mentor", world.hung())
			.param("transition", UUID.randomUUID())
			.param("at", Timestamp.from(this.clock.instant()))
			.param("preview", PREVIEW)
			.update();

		String section = this.transactions.execute(status -> this.personalData.export(world.hung()))
			.stream()
			.filter(found -> "delivery".equals(found.module()))
			.findFirst()
			.orElseThrow()
			.toString();
		assertThat(section).contains("links=[{kind=DOCUMENT, label=Báo cáo đánh giá, url=" + LINK + "}]")
			.contains("noPreviewReason=" + REASON)
			.contains("previewUrl=" + PREVIEW)
			// Story 26.4: and the files each handover carried, by name and size.
			.contains("files=[{fileName=huong-dan.pdf, size=2048}]");
		assertThat(this.transactions.execute(status -> this.personalData.export(world.lan()))
			.stream()
			.filter(found -> "delivery".equals(found.module()))
			.map(PersonalDataSection::toString)
			.findFirst()
			.orElse("")).as("the Customer's export names no handover they did not make").doesNotContain(LINK);
	}

	/** The link {@link #evidence} puts on its handover (Story 24.3). */
	private static final String LINK = "https://docs.google.com/document/d/bao-cao-giai-doan-1";

	/** Why {@link #evidence}'s handover has no preview, which the Mentor wrote. */
	private static final String REASON = "Ứng dụng chỉ chạy trên máy của quán";

	private static final String PREVIEW = "https://so-dat-ban-gd1.vercel.app";

	/**
	 * A handover's criteria, links, images, preview link and no-preview reason are what it said (NFR-10, Story 24.3):
	 * retirement and deletion remove them, at once for a Job with no open split.
	 */
	private void assertWhatTheHandoversSaidIsGone() {
		assertThat(count("SELECT count(*) FROM delivery.handover_criterion")).as("the handover's criteria go").isZero();
		assertThat(count("SELECT count(*) FROM delivery.handover_link")).as("its links go").isZero();
		assertThat(count("SELECT count(*) FROM delivery.handover_screenshot")).as("its images go").isZero();
		assertThat(count("SELECT count(*) FROM delivery.handover_file")).as("its files go (Story 26.4)").isZero();
		assertThat(count("""
				SELECT count(*) FROM delivery.handover
				WHERE preview_url IS NOT NULL OR preview_checked_at IS NOT NULL OR no_preview_reason IS NOT NULL
				""")).as("and its preview link and its reason with them").isZero();
	}

	/**
	 * While a split of the Job is open, its handovers stay whole as the evidence its Split Resolution's "Bàn giao" tab
	 * reads (AD-24, Story 24.3b): the criteria, the link, the image and the no-preview reason wait with the commits.
	 */
	private void assertWhatTheHandoversSaidWaits() {
		assertThat(count("SELECT count(*) FROM delivery.handover_criterion")).as("the criteria wait").isOne();
		assertThat(count("SELECT count(*) FROM delivery.handover_link")).as("the link waits").isOne();
		assertThat(count("SELECT count(*) FROM delivery.handover_screenshot")).as("the image waits").isOne();
		assertThat(count("SELECT count(*) FROM delivery.handover_file")).as("the file waits (Story 26.4)").isOne();
		assertThat(text("SELECT no_preview_reason FROM delivery.handover")).as("and the reason").isEqualTo(REASON);
	}

	/** One Code handover of the Job, carrying the Mentor's N-33 confirmation. */
	private void teamCodeHandover(HeldCrewJob world) {
		this.jdbc.sql("""
				INSERT INTO delivery.handover (id, job_id, product_id, milestone_id, milestone_number, milestone_title, round,
				    mentor_account_id, status, job_version, transition_id, check_by, created_at, handover_commit, range_start,
				    pull_number, team_code_account_id, team_code_notice_version, team_code_confirmed_at)
				VALUES (:id, :job, :product, :milestone, 1, 'Giai đoạn 1', 1, :mentor, 'SUBMITTED', 5, :transition, :now, :now,
				    :commit, :from, 7, :mentor, '1.0', :now)
				""")
			.param("id", UUID.randomUUID())
			.param("job", world.job())
			.param("product", world.product())
			.param("milestone", world.milestone())
			.param("mentor", world.hung())
			.param("transition", UUID.randomUUID())
			.param("now", Timestamp.from(this.clock.instant()))
			.param("commit", "2e".repeat(20))
			.param("from", "1f".repeat(20))
			.update();
	}

	/** What a split's evidence hangs from, and the stored files of what waits and of what does not. */
	private record Evidence(UUID handover, UUID crewChatFile, UUID jobChatFile, UUID screenshotFile, UUID handoverFile) {
	}

	/** What the Customer and the Mentor wrote on the Job, for its bare row to lose. */
	private void wordsOnTheJob() {
		this.jdbc.sql("""
				UPDATE job.job SET done_check = 'Đặt thử một bàn', skill_ids = ARRAY[gen_random_uuid()], skill_names = ARRAY['React'],
				    recruiting = true, recruiting_since = now(), open_slots = 1, recruit_note = 'Cần thêm người',
				    recruit_skill_ids = ARRAY[gen_random_uuid()], recruit_skill_names = ARRAY['React'], hidden_at = now(),
				    hidden_reason = 'Vi phạm quy tắc'
				""").update();
	}

	/** A refund of the world's FUND, confirmed; no ledger entry, so the sums this class reads stay as they were. */
	private void confirmedRefund(HeldCrewJob world, long amount) {
		this.jdbc.sql("""
				INSERT INTO payment.refund (id, fund_entry_id, payment_order_id, job_id, product_id, milestone_id, customer_account_id,
				    amount_vnd, reason, gateway, vnp_request_id, status, requested_at, confirmed_at)
				SELECT :id, e.id, e.payment_order_id, e.job_id, e.product_id, e.milestone_id, :customer, :amount, 'PRICE_CUT', 'LEDGER',
				    :request, 'CONFIRMED', now(), now()
				FROM payment.ledger_entry e WHERE e.entry_type = 'FUND'
				""").param("id", UUID.randomUUID()).param("customer", world.lan()).param("amount", amount)
			.param("request", UUID.randomUUID().toString().replace("-", "")).update();
	}

	private UUID storedFile(UUID account, String name) {
		UUID id = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO files.stored_file (id, purpose, account_id, file_name, media_type, kind, size_bytes, sha256, stored_at)
				VALUES (:id, 'test.evidence', :account, :name, 'application/pdf', 'PDF', 2048, :sha, :at)
				""").param("id", id).param("account", account).param("name", name).param("sha", "a".repeat(64))
			.param("at", Timestamp.from(this.clock.instant())).update();
		return id;
	}

	private void assertFilesWhileDeferred(Evidence evidence) {
		assertThat(fileDeleted(evidence.crewChatFile())).as("the Crew Chat's file waits").isFalse();
		assertThat(fileDeleted(evidence.jobChatFile())).as("the Job Chat's file goes at once").isTrue();
		assertThat(fileDeleted(evidence.screenshotFile())).as("the handover's image waits too (Story 24.3b)").isFalse();
		assertThat(fileDeleted(evidence.handoverFile())).as("and so does its file (Story 26.4)").isFalse();
	}

	private void assertFilesFinished(Evidence evidence) {
		for (UUID file : List.of(evidence.crewChatFile(), evidence.jobChatFile(), evidence.screenshotFile(),
				evidence.handoverFile())) {
			assertThat(fileDeleted(file)).isTrue();
		}
	}

	private boolean fileDeleted(UUID file) {
		return this.jdbc.sql("SELECT deleted_at IS NOT NULL FROM files.stored_file WHERE id = :id").param("id", file).query(Boolean.class).single();
	}

	private String jobExport(UUID account) {
		return this.transactions.execute(status -> this.personalData.export(account))
			.stream()
			.filter(found -> "job".equals(found.module()))
			.findFirst()
			.map(PersonalDataSection::toString)
			.orElse("");
	}

	/** The world's Job closed with its Milestone accepted and its Crew released, its pool holding the whole price. */
	private HeldCrewJob closedJob() {
		Instant now = this.clock.instant();
		HeldCrewJob world = HeldCrewJob.create(this.jdbc, now);
		this.jdbc.sql("UPDATE job.job SET state = 'CLOSED', closed_at = :now").param("now", Timestamp.from(now)).update();
		this.jdbc.sql("UPDATE job.milestone SET state = 'ACCEPTED', accepted_at = :now").param("now", Timestamp.from(now)).update();
		this.jdbc.sql("""
				UPDATE job.crew_row SET status = 'RELEASED', released_reason = 'JOB_ENDED', released_at = :now, window_end = :now
				""").param("now", Timestamp.from(now)).update();
		JobContent.pool(this.jdbc, world.job(), world.product(), world.milestone(), HeldCrewJob.PRICE, now);
		return world;
	}

	/** One of each thing a split's evidence, and what does not wait, is made of. */
	private Evidence evidence(HeldCrewJob world) {
		Instant at = this.clock.instant();
		UUID jobChat = JobContent.chat(this.jdbc, world.job(), world.product(), "JOB");
		UUID jobChatFile = storedFile(world.lan(), "yeu-cau.pdf");
		JobContent.attachmentMessage(this.jdbc, jobChat, world.lan(), jobChatFile, "yeu-cau.pdf", at);
		UUID crewChat = JobContent.chat(this.jdbc, world.job(), world.product(), "CREW");
		UUID crewChatFile = storedFile(world.vy(), "phan-viec.pdf");
		JobContent.attachmentMessage(this.jdbc, crewChat, world.vy(), crewChatFile, "phan-viec.pdf", at);
		UUID handover = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO delivery.handover (id, job_id, product_id, milestone_id, milestone_number, milestone_title, round,
				    mentor_account_id, status, job_version, transition_id, check_by, created_at, no_preview_reason)
				VALUES (:id, :job, :product, :milestone, 1, 'Giai đoạn 1', 1, :mentor, 'SUBMITTED', 5, :transition, :at, :at,
				    :reason)
				""")
			.param("id", handover)
			.param("job", world.job())
			.param("product", world.product())
			.param("milestone", world.milestone())
			.param("mentor", world.hung())
			.param("transition", UUID.randomUUID())
			.param("at", Timestamp.from(at))
			.param("reason", REASON)
			.update();
		this.jdbc.sql("""
				INSERT INTO delivery.handover_commit (handover_id, position, sha, message, author_github_id)
				VALUES (:id, 0, :sha, 'Sửa lỗi', 4242)
				""").param("id", handover).param("sha", "a".repeat(40)).update();
		this.jdbc.sql("""
				INSERT INTO delivery.handover_criterion (handover_id, criterion_id, number, statement, check_steps, met, note)
				VALUES (:id, :criterion, 1, 'Tiêu chí 1', 'Cách kiểm tra 1', true, 'Đã kiểm tra')
				""").param("id", handover).param("criterion", UUID.randomUUID()).update();
		this.jdbc.sql("""
				INSERT INTO delivery.handover_link (handover_id, position, kind, url, label)
				VALUES (:id, 0, 'DOCUMENT', :url, 'Báo cáo đánh giá')
				""").param("id", handover).param("url", LINK).update();
		assertThat(count("SELECT count(*) FROM delivery.handover_link")).isOne();
		UUID screenshotFile = storedFile(world.hung(), "man-hinh.png");
		this.jdbc.sql("""
				INSERT INTO delivery.handover_screenshot (file_id, job_id, product_id, account_id, file_name, size_bytes, handover_id,
				    position, uploaded_at)
				VALUES (:file, :job, :product, :account, 'man-hinh.png', 2048, :handover, 0, :at)
				""").param("file", screenshotFile).param("job", world.job()).param("product", world.product())
			.param("account", world.hung()).param("handover", handover).param("at", Timestamp.from(at)).update();
		// Story 26.4 (R92): a file the handover carries as its object "Tệp", which goes with what the handover said.
		UUID handoverFile = storedFile(world.hung(), "huong-dan.pdf");
		this.jdbc.sql("""
				INSERT INTO delivery.handover_file (file_id, job_id, product_id, account_id, file_name, size_bytes, handover_id,
				    position, uploaded_at)
				VALUES (:file, :job, :product, :account, 'huong-dan.pdf', 2048, :handover, 0, :at)
				""").param("file", handoverFile).param("job", world.job()).param("product", world.product())
			.param("account", world.hung()).param("handover", handover).param("at", Timestamp.from(at)).update();
		return new Evidence(handover, crewChatFile, jobChatFile, screenshotFile, handoverFile);
	}

	private void assertDeferred(HeldCrewJob world, String waiting) {
		for (String table : List.of("chat.split_deferral", "delivery.split_deferral")) {
			assertThat(text("SELECT job_id || ':' || product_id || ':' || waiting FROM " + table))
				.as(table)
				.isEqualTo(world.job() + ":" + world.product() + ":" + waiting);
		}
	}

	/**
	 * One pending handover submission of the Job and the copy it asked {@code repo} for, which the Job's Setup row
	 * names (Story 23.8a). The draft is left empty: what it holds is covered by the handover's own rows.
	 */
	private void submissionAndCopy(HeldCrewJob world, @Nullable UUID mentor, @Nullable UUID customer) {
		UUID submission = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO delivery.handover_submission (id, job_id, product_id, milestone_id, milestone_number,
				    mentor_account_id, customer_account_id, job_version, range_start, handover_commit, draft, status,
				    created_at, finished_at)
				VALUES (:id, :job, :product, :milestone, 1, :mentor, :customer, 5, :from, :commit, '{}'::JSONB, 'DONE',
				    now(), now())
				""")
			.param("id", submission)
			.param("job", world.job())
			.param("product", world.product())
			.param("milestone", world.milestone())
			.param("mentor", mentor)
			.param("customer", customer)
			.param("from", "1f".repeat(20))
			.param("commit", "2e".repeat(20))
			.update();
		this.jdbc.sql("""
				INSERT INTO repo.job_setup (id, job_id, product_id, status, started_at)
				VALUES (:id, :job, :product, 'CONFIRMING', now())
				ON CONFLICT DO NOTHING
				""").param("id", UUID.randomUUID()).param("job", world.job()).param("product", world.product()).update();
		this.jdbc.sql("""
				INSERT INTO repo.handover_copy (operation_key, submission_id, job_id, from_sha, handover_commit, pull_title,
				    pull_body, status, pull_number, requested_at, finished_at)
				VALUES (:key, :submission, :job, :from, :commit, 'Bàn giao', 'Nội dung', 'DONE', 7, now(), now())
				""")
			.param("key", "repo.handover_copy:" + submission)
			.param("submission", submission)
			.param("job", world.job())
			.param("from", "1f".repeat(20))
			.param("commit", "2e".repeat(20))
			.update();
	}

	private void assertNoDeferrals() {
		for (String table : List.of("chat.split_deferral", "delivery.split_deferral")) {
			assertThat(count("SELECT count(*) FROM " + table)).as(table).isZero();
		}
	}

	/** The split becomes final as Story 22.2 will make it, and every listener has run. */
	private void finish(HeldCrewJob world, UUID split, Map<UUID, Integer> percentages) {
		finalizeRows(split, percentages);
		publish(world, split, world.milestone(), percentages);
		awaitListeners();
	}

	private void finalizeRows(UUID split, Map<UUID, Integer> percentages) {
		this.jdbc.sql("""
				INSERT INTO job.milestone_split_version (split_id, version_no, kind, cap_percent, author_account_id, created_at)
				SELECT :split, 1, 'DRAFT', 30, mentor_account_id, :now FROM job.milestone_split WHERE id = :split
				""").param("split", split).param("now", Timestamp.from(this.clock.instant())).update();
		percentages.forEach((party, percent) -> this.jdbc.sql("""
				INSERT INTO job.milestone_split_share (split_id, version_no, party_id, percent)
				SELECT :split, 1, id, :percent FROM job.milestone_split_party WHERE split_id = :split AND party_account_id = :party
				""").param("split", split).param("percent", percent).param("party", party).update());
		this.jdbc.sql("UPDATE job.milestone_split SET status = 'FINAL', final_version_no = 1, final_at = now(), finality = 'CONFIRMED' WHERE id = :split")
			.param("split", split)
			.update();
	}

	private void publish(HeldCrewJob world, UUID split, UUID milestone, Map<UUID, Integer> percentages) {
		this.transactions.executeWithoutResult(status -> this.events.publishEvent(new MilestoneSplitFinalized(UUID.randomUUID(), split,
				world.job(), world.product(), milestone, 1, "Sửa lỗi đặt bàn", world.hung(), 1, new LinkedHashMap<>(percentages),
				Finality.CONFIRMED)));
	}

	private void awaitListeners() {
		await().atMost(Duration.ofSeconds(20))
			.until(() -> count("SELECT count(*) FROM platform.event_publication WHERE completion_date IS NULL") == 0);
	}

	private ErasureOutcome erase(UUID account) {
		return this.transactions.execute(status -> this.personalData.erase(account));
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

	private String text(String sql) {
		return this.jdbc.sql(sql).query(String.class).single();
	}

	private RequestPostProcessor as(UUID account, Role role) {
		return IdentityTestSupport.signedIn(this.sessions, account, role, this.clock.instant());
	}

	static List<String> violations(Set<String> tablesWithAccountIds, Set<String> covered, Set<String> existing) {
		List<String> violations = new ArrayList<>();
		new TreeSet<>(tablesWithAccountIds).stream()
			.filter(table -> !covered.contains(table))
			.forEach(table -> violations.add(table + " holds account IDs but no PersonalDataParticipant covers it"));
		new TreeSet<>(covered).stream()
			.filter(table -> !existing.contains(table))
			.forEach(table -> violations.add("a PersonalDataParticipant covers " + table + ", which does not exist"));
		return violations;
	}

	private static Set<String> tablesHoldingPersonalData() throws Exception {
		Set<String> tables = new TreeSet<>();
		for (String row : query("""
				SELECT table_schema || '.' || table_name || ' ' || column_name FROM information_schema.columns
				WHERE table_schema NOT IN ('pg_catalog', 'information_schema')
				""")) {
			String[] tableAndColumn = row.split(" ", 2);
			if (PERSONAL_COLUMN.matcher(tableAndColumn[1]).matches()) {
				tables.add(tableAndColumn[0]);
			}
		}
		for (String table : allTables()) {
			if (SIDE_STORES.contains(table) || table.startsWith(SIDE_STORE_SCHEMA + ".")) {
				tables.add(table);
			}
		}
		tables.removeIf(table -> EXEMPT_SCHEMAS.contains(table.substring(0, table.indexOf('.'))));
		return tables;
	}

	private static Set<String> allTables() throws Exception {
		return new TreeSet<>(query("""
				SELECT table_schema || '.' || table_name FROM information_schema.tables
				WHERE table_schema NOT IN ('pg_catalog', 'information_schema') AND table_type = 'BASE TABLE'
				"""));
	}

	private static List<String> query(String sql) throws Exception {
		List<String> values = new ArrayList<>();
		try (Connection connection = database.superuserConnection(PostgresTestDatabase.DATABASE);
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery(sql)) {
			while (rows.next()) {
				values.add(rows.getString(1));
			}
		}
		return values;
	}

}
