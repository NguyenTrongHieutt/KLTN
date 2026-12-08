package vn.vibefix.payment.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import vn.vibefix.identity.GitHubLinkBlocker;
import vn.vibefix.identity.GitHubLinkParticipant;
import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.job.MilestoneHandovers;
import vn.vibefix.job.MilestoneSettlements;
import vn.vibefix.job.MilestoneSplits;
import vn.vibefix.job.MilestoneSplits.PercentLine;
import vn.vibefix.job.MilestoneSplits.PreviewBasis;
import vn.vibefix.shared.ErasureBlocker;
import vn.vibefix.shared.PersonalDataParticipant;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestPeople;
import vn.vibefix.timers.internal.DeadlinePoller;

/**
 * Story 25.6 (FR-42, FR-83, FR-84, AD-15, AD-29, AD-33, AD-40, AD-47 exception 4; the money check of 2026-11-28, M-01 to
 * M-13): in a Self-mentored Job the whole Milestone is split among the Crew members who were active on it. The Customer,
 * who is the Mentor there, drafts the split and is never a party, so no entry pays the Customer from the Customer's own
 * payment; the remainder goes to the member who signed first; one member alone is paid at once; a release with no party
 * is refused; and a normal Job's split is as it was.
 */
class SelfMentoredSplitIT extends IntegrationTest {

	private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

	/** One dong above a round number, so that every split leaves a remainder. */
	private static final long PRICE = 1_000_001;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private DeadlinePoller poller;

	@Autowired
	private MilestoneSplits splits;

	@Autowired
	private LedgerCheck ledgerCheck;

	@Autowired
	private List<PersonalDataParticipant> participants;

	@Autowired
	private MilestoneSettlements settlements;

	@Autowired
	private MilestoneHandovers handovers;

	@Autowired
	private List<GitHubLinkParticipant> githubLinks;

	private UUID lan;

	private UUID hung;

	private UUID vy;

	private UUID minh;

	private UUID job;

	private UUID milestone;

	private UUID criterion;

	@Test
	void theMembersSplitTheWholeMilestoneAndTheCustomerDraftsWithoutBeingAParty() throws Exception {
		world(true);
		UUID split = accepted();

		assertThat(text("SELECT self_mentored || ':' || cap_applies || ':' || status FROM job.milestone_split WHERE id = '"
				+ split + "'")).isEqualTo("true:false:AWAITING_DRAFT");
		assertThat(this.jdbc.sql("SELECT mentor_account_id FROM job.milestone_split WHERE id = :id").param("id", split)
			.query(UUID.class).single()).as("the drafter").isEqualTo(this.lan);
		// Minh signed first, so Minh is party 0, though Vy's Crew row is the older one.
		assertThat(this.jdbc.sql("SELECT party_account_id FROM job.milestone_split_party WHERE split_id = :id ORDER BY position")
			.param("id", split).query(UUID.class).list()).containsExactly(this.minh, this.vy);
		assertThat(count("SELECT count(*) FROM job.milestone_split_party WHERE split_id = '" + split + "' AND is_mentor")).isZero();
		assertThat(openTodos("job.draft_split", this.lan)).isOne();
		assertThat(text("SELECT role FROM notification.todo WHERE todo_key = 'job.draft_split'")).isEqualTo("CUSTOMER_MENTOR");
		assertThat(notices("job.split_pending", this.vy)).isOne();
		assertThat(notices("job.split_pending", this.lan)).as("the drafter is no party").isZero();
		assertThat(param("job.split_pending", this.vy, "who")).isEqualTo("khách hàng");

		// The Customer reads the split they draft; a member reads it as a party.
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/splits").with(as(this.lan))).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].selfMentored").value(true))
			.andExpect(jsonPath("$[0].viewerIsMentor").value(true))
			.andExpect(jsonPath("$[0].capApplies").value(false))
			.andExpect(jsonPath("$[0].cap").doesNotExist())
			.andExpect(jsonPath("$[0].pooledVnd").value(PRICE))
			.andExpect(jsonPath("$[0].n").value(2))
			.andExpect(jsonPath("$[0].parties.length()").value(2))
			.andExpect(jsonPath("$[0].parties[?(@.mentor == true)]").isEmpty())
			.andExpect(jsonPath("$[0].remainderPartyId").value(party(split, this.minh).toString()));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/splits").with(as(this.vy))).andExpect(status().isOk())
			.andExpect(jsonPath("$[0].viewerIsMentor").value(false));

		// The floor holds without the cap: a member of the whole Milestone gets more than 0.
		save(this.lan, split, 0, 0, 100).andExpect(status().isBadRequest()).andExpect(jsonPath("$.reason").value("SPLIT_INVALID"));
		save(this.vy, split, 0, 66, 34).andExpect(status().isForbidden()).andExpect(jsonPath("$.reason").value("MENTOR_ONLY"));
		this.mvc.perform(post("/api/v1/splits/" + split + "/preview").with(as(this.lan)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content(shares(split, 66, 34))).andExpect(status().isOk())
			.andExpect(jsonPath("$.pooledVnd").value(PRICE))
			.andExpect(jsonPath("$.lines[0].amountVnd").value(660_001))
			.andExpect(jsonPath("$.lines[1].amountVnd").value(340_000));
		save(this.lan, split, 0, 66, 34).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PROPOSED"));
		assertThat(count("SELECT count(*) FROM job.milestone_split_version WHERE split_id = '" + split
				+ "' AND cap_percent IS NOT NULL")).as("no cap is stored").isZero();
		assertThat(openTodos("job.confirm_split", this.vy)).isOne();
		assertThat(openTodos("job.confirm_split", this.lan)).as("the drafter confirms nothing").isZero();
		assertThat(param("job.split_proposed", this.vy, "drafter")).isEqualTo("Khách hàng");

		// An open split keeps its drafter's account, as it keeps a party's; it never keeps the drafter's GitHub link,
		// since the Customer hands nothing over.
		assertThat(blockers(this.lan)).contains("SPLIT_PENDING");
		assertThat(this.githubLinks.stream().flatMap(participant -> participant.githubLinkBlockers(this.lan).stream())
			.map(GitHubLinkBlocker::reason)).doesNotContain("SPLIT_PENDING");
		assertThat(this.githubLinks.stream().flatMap(participant -> participant.githubLinkBlockers(this.vy).stream())
			.map(GitHubLinkBlocker::reason)).contains("SPLIT_PENDING");

		confirm(this.lan, split, 1).andExpect(status().isForbidden()).andExpect(jsonPath("$.reason").value("PARTY_ONLY"));
		confirm(this.hung, split, 1).andExpect(status().isNotFound());
		confirm(this.vy, split, 1).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PROPOSED"));
		confirm(this.minh, split, 1).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FINAL"));
		awaitListeners();

		// The whole pool reached the members, the remainder with the one who signed first, and nothing the Customer.
		assertThat(release(this.minh)).isEqualTo(660_001);
		assertThat(release(this.vy)).isEqualTo(340_000);
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'RELEASE' AND party_account_id = '" + this.lan
				+ "'")).as("no entry credits the Customer from the Job's pool").isZero();
		assertThat(count("SELECT coalesce(sum(amount_vnd), 0) FROM payment.ledger_entry WHERE entry_type = 'RELEASE'"))
			.isEqualTo(PRICE);
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'POOL_RELEASED'")).isOne();
		assertThat(notices("payment.funds_released", this.minh)).isOne();
		assertThat(notices("payment.funds_released", this.vy)).isOne();
		assertThat(notices("payment.funds_released", this.lan)).isZero();
		assertThat(notices("job.split_final", this.lan)).as("the drafter hears how it ended").isOne();
		assertThat(this.ledgerCheck.check()).isEmpty();
		assertThat(blockers(this.lan)).doesNotContain("SPLIT_PENDING");

		// The Customer's Balance holds no Mentor-side figure for the Job; the Mentor's funding view names each member's part.
		this.mvc.perform(get("/api/v1/balance").with(as(this.lan))).andExpect(status().isOk())
			.andExpect(jsonPath("$.balanceVnd").value(0))
			.andExpect(jsonPath("$.lines.length()").value(0))
			.andExpect(jsonPath("$.heldVnd").doesNotExist())
			.andExpect(jsonPath("$.sentToCrewVnd").doesNotExist());
		this.mvc.perform(get("/api/v1/mentor/jobs/" + this.job + "/funding").with(as(this.lan))).andExpect(status().isOk())
			.andExpect(jsonPath("$.milestones[0].releases.length()").value(2))
			.andExpect(jsonPath("$.milestones[0].releases[?(@.role == 'MENTOR')]").isEmpty())
			.andExpect(jsonPath("$.milestones[0].releases[?(@.name == 'Lê Quang Minh')].amountVnd").value(660_001));
	}

	@Test
	void oneMemberAloneIsPaidTheWholeMilestoneAtOnce() throws Exception {
		world(true);
		// Minh left before the Milestone was funded: Vy is its one party.
		this.jdbc.sql("""
				UPDATE job.crew_row SET status = 'RELEASED', released_reason = 'LEFT', released_at = :end, window_end = :end
				WHERE job_id = :job AND member_account_id = :minh
				""").param("end", Timestamp.from(this.clock.instant().minus(Duration.ofMinutes(3)))).param("job", this.job)
			.param("minh", this.minh).update();

		UUID split = accepted();
		awaitListeners();

		assertThat(text("SELECT status || ':' || finality FROM job.milestone_split WHERE id = '" + split + "'"))
			.isEqualTo("FINAL:SOLE_MEMBER");
		assertThat(text("SELECT kind FROM job.milestone_split_version WHERE split_id = '" + split + "'")).isEqualTo("SOLE_MEMBER");
		assertThat(release(this.vy)).as("the whole Milestone, remainder included").isEqualTo(PRICE);
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'RELEASE'")).isOne();
		assertThat(count("SELECT count(*) FROM notification.todo WHERE todo_key IN ('job.draft_split', 'job.confirm_split')"))
			.as("no draft and no confirmation").isZero();
		assertThat(count("SELECT count(*) FROM timers.deadline WHERE subject_id = '" + split + "'")).isZero();
		assertThat(count("SELECT count(*) FROM notification.notification WHERE type LIKE 'job.split_%'")).isZero();
		assertThat(notices("payment.funds_released", this.vy)).isOne();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/splits").with(as(this.lan))).andExpect(status().isOk())
			.andExpect(jsonPath("$[0].finality").value("SOLE_MEMBER"))
			.andExpect(jsonPath("$[0].paid").value(true))
			.andExpect(jsonPath("$[0].latest.kind").value("SOLE_MEMBER"))
			.andExpect(jsonPath("$[0].latest.lines[0].amountVnd").value(PRICE));
		assertThat(this.ledgerCheck.check()).isEmpty();
	}

	/** R58: equal percentages, the leftover point and the rounding remainder to the earliest commitment signature. */
	@Test
	void withNoDraftTheDefaultSplitsEquallyInTheOrderOfTheSignatures() throws Exception {
		world(true);
		UUID an = TestPeople.student(this.jdbc, "Phạm Hoài An", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		member(an, Duration.ofMinutes(4));
		UUID split = accepted();

		this.clock.advance(Duration.ofDays(7).plusMinutes(1));
		this.poller.runDue();
		awaitListeners();

		assertThat(text("SELECT kind || ':' || (cap_percent IS NULL) FROM job.milestone_split_version WHERE split_id = '" + split
				+ "'")).isEqualTo("DEFAULT:true");
		assertThat(this.jdbc.sql("""
				SELECT s.percent FROM job.milestone_split_share s JOIN job.milestone_split_party p ON p.id = s.party_id
				WHERE s.split_id = :id ORDER BY p.position
				""").param("id", split).query(Integer.class).list()).as("Minh, Vy, An by their signatures").containsExactly(34, 33, 33);
		assertThat(notices("job.split_defaulted", this.lan)).isOne();
		save(this.lan, split, 1, 40, 30, 30).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("SPLIT_DRAFT_LATE"));

		this.clock.advance(Duration.ofDays(3).plusMinutes(1));
		this.poller.runDue();
		awaitListeners();

		assertThat(text("SELECT status || ':' || finality FROM job.milestone_split WHERE id = '" + split + "'"))
			.isEqualTo("FINAL:DEADLINE");
		assertThat(release(this.minh)).as("34% and the one dong left over").isEqualTo(340_001);
		assertThat(release(this.vy)).isEqualTo(330_000);
		assertThat(release(an)).isEqualTo(330_000);
		assertThat(this.ledgerCheck.check()).isEmpty();
	}

	/** AD-29, AD-31, M-01: with no member active since the funding, nothing can be released, by either release. */
	@Test
	void aMilestoneNoMemberWorkedOnHasNoPartyAndNothingIsReleasedOnIt() throws Exception {
		world(true);
		assertThat(this.splits.hasWouldBeSplitParty(this.milestone)).isTrue();

		this.jdbc.sql("""
				UPDATE job.crew_row SET status = 'RELEASED', released_reason = 'LEFT', released_at = :end, window_end = :end WHERE job_id = :job
				""").param("end", Timestamp.from(this.clock.instant().minus(Duration.ofMinutes(3)))).param("job", this.job).update();

		assertThat(this.splits.hasWouldBeSplitParty(this.milestone)).isFalse();
		// A handover seeded as waiting for a decision, though no member could have made it: the acceptance is refused in
		// the guard, before any write.
		String handover = seededHandover();
		decide(this.lan, handover, 6).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("NO_SPLIT_PARTY"));
		assertThat(text("SELECT state FROM job.milestone WHERE id = '" + this.milestone + "'")).isEqualTo("SUBMITTED");
		// M8's own guard, the backstop behind the Dispute decision's check: a settlement that releases is refused before
		// any write, and one that only refunds goes through.
		assertThatThrownBy(() -> this.settlements.settle(this.job, this.milestone, 400_000, PRICE - 400_000))
			.hasMessageContaining("NO_SPLIT_PARTY");
		assertThat(text("SELECT state FROM job.milestone WHERE id = '" + this.milestone + "'")).isEqualTo("SUBMITTED");
		assertThat(count("SELECT count(*) FROM job.milestone_split")).isZero();
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type <> 'FUND'")).isZero();
		this.settlements.settle(this.job, this.milestone, 0, PRICE);
		assertThat(text("SELECT state || ':' || settled_release_vnd || ':' || settled_refund_vnd FROM job.milestone WHERE id = '"
				+ this.milestone + "'")).isEqualTo("SETTLED:0:" + PRICE);
		assertThat(count("SELECT count(*) FROM job.milestone_split")).as("no release, no split").isZero();
	}

	@Test
	void aNormalJobKeepsItsMentorAsPartyZeroAndItsCustomerReadsNoSplit() throws Exception {
		world(false);
		UUID split = accepted();

		assertThat(text("SELECT self_mentored || ':' || cap_applies FROM job.milestone_split WHERE id = '" + split + "'"))
			.isEqualTo("false:true");
		assertThat(this.jdbc.sql("""
				SELECT party_account_id FROM job.milestone_split_party WHERE split_id = :id AND is_mentor AND position = 0
				""").param("id", split).query(UUID.class).single()).isEqualTo(this.hung);
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/splits").with(as(this.lan))).andExpect(status().isNotFound());
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/splits").with(as(this.hung))).andExpect(status().isOk())
			.andExpect(jsonPath("$[0].selfMentored").value(false))
			.andExpect(jsonPath("$[0].viewerIsMentor").value(true))
			.andExpect(jsonPath("$[0].remainderPartyId").value(party(split, this.hung).toString()));
		confirm(this.lan, split, 1).andExpect(status().isNotFound());
		assertThat(this.splits.hasWouldBeSplitParty(this.milestone)).isTrue();
		assertThat(param("job.split_pending", this.vy, "who")).isEqualTo("người hướng dẫn");
		// The schema's rule holds in every Job: the Customer is never a party, and a normal split's Mentor is its party 0.
		assertThatThrownBy(() -> partyRow(split, this.lan, false, 7)).hasMessageContaining("never a party");
		assertThatThrownBy(() -> partyRow(split, this.vy, true, 8)).hasMessageContaining("party 0");
	}

	/** The schema's backstop (M-10): no party row names the Job's Customer, and a mode split has no Mentor row. */
	@Test
	void noPartyRowEverNamesTheCustomer() throws Exception {
		world(true);
		UUID split = accepted();

		assertThatThrownBy(() -> partyRow(split, this.lan, false, 7)).hasMessageContaining("never a party");
		assertThatThrownBy(() -> partyRow(split, this.hung, true, 8)).hasMessageContaining("no Mentor party");

		// SG-23's daily check is the ledger's own backstop: a RELEASE that pays the Job's Customer is listed, however it
		// got there.
		assertThat(this.ledgerCheck.check()).isEmpty();
		UUID entry = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO payment.ledger_entry (id, operation_key, entry_type, job_id, product_id, milestone_id, amount_vnd,
				    party_account_id, split_version_no, share_percent, base_amount_vnd, created_at)
				SELECT :id, :key, 'RELEASE', job_id, product_id, milestone_id, 1, :customer, 1, 1, :base, now()
				FROM payment.ledger_account WHERE milestone_id = :milestone
				""").param("id", entry).param("key", "RELEASE:" + split + ":" + this.lan).param("customer", this.lan)
			.param("base", PRICE).param("milestone", this.milestone).update();
		assertThat(this.ledgerCheck.check()).contains(entry);
	}

	/**
	 * M-02: no finalization reads the drafter. A split whose drafter an erasure anonymized, which the open split's
	 * blocker prevents and this test forces, still becomes final and is paid out to its parties.
	 */
	@Test
	void aSplitWhoseDrafterIsGoneStillBecomesFinalAndIsPaid() throws Exception {
		world(true);
		UUID split = accepted();
		save(this.lan, split, 0, 50, 50).andExpect(status().isOk());
		this.jdbc.sql("UPDATE job.milestone_split SET mentor_account_id = NULL WHERE id = :id").param("id", split).update();

		confirm(this.vy, split, 1).andExpect(status().isOk());
		confirm(this.minh, split, 1).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FINAL"));
		awaitListeners();

		assertThat(release(this.minh)).isEqualTo(500_001);
		assertThat(release(this.vy)).isEqualTo(500_000);
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'POOL_RELEASED'")).isOne();
		assertThat(this.splits.finalSplitOf(this.milestone)).as("FR-64's retry needs no drafter either").isPresent();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/splits").with(as(this.lan))).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(0));
	}

	/** FR-84, AD-40: any party asks for a Split Resolution; the Customer drafts, states once, and neither raises nor withdraws. */
	@Test
	void aPartyAsksForASplitResolutionAndTheCustomerStatesAsTheDrafter() throws Exception {
		world(true);
		UUID split = accepted();
		save(this.lan, split, 0, 99, 1).andExpect(status().isOk());

		raise(this.lan, split).andExpect(status().isForbidden()).andExpect(jsonPath("$.reason").value("PARTY_ONLY"));
		// Minh is party 0, the remainder receiver, and no Mentor: Minh may raise too. Vy does.
		String resolution = JsonPath.read(raise(this.vy, split).andExpect(status().isCreated()).andReturn().getResponse()
			.getContentAsString(), "$.resolutions[0].id");
		awaitListeners();

		assertThat(text("SELECT status FROM job.milestone_split WHERE id = '" + split + "'")).isEqualTo("IN_RESOLUTION");
		assertThat(notices("dispute.split_resolution_requested", this.lan)).as("the drafter is told as the Mentor is").isOne();
		assertThat(notices("dispute.split_resolution_requested", this.minh)).isOne();
		assertThat(notices("dispute.split_resolution_requested", this.vy)).as("the raiser").isZero();
		this.mvc.perform(get("/api/v1/splits/" + split + "/resolutions").with(as(this.lan))).andExpect(status().isOk())
			.andExpect(jsonPath("$.viewerMayRaise").value(false))
			.andExpect(jsonPath("$.resolutions[0].viewerIsRaiser").value(false))
			.andExpect(jsonPath("$.resolutions[0].viewerMayState").value(true))
			.andExpect(jsonPath("$.resolutions[0].reason").value("Vy làm cả giai đoạn mà chỉ được 1%"));

		state(this.lan, resolution).andExpect(status().isCreated())
			.andExpect(jsonPath("$.resolutions[0].viewerMayState").value(false))
			.andExpect(jsonPath("$.resolutions[0].statements[0].mentor").value(true))
			.andExpect(jsonPath("$.resolutions[0].statements[0].partyId").doesNotExist());
		state(this.lan, resolution).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("SPLIT_STATEMENT_USED"));
		state(this.minh, resolution).andExpect(status().isCreated())
			.andExpect(jsonPath("$.resolutions[0].statements.length()").value(2));
		this.mvc.perform(post("/api/v1/split-resolutions/" + resolution + "/withdraw").with(as(this.lan)).with(csrf()))
			.andExpect(status().isForbidden());

		// The Administrator's decision takes the remainder receiver from the split and checks no cap, and keeps the floor.
		UUID minhParty = party(split, this.minh);
		UUID vyParty = party(split, this.vy);
		PreviewBasis basis = this.splits.decisionBasis(split, List.of(new PercentLine(minhParty, BigDecimal.valueOf(50)),
				new PercentLine(vyParty, BigDecimal.valueOf(50))));
		assertThat(basis.remainderPartyId()).isEqualTo(minhParty);
		assertThatThrownBy(() -> this.splits.decisionBasis(split, List.of(new PercentLine(minhParty, BigDecimal.valueOf(100)),
				new PercentLine(vyParty, BigDecimal.ZERO)))).hasMessageContaining("SPLIT_INVALID");

		this.mvc.perform(post("/api/v1/split-resolutions/" + resolution + "/withdraw").with(as(this.vy)).with(csrf()))
			.andExpect(status().isOk()).andExpect(jsonPath("$.splitStatus").value("PROPOSED"));
	}

	/**
	 * The money check's M-09, decided by the author on 2026-12-01: a member picked after the handover was sent is no
	 * party of the release that answers it, so a late pick opens no way for the Customer's payment to come back.
	 */
	@Test
	void aMemberPickedAfterTheHandoverIsNoPartyOfItsRelease() throws Exception {
		world(true);
		String handover = handedOver(5);
		this.clock.advance(Duration.ofMinutes(1));
		UUID an = TestPeople.student(this.jdbc, "Phạm Hoài An", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		member(an, Duration.ZERO);

		// The leave notice names the Held Milestone to those who would be parties of it, as the part they lose by
		// leaving now (R72), and not to An.
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/crew/me").with(as(this.vy))).andExpect(status().isOk())
			.andExpect(jsonPath("$.forfeitMilestones.length()").value(1))
			.andExpect(jsonPath("$.forfeitMilestones[0]").value(1))
			.andExpect(jsonPath("$.partyMilestones.length()").value(0));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/crew/me").with(as(an))).andExpect(status().isOk())
			.andExpect(jsonPath("$.forfeitMilestones.length()").value(0))
			.andExpect(jsonPath("$.partyMilestones.length()").value(0));

		decide(this.lan, handover, 6).andExpect(status().isOk());
		awaitListeners();

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).as("Minh and Vy, the members when Vy handed over").containsExactly(this.minh, this.vy);
	}

	/**
	 * M-09: the limit is the handover the release answers. A member picked after a handover that the Customer then
	 * returned is a party of the handover that follows, having been a member while that work was done.
	 */
	@Test
	void aMemberPickedBeforeTheHandoverThatIsAcceptedIsAParty() throws Exception {
		world(true);
		this.jdbc.sql("UPDATE job.job SET rules = rules || CAST('{\"HANDOVER_RETURN_LIMIT\":2}' AS JSONB) WHERE id = :id")
			.param("id", this.job).update();
		String first = handedOver(5);
		this.clock.advance(Duration.ofMinutes(1));
		UUID an = TestPeople.student(this.jdbc, "Phạm Hoài An", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		member(an, Duration.ZERO);
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/crew/me").with(as(an))).andExpect(status().isOk())
			.andExpect(jsonPath("$.forfeitMilestones.length()").value(0));
		this.clock.advance(Duration.ofMinutes(1));
		this.mvc.perform(post("/api/v1/handovers/" + first + "/return").with(as(this.lan)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"version\":6,\"reason\":\"Thiếu mục 9\"}"))
			.andExpect(status().isOk());
		awaitListeners();
		// Held again and not Submitted: no limit, so the leave notice names it to An too.
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/crew/me").with(as(an))).andExpect(status().isOk())
			.andExpect(jsonPath("$.forfeitMilestones.length()").value(1));
		this.clock.advance(Duration.ofMinutes(1));

		String second = handedOver(7);
		decide(this.lan, second, 8).andExpect(status().isOk());
		awaitListeners();

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).containsExactly(this.minh, this.vy, an);
	}

	/** M-09: a member who signs at the very time the handover is sent is a party; the limit is inclusive. */
	@Test
	void aMemberWhoSignedWhenTheHandoverWasSentIsAParty() throws Exception {
		world(true);
		seededHandover();
		UUID an = TestPeople.student(this.jdbc, "Phạm Hoài An", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		member(an, Duration.ZERO);
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/crew/me").with(as(an))).andExpect(status().isOk())
			.andExpect(jsonPath("$.forfeitMilestones.length()").value(1));

		this.settlements.settle(this.job, this.milestone, PRICE, 0);

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).containsExactly(this.minh, this.vy, an);
	}

	/**
	 * M-09 where M2 applies later than the handover was sent, as a Code Job's does once the runner has copied the
	 * Handover Commit: a member who became active in between was picked after the handover, and is no party of its
	 * release, though they were active before the Milestone became Submitted. The state is made by hand, through the
	 * port and a Crew row written straight in: a real signature moves the Job's version and the copy's M2 is refused as
	 * stale ({@code CodeHandoverIT}), and the limit must hold without that refusal.
	 */
	@Test
	void aMemberWhoSignedWhileTheHandoverWasCopiedIsNoPartyOfItsRelease() throws Exception {
		world(true);
		Instant sent = this.clock.instant();
		this.clock.advance(Duration.ofMinutes(2));
		UUID an = TestPeople.student(this.jdbc, "Phạm Hoài An", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		member(an, Duration.ofMinutes(1));

		this.handovers.submit(this.job, this.milestone, this.vy, 5, UUID.randomUUID(), null, sent);

		assertThat(time("handover_sent_at")).as("the send").isEqualTo(sent.truncatedTo(ChronoUnit.MICROS));
		assertThat(time("submitted_at")).as("M2's own time, after the copy")
			.isEqualTo(this.clock.instant().truncatedTo(ChronoUnit.MICROS));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/crew/me").with(as(this.vy))).andExpect(status().isOk())
			.andExpect(jsonPath("$.forfeitMilestones.length()").value(1));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/crew/me").with(as(an))).andExpect(status().isOk())
			.andExpect(jsonPath("$.forfeitMilestones.length()").value(0));

		this.settlements.settle(this.job, this.milestone, PRICE, 0);

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).as("Minh and Vy, the members when Vy sent the handover")
			.containsExactly(this.minh, this.vy);
	}

	/** M-09: a member who was active before the handover was sent is a party, however long after it M2 applied. */
	@Test
	void aMemberWhoSignedBeforeTheHandoverWasSentIsAPartyAfterItsCopy() throws Exception {
		world(true);
		UUID an = TestPeople.student(this.jdbc, "Phạm Hoài An", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		member(an, Duration.ZERO);
		this.clock.advance(Duration.ofMinutes(1));
		Instant sent = this.clock.instant();
		this.clock.advance(Duration.ofMinutes(2));

		this.handovers.submit(this.job, this.milestone, this.vy, 5, UUID.randomUUID(), null, sent);
		this.settlements.settle(this.job, this.milestone, PRICE, 0);

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).containsExactly(this.minh, this.vy, an);
	}

	/** A send time ahead of the clock is now: the limit is never later than the handover itself. */
	@Test
	void theSendTimeIsNeverAfterTheHandover() throws Exception {
		world(true);
		this.handovers.submit(this.job, this.milestone, this.vy, 5, UUID.randomUUID(), null,
				this.clock.instant().plus(Duration.ofMinutes(5)));

		assertThat(time("handover_sent_at")).isEqualTo(this.clock.instant().truncatedTo(ChronoUnit.MICROS));
		assertThat(time("handover_sent_at")).isEqualTo(time("submitted_at"));
	}

	/** A handover with no send time of its own, as an Assessment Job's, was sent when M2 applied. */
	@Test
	void aHandoverWithNoSendTimeWasSentWhenItWasRecorded() throws Exception {
		world(true);
		this.clock.advance(Duration.ofMinutes(3));
		this.handovers.submit(this.job, this.milestone, this.vy, 5, UUID.randomUUID());

		assertThat(time("handover_sent_at")).isEqualTo(this.clock.instant().truncatedTo(ChronoUnit.MICROS));
		assertThat(time("handover_sent_at")).isEqualTo(time("submitted_at"));
	}

	/**
	 * M-09 at a Dispute's settlement (AD-31): on a Milestone that is not Submitted, a member picked after the Dispute
	 * froze the Job is no party; with nobody else, nothing can be released, and the check before the decision says so.
	 */
	@Test
	void aMemberPickedAfterTheDisputeFrozeTheJobIsNoPartyOfItsSettlement() throws Exception {
		world(true);
		this.jdbc.sql("UPDATE job.job SET frozen_at = :at WHERE id = :id").param("at", Timestamp.from(this.clock.instant()))
			.param("id", this.job).update();
		this.clock.advance(Duration.ofMinutes(1));
		UUID an = TestPeople.student(this.jdbc, "Phạm Hoài An", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		member(an, Duration.ZERO);
		assertThat(this.splits.hasWouldBeSplitParty(this.milestone)).isTrue();

		this.settlements.settle(this.job, this.milestone, 400_000, PRICE - 400_000);

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).as("the members before the freeze; An came after it").containsExactly(this.minh, this.vy);
	}

	/** M-09: with only members picked after the freeze, the settlement releases nothing. */
	@Test
	void withOnlyMembersPickedAfterTheFreezeNothingIsReleased() throws Exception {
		world(true);
		this.jdbc.sql("""
				UPDATE job.crew_row SET status = 'RELEASED', released_reason = 'LEFT', released_at = :end, window_end = :end WHERE job_id = :job
				""").param("end", Timestamp.from(this.clock.instant().minus(Duration.ofMinutes(3)))).param("job", this.job).update();
		this.jdbc.sql("UPDATE job.job SET frozen_at = :at WHERE id = :id").param("at", Timestamp.from(this.clock.instant()))
			.param("id", this.job).update();
		this.clock.advance(Duration.ofMinutes(1));
		UUID an = TestPeople.student(this.jdbc, "Phạm Hoài An", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		member(an, Duration.ZERO);

		assertThat(this.splits.hasWouldBeSplitParty(this.milestone)).isFalse();
		assertThatThrownBy(() -> this.settlements.settle(this.job, this.milestone, 400_000, PRICE - 400_000))
			.hasMessageContaining("NO_SPLIT_PARTY");
		assertThat(count("SELECT count(*) FROM job.milestone_split")).isZero();
		// Without the freeze An is a member of a Held Milestone like any other.
		this.jdbc.sql("UPDATE job.job SET frozen_at = NULL WHERE id = :id").param("id", this.job).update();
		assertThat(this.splits.hasWouldBeSplitParty(this.milestone)).isTrue();
	}

	/** M-09: a Submitted Milestone's limit is its handover also at a Dispute's settlement, not the later freeze. */
	@Test
	void atASettlementOfASubmittedMilestoneTheLimitIsItsHandover() throws Exception {
		world(true);
		seededHandover();
		this.clock.advance(Duration.ofMinutes(1));
		UUID an = TestPeople.student(this.jdbc, "Phạm Hoài An", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		member(an, Duration.ZERO);
		this.clock.advance(Duration.ofMinutes(1));
		this.jdbc.sql("UPDATE job.job SET frozen_at = :at WHERE id = :id").param("at", Timestamp.from(this.clock.instant()))
			.param("id", this.job).update();

		this.settlements.settle(this.job, this.milestone, PRICE, 0);

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).containsExactly(this.minh, this.vy);
	}

	/**
	 * R72, decided by the author on 2026-12-01: in a Self-mentored Job a member who leaves before the Milestone is
	 * accepted has no part of its money, the member who handed it over included. The leave notice says so first.
	 */
	@Test
	void aMemberWhoLeftBeforeTheAcceptanceIsNoPartyOfIt() throws Exception {
		world(true);
		String handover = handedOver(5);
		this.clock.advance(Duration.ofMinutes(1));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/crew/me").with(as(this.vy))).andExpect(status().isOk())
			.andExpect(jsonPath("$.forfeitMilestones[0]").value(1))
			.andExpect(jsonPath("$.partyMilestones.length()").value(0));

		leave(this.vy).andExpect(status().isNoContent());
		awaitListeners();
		this.clock.advance(Duration.ofMinutes(1));
		decide(this.lan, handover, jobVersion()).andExpect(status().isOk());
		awaitListeners();

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).as("Minh stayed; Vy, who handed over, left before the acceptance").containsExactly(this.minh);
		assertThat(text("SELECT status FROM job.milestone_split WHERE id = '" + split + "'")).as("one party, paid at once")
			.isEqualTo("FINAL");
	}

	/** R72: with every member gone before the acceptance there is no party, so nothing is released on the Milestone. */
	@Test
	void withEveryMemberGoneBeforeTheAcceptanceNothingIsReleased() throws Exception {
		world(true);
		String handover = handedOver(5);
		this.clock.advance(Duration.ofMinutes(1));
		leave(this.vy).andExpect(status().isNoContent());
		leave(this.minh).andExpect(status().isNoContent());
		awaitListeners();

		assertThat(this.splits.hasWouldBeSplitParty(this.milestone)).isFalse();
		decide(this.lan, handover, jobVersion()).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("NO_SPLIT_PARTY"));
		assertThat(text("SELECT state FROM job.milestone WHERE id = '" + this.milestone + "'")).isEqualTo("SUBMITTED");
		assertThat(count("SELECT count(*) FROM job.milestone_split")).isZero();
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type <> 'FUND'")).isZero();
	}

	/** R72: a member whose account was locked is counted as one who left, also before the lock's listener released the row. */
	@Test
	void aMemberWhoseAccountWasLockedBeforeTheAcceptanceIsNoPartyOfIt() throws Exception {
		world(true);
		String handover = handedOver(5);
		this.clock.advance(Duration.ofMinutes(1));
		this.jdbc.sql("UPDATE identity.account SET locked_at = :at, lock_reason = 'Vi phạm quy tắc' WHERE id = :id")
			.param("at", Timestamp.from(this.clock.instant())).param("id", this.minh).update();
		this.clock.advance(Duration.ofMinutes(1));

		decide(this.lan, handover, jobVersion()).andExpect(status().isOk());
		awaitListeners();

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).containsExactly(this.vy);
	}

	/**
	 * R72 at a Dispute: the settlement fixes who was a member when the Dispute froze the Job. A member who leaves while
	 * it is frozen keeps their part, so that a decision the Administrator recorded still finds its party, and the leave
	 * notice names the Milestone as one they stay a party of.
	 */
	@Test
	void aMemberWhoLeavesWhileADisputeFreezesTheJobKeepsTheirPart() throws Exception {
		world(true);
		this.jdbc.sql("UPDATE job.job SET frozen_at = :at WHERE id = :id").param("at", Timestamp.from(this.clock.instant()))
			.param("id", this.job).update();
		this.clock.advance(Duration.ofMinutes(1));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/crew/me").with(as(this.vy))).andExpect(status().isOk())
			.andExpect(jsonPath("$.partyMilestones[0]").value(1))
			.andExpect(jsonPath("$.forfeitMilestones.length()").value(0));

		leave(this.vy).andExpect(status().isNoContent());
		leave(this.minh).andExpect(status().isNoContent());
		awaitListeners();
		this.clock.advance(Duration.ofMinutes(1));

		assertThat(this.splits.hasWouldBeSplitParty(this.milestone)).as("the decision may still release").isTrue();
		this.settlements.settle(this.job, this.milestone, 400_000, PRICE - 400_000);

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).containsExactly(this.minh, this.vy);
	}

	/** R72 at a Dispute: a member who left before the Dispute froze the Job is no party of its settlement. */
	@Test
	void aMemberWhoLeftBeforeTheDisputeFrozeTheJobIsNoPartyOfItsSettlement() throws Exception {
		world(true);
		leave(this.vy).andExpect(status().isNoContent());
		awaitListeners();
		this.clock.advance(Duration.ofMinutes(1));
		this.jdbc.sql("UPDATE job.job SET frozen_at = :at WHERE id = :id").param("at", Timestamp.from(this.clock.instant()))
			.param("id", this.job).update();
		this.clock.advance(Duration.ofMinutes(1));

		this.settlements.settle(this.job, this.milestone, 400_000, PRICE - 400_000);

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).containsExactly(this.minh);
	}

	/**
	 * R72 for a Code Job, whose acceptance merges its Handover Commit before M5 applies: while that merge runs no
	 * member leaves, so the members the Customer accepted for are there when M5 applies. The leave works again once the
	 * merge ended.
	 */
	@Test
	void noMemberLeavesWhileAnAcceptanceMerges() throws Exception {
		world(true);
		handedOver(5);
		this.clock.advance(Duration.ofMinutes(1));
		merging(this.clock.instant());

		leave(this.vy).andExpect(jsonPath("$.code").value("JOB_BUSY"));
		assertThat(text("SELECT status FROM job.crew_row WHERE job_id = '" + this.job + "' AND member_account_id = '" + this.vy
				+ "'")).isEqualTo("ACTIVE");
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/crew/me").with(as(this.vy))).andExpect(status().isOk())
			.andExpect(jsonPath("$.forfeitMilestones[0]").value(1));

		mergeEnded();
		leave(this.vy).andExpect(status().isNoContent());
	}

	/** The mode's rule only: a normal Job's member, who keeps their part, leaves while an acceptance merges. */
	@Test
	void inANormalJobAMemberLeavesWhileAnAcceptanceMerges() throws Exception {
		world(false);
		this.clock.advance(Duration.ofMinutes(1));
		merging(this.clock.instant());

		leave(this.vy).andExpect(status().isNoContent());
	}

	/**
	 * R72 at a Dispute, the bound: a member who leaves at the very time the Dispute froze the Job was a member at the
	 * freeze. They keep their part, and their account is kept for it.
	 */
	@Test
	void aMemberWhoLeavesAtTheTimeOfTheFreezeKeepsTheirPart() throws Exception {
		world(true);
		this.clock.advance(Duration.ofMinutes(1));
		this.jdbc.sql("UPDATE job.job SET frozen_at = :at WHERE id = :id").param("at", Timestamp.from(this.clock.instant()))
			.param("id", this.job).update();
		leave(this.vy).andExpect(status().isNoContent());
		awaitListeners();
		assertThat(time("frozen_at", "job.job", this.job)).isEqualTo(time("window_end", "job.crew_row", this.job, this.vy));
		assertThat(blockers(this.vy)).contains("MILESTONE_PENDING");
		this.clock.advance(Duration.ofMinutes(1));

		this.settlements.settle(this.job, this.milestone, 400_000, PRICE - 400_000);

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).containsExactly(this.minh, this.vy);
	}

	/**
	 * R72 and what keeps an account (the review's M2): a member who left a Self-mentored Job has no part of the Held
	 * Milestone, so it keeps neither their account nor their GitHub link. One who left after a Dispute froze the Job
	 * stays a party of its settlement, and is kept.
	 */
	@Test
	void aLeaverOfTheModeIsKeptOnlyWhereTheirPartIsFixed() throws Exception {
		world(true);
		handedOver(5);
		this.clock.advance(Duration.ofMinutes(1));
		leave(this.vy).andExpect(status().isNoContent());
		awaitListeners();
		assertThat(blockers(this.vy)).doesNotContain("MILESTONE_PENDING");
		assertThat(linkBlockers(this.vy)).doesNotContain("MILESTONE_PENDING");

		this.clock.advance(Duration.ofMinutes(1));
		this.jdbc.sql("UPDATE job.job SET frozen_at = :at WHERE id = :id").param("at", Timestamp.from(this.clock.instant()))
			.param("id", this.job).update();
		this.clock.advance(Duration.ofMinutes(1));
		leave(this.minh).andExpect(status().isNoContent());
		awaitListeners();

		assertThat(blockers(this.minh)).contains("MILESTONE_PENDING");
		assertThat(linkBlockers(this.minh)).contains("MILESTONE_PENDING");
		assertThat(blockers(this.vy)).as("Vy left before the freeze").doesNotContain("MILESTONE_PENDING");
	}

	/** The mode's rule only: in a normal Job a member who left is a party of the Held Milestone's split, and is kept. */
	@Test
	void inANormalJobALeaverOfAHeldMilestoneIsKept() throws Exception {
		world(false);
		this.clock.advance(Duration.ofMinutes(1));
		leave(this.vy).andExpect(status().isNoContent());
		awaitListeners();

		assertThat(blockers(this.vy)).contains("MILESTONE_PENDING");
		assertThat(linkBlockers(this.vy)).contains("MILESTONE_PENDING");
	}

	/**
	 * R72: Auto-acceptance is an acceptance. With every member gone it accepts nothing, and a member picked afterwards
	 * has no part of that handover (M-09), so the Customer's own acceptance stays refused.
	 */
	@Test
	void autoAcceptanceOfAHandoverWithNoMemberLeftAcceptsNothing() throws Exception {
		world(true);
		String handover = handedOver(5);
		this.clock.advance(Duration.ofMinutes(1));
		leave(this.vy).andExpect(status().isNoContent());
		leave(this.minh).andExpect(status().isNoContent());
		awaitListeners();
		Instant due = this.jdbc.sql("SELECT due_at FROM timers.deadline WHERE kind = 'delivery.auto_acceptance' AND subject_id = :id")
			.param("id", UUID.fromString(handover)).query((rs, n) -> rs.getTimestamp(1).toInstant()).single();
		this.clock.setInstant(due.plus(Duration.ofMinutes(1)));
		this.poller.runDue();
		awaitListeners();

		assertThat(text("SELECT status FROM timers.deadline WHERE kind = 'delivery.auto_acceptance' AND subject_id = '" + handover
				+ "'")).isEqualTo("OBSOLETE");
		assertThat(text("SELECT state FROM job.milestone WHERE id = '" + this.milestone + "'")).isEqualTo("SUBMITTED");
		assertThat(count("SELECT count(*) FROM job.milestone_split")).isZero();

		UUID an = TestPeople.student(this.jdbc, "Phạm Hoài An", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		member(an, Duration.ZERO);
		assertThat(this.splits.hasWouldBeSplitParty(this.milestone)).as("An was picked after the handover").isFalse();
		decide(this.lan, handover, jobVersion()).andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reason").value("NO_SPLIT_PARTY"));
	}

	/** R72 is the mode's rule: in a normal Job a member who left before the acceptance is a party, as before (R9). */
	@Test
	void inANormalJobAMemberWhoLeftBeforeTheAcceptanceIsStillAParty() throws Exception {
		world(false);
		String handover = handedOver(5);
		this.clock.advance(Duration.ofMinutes(1));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/crew/me").with(as(this.vy))).andExpect(status().isOk())
			.andExpect(jsonPath("$.partyMilestones[0]").value(1))
			.andExpect(jsonPath("$.forfeitMilestones.length()").value(0));

		leave(this.vy).andExpect(status().isNoContent());
		awaitListeners();
		this.clock.advance(Duration.ofMinutes(1));
		decide(this.lan, handover, jobVersion()).andExpect(status().isOk());
		awaitListeners();

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).contains(this.hung, this.vy, this.minh);
	}

	/** M-09 is the mode's rule: in a normal Job a member picked after the handover is a party, as before (FR-81). */
	@Test
	void inANormalJobAMemberPickedAfterTheHandoverIsStillAParty() throws Exception {
		world(false);
		String handover = handedOver(5);
		this.clock.advance(Duration.ofMinutes(1));
		UUID an = TestPeople.student(this.jdbc, "Phạm Hoài An", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		member(an, Duration.ZERO);

		decide(this.lan, handover, 6).andExpect(status().isOk());
		awaitListeners();

		UUID split = this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
		assertThat(parties(split)).contains(this.hung, this.vy, this.minh, an);
	}

	/**
	 * An Active Assessment Job with Milestone 1 Funded at {@code PRICE} one minute ago, and on its Crew Vy, who signed five
	 * minutes ago, and Minh, whose Crew row is newer and who signed ten minutes ago. Self-mentored, Lan is its Mentor too;
	 * else Hùng is.
	 */
	private void world(boolean selfMentored) {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.hung = TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng", List.of(TestPeople.REACT), "React");
		this.vy = TestPeople.student(this.jdbc, "Trần Thảo Vy", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		this.minh = TestPeople.student(this.jdbc, "Lê Quang Minh", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		UUID product = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Báo cáo đặt bàn', 'Đặt bàn.', ARRAY['LOVABLE'], :github, 'lan/so-dat-ban', 'User', 'main',
				    '1.0', '1.0', '1.0', now(), now())
				""").param("id", product).param("owner", this.lan)
			.param("github", ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE)).update();
		this.job = UUID.randomUUID();
		this.milestone = UUID.randomUUID();
		this.criterion = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		LocalDate today = LocalDate.ofInstant(this.clock.instant(), VIETNAM);
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, mentor_account_id,
				    selected_application_id, selected_at, version, created_at, updated_at)
				VALUES (:id, :product, :owner, 'ACTIVE', 'Đánh giá sổ đặt bàn', 'Lỗi', 'Đúng', 'Khách', ARRAY['ASSESSMENT'],
				    'UNDER_2M', DATE '2026-12-01', CAST('{"AUTO_ACCEPTANCE_DAYS":7}' AS JSONB), 14, :now, :now, :mentor,
				    :application, :now, 5, :now, :now)
				""").param("id", this.job).param("product", product).param("owner", this.lan).param("mentor", this.hung)
			.param("application", UUID.randomUUID()).param("now", now).update();
		if (selfMentored) {
			this.jdbc.sql("""
					UPDATE job.job SET self_mentored = TRUE, self_mentored_notice_version = '1.0',
					    mentor_account_id = customer_account_id, selected_application_id = NULL WHERE id = :id
					""").param("id", this.job).update();
		}
		UUID mentor = selfMentored ? this.lan : this.hung;
		String content = """
				{"scope":"Đánh giá","priceVnd":1000001,"codeJob":false,"assessment":true,"skills":[],"externalAccess":[],
				 "milestones":[{"id":"%s","title":"Báo cáo","priceVnd":%d,"dueOn":"%s","revisionRounds":2,
				   "criteria":[{"id":"%s","statement":"Báo cáo nêu đủ chín mục","checkSteps":"Mở báo cáo, đếm mục"}]}]}
				""".formatted(this.milestone, PRICE, today, this.criterion);
		this.jdbc.sql("""
				INSERT INTO job.agreement_version (job_id, version_no, status, content, author_account_id, created_at)
				VALUES (:job, 1, 'SHARED', CAST(:content AS JSONB), :mentor, :now)
				""").param("job", this.job).param("content", content).param("mentor", mentor).param("now", now).update();
		this.jdbc.sql("""
				INSERT INTO job.confirmed_agreement (job_id, version_no, draft_version_no, content, crew_usernames,
				    freeze_committed, customer_account_id, approved_at, mentor_account_id, confirmed_at)
				VALUES (:job, 1, 1, CAST(:content AS JSONB), '{}', false, :owner, :now, :mentor, :now)
				""").param("job", this.job).param("content", content).param("owner", this.lan).param("mentor", mentor)
			.param("now", now).update();
		this.jdbc.sql("UPDATE job.job SET agreement_version_no = 1 WHERE id = :id").param("id", this.job).update();
		member(this.vy, Duration.ofMinutes(5));
		member(this.minh, Duration.ofMinutes(10));
		this.jdbc.sql("""
				INSERT INTO job.milestone (id, job_id, position, title, price_vnd, revision_rounds, created_at, state, funded_at,
				    due_on)
				VALUES (:id, :job, 0, 'Báo cáo', :price, 2, now(), 'FUNDED', :funded, :due)
				""").param("id", this.milestone).param("job", this.job).param("price", PRICE)
			.param("funded", Timestamp.from(this.clock.instant().minus(Duration.ofMinutes(1)))).param("due", today)
			.update();
		this.jdbc.sql("""
				INSERT INTO payment.ledger_account (milestone_id, job_id, product_id, created_at) VALUES (:id, :job, :product, now())
				""").param("id", this.milestone).param("job", this.job).param("product", product).update();
		this.jdbc.sql("""
				INSERT INTO payment.ledger_entry (id, operation_key, entry_type, bucket, job_id, product_id, milestone_id, amount_vnd,
				    vnp_transaction_no, created_at)
				VALUES (:id, :key, 'FUND', 'MILESTONE', :job, :product, :milestone, :amount, :no, now())
				""").param("id", UUID.randomUUID()).param("key", "FUND:" + UUID.randomUUID()).param("job", this.job)
			.param("product", product).param("milestone", this.milestone).param("amount", PRICE)
			.param("no", String.valueOf(ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE))).update();
	}

	/** An {@code ACTIVE} Crew row whose commitment was signed {@code ago}; its row is as new as the call. */
	private void member(UUID student, Duration ago) {
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :student, 'ACTIVE', :signed, :signed, clock_timestamp())
				""").param("id", UUID.randomUUID()).param("job", this.job).param("student", student)
			.param("signed", Timestamp.from(this.clock.instant().minus(ago))).update();
	}

	/** Vy hands the Milestone over, in a normal Job Hùng does, and Lan accepts it: the release creates the split. */
	private UUID accepted() throws Exception {
		decide(this.lan, handedOver(5), 6).andExpect(status().isOk());
		awaitListeners();
		return this.jdbc.sql("SELECT id FROM job.milestone_split WHERE milestone_id = :id").param("id", this.milestone)
			.query(UUID.class).single();
	}

	/** A time of the Milestone, as the database keeps it. */
	private Instant time(String column) {
		return this.jdbc.sql("SELECT " + column + " FROM job.milestone WHERE id = :id").param("id", this.milestone)
			.query((rs, n) -> rs.getTimestamp(1).toInstant()).single();
	}

	/** The split's parties in their fixed order. */
	private List<UUID> parties(UUID split) {
		return this.jdbc.sql("SELECT party_account_id FROM job.milestone_split_party WHERE split_id = :id ORDER BY position")
			.param("id", split).query(UUID.class).list();
	}

	/** Vy hands the Milestone over at the Job's {@code version}, in a normal Job Hùng does: it waits for Lan's decision. */
	private String handedOver(long version) throws Exception {
		boolean selfMentored = this.jdbc.sql("SELECT self_mentored FROM job.job WHERE id = :id").param("id", this.job)
			.query(Boolean.class).single();
		String json = "{\"milestoneId\":\"" + this.milestone + "\",\"version\":" + version + ",\"criteria\":[{\"criterionId\":\"" + this.criterion
				+ "\",\"met\":true,\"note\":\"Đã rà đủ chín mục.\"}]"
				+ ",\"links\":[{\"kind\":\"DELIVERABLE\",\"url\":\"https://docs.google.com/document/d/bao-cao\",\"label\":\"Báo cáo\"}]}";
		String handover = JsonPath.read(this.mvc
			.perform(post("/api/v1/boards/" + this.job + "/handovers").with(as(selfMentored ? this.vy : this.hung)).with(csrf())
				.contentType(MediaType.APPLICATION_JSON).content(json))
			.andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString(), "$.handoverId");
		awaitListeners();
		return handover;
	}

	/** "Rời công việc". */
	private ResultActions leave(UUID member) throws Exception {
		return this.mvc.perform(post("/api/v1/jobs/" + this.job + "/crew/leave").with(as(member)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{}"));
	}

	private long jobVersion() {
		return count("SELECT version FROM job.job WHERE id = '" + this.job + "'");
	}

	private ResultActions decide(UUID account, String handover, long version) throws Exception {
		return this.mvc.perform(post("/api/v1/handovers/" + handover + "/accept").with(as(account)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"version\":" + version + ",\"checks\":[{\"criterionId\":\"" + this.criterion + "\",\"met\":true}]}"));
	}

	/**
	 * A handover waiting for the Customer's decision, written straight into the rows as if a member had handed over: the
	 * Milestone is Submitted at Job version 6.
	 */
	private String seededHandover() {
		UUID handover = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("UPDATE job.milestone SET state = 'SUBMITTED', submitted_at = :at, handover_id = :handover WHERE id = :id")
			.param("at", now).param("handover", handover).param("id", this.milestone).update();
		this.jdbc.sql("UPDATE job.job SET version = 6 WHERE id = :id").param("id", this.job).update();
		UUID product = this.jdbc.sql("SELECT product_id FROM job.job WHERE id = :id").param("id", this.job).query(UUID.class)
			.single();
		this.jdbc.sql("""
				INSERT INTO delivery.handover (id, job_id, product_id, milestone_id, milestone_number, milestone_title, round,
				    mentor_account_id, status, job_version, transition_id, check_by, created_at)
				VALUES (:id, :job, :product, :milestone, 1, 'Báo cáo', 1, :member, 'SUBMITTED', 6, :transition, :at, :at)
				""").param("id", handover).param("job", this.job).param("product", product).param("milestone", this.milestone)
			.param("member", this.vy).param("transition", UUID.randomUUID()).param("at", now).update();
		this.jdbc.sql("""
				INSERT INTO delivery.handover_criterion (handover_id, criterion_id, number, statement, check_steps, met, note)
				VALUES (:handover, :criterion, 1, 'Báo cáo nêu đủ chín mục', 'Mở báo cáo, đếm mục', TRUE, 'Đã rà.')
				""").param("handover", handover).param("criterion", this.criterion).update();
		return handover.toString();
	}

	private ResultActions save(UUID account, UUID split, int shown, int... percents) throws Exception {
		return this.mvc.perform(post("/api/v1/splits/" + split + "/versions").with(as(account)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"shownVersionNo\":" + shown + "," + shares(split, percents).substring(1)));
	}

	/** The percentages in the order of the split's parties. */
	private String shares(UUID split, int... percents) {
		List<UUID> parties = this.jdbc.sql("SELECT id FROM job.milestone_split_party WHERE split_id = :id ORDER BY position")
			.param("id", split).query(UUID.class).list();
		StringBuilder json = new StringBuilder("{\"shares\":[");
		for (int i = 0; i < percents.length; i++) {
			json.append(i == 0 ? "" : ",").append("{\"partyId\":\"").append(parties.get(i)).append("\",\"percent\":")
				.append(percents[i]).append('}');
		}
		return json.append("]}").toString();
	}

	private ResultActions confirm(UUID account, UUID split, int version) throws Exception {
		return this.mvc.perform(post("/api/v1/splits/" + split + "/confirmations").with(as(account)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"splitVersionNo\":" + version + "}"));
	}

	private ResultActions raise(UUID account, UUID split) throws Exception {
		return this.mvc.perform(post("/api/v1/splits/" + split + "/resolutions").with(as(account)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"splitVersionNo\":1,\"reason\":\"Vy làm cả giai đoạn mà chỉ được 1%\"}"));
	}

	private ResultActions state(UUID account, String resolution) throws Exception {
		return this.mvc.perform(post("/api/v1/split-resolutions/" + resolution + "/statements").with(as(account)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"Tôi chia theo phần việc đã bàn giao.\"}"));
	}

	private UUID party(UUID split, UUID account) {
		return this.jdbc.sql("SELECT id FROM job.milestone_split_party WHERE split_id = :split AND party_account_id = :account")
			.param("split", split).param("account", account).query(UUID.class).single();
	}

	private void partyRow(UUID split, UUID account, boolean mentor, int position) {
		this.jdbc.sql("""
				INSERT INTO job.milestone_split_party (id, split_id, party_account_id, is_mentor, whole_interval, active_at_release,
				    position)
				VALUES (:id, :split, :account, :mentor, TRUE, TRUE, :position)
				""").param("id", UUID.randomUUID()).param("split", split).param("account", account).param("mentor", mentor)
			.param("position", position).update();
	}

	private long release(UUID account) {
		return this.jdbc.sql("""
				SELECT coalesce(sum(amount_vnd), 0) FROM payment.ledger_entry WHERE entry_type = 'RELEASE' AND party_account_id = :id
				""").param("id", account).query(Long.class).single();
	}

	/** When the Job froze, and when a member's Crew row ended, as the database keeps them. */
	private Instant time(String column, String table, UUID jobId, UUID... member) {
		String where = member.length == 0 ? " WHERE id = :job" : " WHERE job_id = :job AND member_account_id = :member";
		var query = this.jdbc.sql("SELECT " + column + " FROM " + table + where).param("job", jobId);
		return (member.length == 0 ? query : query.param("member", member[0])).query((rs, n) -> rs.getTimestamp(1).toInstant())
			.single();
	}

	/** The busy marker as a Code Job's acceptance reserves it while its Handover Commit is merged. */
	private void merging(Instant since) {
		this.jdbc.sql("""
				UPDATE job.job SET busy_operation_key = 'acceptance-1', busy_purpose = 'ACCEPTANCE', busy_since = :at WHERE id = :id
				""").param("at", Timestamp.from(since)).param("id", this.job).update();
	}

	/** The marker goes when the merge resolves, before M5. */
	private void mergeEnded() {
		this.jdbc.sql("""
				UPDATE job.job SET busy_operation_key = NULL, busy_purpose = NULL, busy_subject = NULL, busy_since = NULL
				WHERE id = :id
				""").param("id", this.job).update();
	}

	private List<String> linkBlockers(UUID account) {
		return this.githubLinks.stream().flatMap(participant -> participant.githubLinkBlockers(account).stream())
			.map(GitHubLinkBlocker::reason).toList();
	}

	private List<String> blockers(UUID account) {
		return this.participants.stream().flatMap(participant -> participant.erasureBlockers(account).stream())
			.map(ErasureBlocker::reason).toList();
	}

	private String param(String type, UUID account, String name) {
		return this.jdbc.sql("SELECT params ->> :name FROM notification.notification WHERE type = :type AND account_id = :account")
			.param("name", name).param("type", type).param("account", account).query(String.class).single();
	}

	private long notices(String type, UUID account) {
		return this.jdbc.sql("SELECT count(*) FROM notification.notification WHERE type = :type AND account_id = :account")
			.param("type", type).param("account", account).query(Long.class).single();
	}

	private long openTodos(String key, UUID account) {
		return this.jdbc.sql("""
				SELECT count(*) FROM notification.todo WHERE todo_key = :key AND account_id = :account AND closed_at IS NULL
				""").param("key", key).param("account", account).query(Long.class).single();
	}

	private void awaitListeners() {
		await().atMost(Duration.ofSeconds(15))
			.until(() -> count("SELECT count(*) FROM platform.event_publication WHERE completion_date IS NULL") == 0);
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

	private String text(String sql) {
		return this.jdbc.sql(sql).query(String.class).single();
	}

	private RequestPostProcessor as(UUID account) {
		Role role = account.equals(this.lan) ? Role.CUSTOMER : account.equals(this.hung) ? Role.MENTOR : Role.STUDENT;
		return IdentityTestSupport.signedIn(this.sessions, account, role, this.clock.instant());
	}

}
