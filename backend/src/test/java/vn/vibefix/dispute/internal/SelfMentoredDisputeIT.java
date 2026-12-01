package vn.vibefix.dispute.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import vn.vibefix.identity.AccountAdministration;
import vn.vibefix.identity.internal.AdministratorTestSupport;
import vn.vibefix.identity.internal.AdministratorTestSupport.Administrator;
import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.shared.ApiException;
import vn.vibefix.support.HeldCrewJob;
import vn.vibefix.support.IntegrationTest;

/**
 * Story 25.7, part c (FR-52 to FR-54, FR-59, AD-47 exception 7, B-05 a, B-08, AD-20, AD-31): a Dispute of a
 * Self-mentored Job. Its sides are the Customer and the Crew. The Customer or an active member opens it, a member only
 * while a Milestone is Held. The Crew side is fixed and stored at the opening: the counted active members
 * who would be split parties of the Held Milestone, every counted member where none would be, and nobody when no member
 * counts (R72). The Crew's one statement is the opener's reason or,
 * when the Customer opened, the first member's answer, and the whole side reads both. The other side is never the
 * opener's own account. The grant reads the Crew Chat in place of the Job Chat, and the Evidence Package names who
 * handed over and why a handover was returned. A normal Job is as it was.
 */
class SelfMentoredDisputeIT extends IntegrationTest {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private ApplicationContext context;

	@Autowired
	private TransactionTemplate transactions;

	@Autowired
	private Disputes disputes;

	@Autowired
	private AccountAdministration accounts;

	@Autowired
	private DisputePersonalData personalData;

	private HeldCrewJob world;

	private UUID job;

	private UUID lan;

	private UUID vy;

	private UUID minh;

	/** {@link HeldCrewJob} with the Customer as its Mentor: Vy and Minh active since before the Held Milestone's funding. */
	@BeforeEach
	void aSelfMentoredJobWithAHeldMilestoneAndTwoMembers() {
		this.world = HeldCrewJob.create(this.jdbc, this.clock.instant());
		this.job = this.world.job();
		this.lan = this.world.lan();
		this.vy = this.world.vy();
		this.minh = this.world.minh();
		selfMentored(this.job);
	}

	@Test
	void aMemberOpensADisputeAndTheCustomerIsTheOtherSide() throws Exception {
		read(this.vy).andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("CREW"))
			.andExpect(jsonPath("$.canOpen").value(true));

		open(this.vy).andExpect(status().isCreated())
			.andExpect(jsonPath("$.open.openedBy").value("CREW"))
			.andExpect(jsonPath("$.open.mine").value(true))
			.andExpect(jsonPath("$.open.concern").value("HELD_MILESTONE"))
			.andExpect(jsonPath("$.open.canState").value(false))
			.andExpect(jsonPath("$.canOpen").value(false));
		UUID dispute = dispute();

		assertThat(text("SELECT (frozen_at IS NOT NULL)::text FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("true");
		assertThat(text("SELECT self_mentored::text FROM dispute.dispute WHERE id = '" + dispute + "'")).isEqualTo("true");
		assertThat(side(dispute)).containsExactlyInAnyOrder(this.vy, this.minh);
		// The other side is the Customer, once, and the rest of the Crew side hears of it; never the opener.
		assertThat(notices("dispute.dispute_opened", this.lan)).isOne();
		assertThat(notices("dispute.dispute_opened", this.minh)).isOne();
		assertThat(notices("dispute.dispute_opened", this.vy)).isZero();
		assertThat(openTodos(this.lan)).isOne();
		assertThat(openTodos(this.vy) + openTodos(this.minh)).as("the Crew's statement is the opener's reason").isZero();

		// The whole Crew side reads the Dispute; none of it states again, and a second Dispute is refused.
		read(this.minh).andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("CREW"))
			.andExpect(jsonPath("$.selfMentored").value(true))
			.andExpect(jsonPath("$.onSide").value(true))
			.andExpect(jsonPath("$.open.mine").value(true))
			.andExpect(jsonPath("$.open.reason").value("Khách không nghiệm thu giai đoạn 1"))
			.andExpect(jsonPath("$.open.canState").value(false));
		state(this.minh).andExpect(status().isForbidden()).andExpect(jsonPath("$.reason").value("NOT_THE_OTHER_SIDE"));
		open(this.minh).andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("DISPUTE_ALREADY_OPEN"));

		read(this.lan).andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("CUSTOMER"))
			.andExpect(jsonPath("$.open.mine").value(false))
			.andExpect(jsonPath("$.open.canState").value(true));
		state(this.lan).andExpect(status().isOk())
			.andExpect(jsonPath("$.open.canState").value(false))
			.andExpect(jsonPath("$.open.statements[0].side").value("CUSTOMER"))
			.andExpect(jsonPath("$.open.statements[0].mine").value(true));
		assertThat(openTodos(this.lan)).isZero();
		read(this.vy).andExpect(jsonPath("$.open.statements[0].side").value("CUSTOMER"))
			.andExpect(jsonPath("$.open.statements[0].mine").value(false))
			.andExpect(jsonPath("$.open.statements[0].text").value("Bản bàn giao chưa đạt tiêu chí 1."));
	}

	@Test
	void theCustomerOpensAndTheFirstMemberToAnswerWritesTheCrewsStatement() throws Exception {
		open(this.lan).andExpect(status().isCreated())
			.andExpect(jsonPath("$.open.openedBy").value("CUSTOMER"))
			.andExpect(jsonPath("$.open.mine").value(true));
		UUID dispute = dispute();

		assertThat(side(dispute)).containsExactlyInAnyOrder(this.vy, this.minh);
		// The other side is the Crew side, never the opener's own account, who is the Job's Mentor too.
		for (UUID member : List.of(this.vy, this.minh)) {
			assertThat(notices("dispute.dispute_opened", member)).isOne();
			assertThat(openTodos(member)).isOne();
		}
		assertThat(notices("dispute.dispute_opened", this.lan)).isZero();
		assertThat(openTodos(this.lan)).isZero();
		assertThat(text("SELECT DISTINCT role FROM notification.todo WHERE todo_key = 'dispute.submit_statement'"))
			.isEqualTo("CREW");

		read(this.vy).andExpect(jsonPath("$.open.mine").value(false)).andExpect(jsonPath("$.open.canState").value(true));
		state(this.lan).andExpect(status().isForbidden()).andExpect(jsonPath("$.reason").value("NOT_THE_OTHER_SIDE"));
		state(this.vy).andExpect(status().isOk())
			.andExpect(jsonPath("$.open.canState").value(false))
			.andExpect(jsonPath("$.open.statements[0].side").value("CREW"))
			.andExpect(jsonPath("$.open.statements[0].mine").value(true));
		// One statement for the side: the other member's to-do closes, and they read it as their side's.
		assertThat(openTodos(this.vy) + openTodos(this.minh)).isZero();
		state(this.minh).andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("STATEMENT_ALREADY_SENT"));
		read(this.minh).andExpect(jsonPath("$.open.canState").value(false))
			.andExpect(jsonPath("$.open.statements[0].mine").value(true));
		read(this.lan).andExpect(jsonPath("$.open.statements[0].side").value("CREW"))
			.andExpect(jsonPath("$.open.statements[0].mine").value(false));
	}

	@Test
	void theCrewSideIsFixedAtTheOpening() throws Exception {
		open(this.lan).andExpect(status().isCreated());
		UUID dispute = dispute();

		// A member who joins afterwards is not on it: they see that a Dispute is open, and nothing either side wrote.
		UUID an = joined();
		read(an).andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("CREW"))
			.andExpect(jsonPath("$.onSide").value(false))
			.andExpect(jsonPath("$.open.mine").value(false))
			.andExpect(jsonPath("$.open.reason").value(""))
			.andExpect(jsonPath("$.open.canState").value(false))
			.andExpect(jsonPath("$.open.statements").isEmpty());
		state(an).andExpect(status().isNotFound());
		// One who leaves stays on it, and acts in any Crew state; they open none.
		released(this.vy);
		assertThat(side(dispute)).containsExactlyInAnyOrder(this.vy, this.minh);
		read(this.vy).andExpect(status().isOk()).andExpect(jsonPath("$.open.canState").value(true))
			.andExpect(jsonPath("$.open.reason").value("Khách không nghiệm thu giai đoạn 1"));
		open(this.vy).andExpect(status().isForbidden()).andExpect(jsonPath("$.reason").value("ACTIVE_MEMBER_ONLY"));
		// While it is open, a side of it cannot be erased.
		assertThat(this.personalData.erasureBlockers(this.vy)).extracting(blocker -> blocker.jobId()).containsExactly(this.job);
		assertThat(this.personalData.erasureBlockers(an)).isEmpty();
		state(this.vy).andExpect(status().isOk()).andExpect(jsonPath("$.open.statements[0].side").value("CREW"));
	}

	/**
	 * The second review's M1: the opener is judged again under the Job lock. A member who left in between opens none,
	 * and nothing is written: no Dispute, no Crew side, no freeze. That the side is empty with nobody counted is
	 * {@code withNoActiveMemberNobodyIsOnTheCrewSide}'s.
	 */
	@Test
	void aMemberWhoLeftSinceTheirRoleWasReadOpensNoDispute() throws Exception {
		released(this.vy);
		released(this.minh);

		assertThatThrownBy(() -> this.transactions
			.execute(status -> this.disputes.open(this.job, this.vy, Disputes.Side.CREW, "Khách không nghiệm thu")))
			.isInstanceOf(ApiException.class)
			.hasMessageContaining("ACTIVE_MEMBER_ONLY");
		assertThat(count("SELECT count(*) FROM dispute.dispute WHERE job_id = '" + this.job + "'")).isZero();
		assertThat(count("SELECT count(*) FROM dispute.crew_side")).isZero();
		assertThat(text("SELECT (frozen_at IS NULL)::text FROM job.job WHERE id = '" + this.job + "'")).isEqualTo("true");
	}

	/** B-08: with a member who counts, the side is the counted members only; one who left since the funding is not on it. */
	@Test
	void aLeaverIsNotOnTheSideWhileAMemberCounts() throws Exception {
		released(this.minh);

		open(this.lan).andExpect(status().isCreated());
		assertThat(side(dispute())).containsExactly(this.vy);
		assertThat(openTodos(this.minh)).isZero();
		assertThat(notices("dispute.dispute_opened", this.minh)).isZero();
		read(this.minh).andExpect(status().isNotFound());
	}

	/** With none open, the Crew side of the last decided Dispute still reads its decision, and no newer one. */
	@Test
	void theSideOfADecidedDisputeReadsItsDecisionAndNoNewerDispute() throws Exception {
		open(this.lan).andExpect(status().isCreated());
		UUID first = dispute();
		this.jdbc.sql("UPDATE dispute.dispute SET status = 'DECIDED', decided_at = :at WHERE id = :id")
			.param("at", Timestamp.from(this.clock.instant())).param("id", first).update();
		this.jdbc.sql("""
				INSERT INTO dispute.decision (dispute_id, next_state, reasoning, decided_at)
				VALUES (:id, 'CONTINUE', 'Hai bên tiếp tục theo thỏa thuận', :at)
				""").param("id", first).param("at", Timestamp.from(this.clock.instant())).update();
		this.jdbc.sql("UPDATE job.job SET frozen_at = NULL WHERE id = :id").param("id", this.job).update();
		this.jdbc.sql("DELETE FROM timers.frozen_job WHERE job_id = :id").param("id", this.job).update();
		released(this.vy);

		read(this.vy).andExpect(status().isOk())
			.andExpect(jsonPath("$.open").doesNotExist())
			.andExpect(jsonPath("$.decided.id").value(first.toString()))
			.andExpect(jsonPath("$.decided.reasoning").value("Hai bên tiếp tục theo thỏa thuận"))
			.andExpect(jsonPath("$.canOpen").value(false));
		// A newer Dispute has its own side: Minh, who still counts.
		this.clock.advance(Duration.ofMinutes(1));
		open(this.minh).andExpect(status().isCreated());
		read(this.vy).andExpect(status().isNotFound());
		state(this.vy).andExpect(status().isNotFound());
	}

	/**
	 * R72 (2026-12-01): a member who left before the Held Milestone was accepted has no part of it, so with no active
	 * member nobody is on the Crew side: those who left are not asked, not told and read nothing.
	 */
	@Test
	void withNoActiveMemberNobodyIsOnTheCrewSide() throws Exception {
		released(this.vy);
		released(this.minh);
		// A member who left opens none, and without a Dispute reads none.
		read(this.vy).andExpect(status().isNotFound());
		open(this.vy).andExpect(status().isNotFound());

		open(this.lan).andExpect(status().isCreated());
		UUID dispute = dispute();
		assertThat(side(dispute)).isEmpty();
		assertThat(openTodos(this.vy)).isZero();
		assertThat(notices("dispute.dispute_opened", this.vy)).isZero();
		read(this.vy).andExpect(status().isNotFound());
		state(this.vy).andExpect(status().isNotFound());
	}

	/**
	 * M-09 with R72: a member picked after the Held Milestone's handover was sent has no part of it, and is not on the
	 * side of those who have. They neither open the Dispute nor write the Crew's one statement.
	 */
	@Test
	void aMemberPickedAfterTheHandoverIsNotOnTheSideOfThoseWithAPart() throws Exception {
		handedOver();
		this.clock.advance(Duration.ofMinutes(1));
		UUID an = joined();

		assertThatThrownBy(() -> this.transactions
			.execute(status -> this.disputes.open(this.job, an, Disputes.Side.CREW, "Tôi muốn dừng công việc")))
			.isInstanceOf(ApiException.class)
			.hasMessageContaining("ACTIVE_MEMBER_ONLY");
		assertThat(count("SELECT count(*) FROM dispute.dispute WHERE job_id = '" + this.job + "'")).isZero();

		open(this.lan).andExpect(status().isCreated());
		assertThat(side(dispute())).containsExactlyInAnyOrder(this.vy, this.minh);
		assertThat(openTodos(an)).isZero();
		assertThat(notices("dispute.dispute_opened", an)).isZero();
	}

	/** Where no member who counts has a part of the Held Milestone, the members who count are heard all the same. */
	@Test
	void whereNoMemberHasAPartTheMembersWhoCountAreTheSide() throws Exception {
		handedOver();
		released(this.vy);
		released(this.minh);
		this.clock.advance(Duration.ofMinutes(1));
		UUID an = joined();

		open(this.lan).andExpect(status().isCreated());
		assertThat(side(dispute())).containsExactly(an);
		assertThat(openTodos(an)).isOne();
	}

	@Test
	void aMemberOpensOnlyWhileAMilestoneIsHeld() throws Exception {
		this.jdbc.sql("""
				UPDATE job.milestone SET state = 'ACCEPTED', submitted_at = :at, handover_id = :handover, accepted_at = :at
				WHERE id = :id
				""").param("at", Timestamp.from(this.clock.instant())).param("handover", UUID.randomUUID())
			.param("id", this.world.milestone()).update();

		read(this.vy).andExpect(status().isOk()).andExpect(jsonPath("$.canOpen").value(false));
		open(this.vy).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.reason").value("NO_HELD_MILESTONE"));
		assertThat(count("SELECT count(*) FROM dispute.dispute WHERE job_id = '" + this.job + "'")).isZero();
		// The Customer's is about the Job's next state, with the active members as the other side.
		read(this.lan).andExpect(jsonPath("$.canOpen").value(true));
		open(this.lan).andExpect(status().isCreated()).andExpect(jsonPath("$.open.concern").value("NEXT_STATE"));
		assertThat(side(dispute())).containsExactlyInAnyOrder(this.vy, this.minh);
	}

	/** AD-19: a lock of the Customer ensures a Dispute by the System, with the Crew as the other side. */
	@Test
	void aSystemDisputeAsksBothTheCustomerAndTheCrew() throws Exception {
		Boolean opened = this.transactions.execute(status -> this.disputes.openForSystem(this.job));
		assertThat(opened).isTrue();
		UUID dispute = dispute();

		assertThat(side(dispute)).containsExactlyInAnyOrder(this.vy, this.minh);
		for (UUID told : List.of(this.lan, this.vy, this.minh)) {
			assertThat(notices("dispute.dispute_opened", told)).isOne();
			assertThat(openTodos(told)).isOne();
		}
		state(this.minh).andExpect(status().isOk()).andExpect(jsonPath("$.open.statements[0].side").value("CREW"));
		assertThat(openTodos(this.vy)).as("the Crew's one statement is written").isZero();
		assertThat(openTodos(this.lan)).isOne();
		state(this.lan).andExpect(status().isOk()).andExpect(jsonPath("$.open.statements.length()").value(2));
	}

	/**
	 * FR-59, AD-19: the real lock of the Customer, who is the Mentor too. The System's Dispute fixes the Crew side and
	 * asks its statement; the members are told of the Dispute once.
	 */
	@Test
	void aLockOfTheCustomerFixesTheCrewSideAndAsksItsStatement() throws Exception {
		Administrator ha = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương");
		RequestPostProcessor admin = IdentityTestSupport.signedIn(this.sessions, ha.accountId(), Role.ADMINISTRATOR,
				this.clock.instant());

		this.mvc.perform(post("/api/v1/admin/users/" + this.lan + "/lock").with(admin).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Vi phạm quy tắc\"}"))
			.andExpect(status().isOk());
		await().atMost(Duration.ofSeconds(15))
			.until(() -> count("SELECT count(*) FROM dispute.dispute WHERE job_id = '" + this.job + "'") == 1);
		UUID dispute = dispute();

		assertThat(text("SELECT opened_by FROM dispute.dispute WHERE id = '" + dispute + "'")).isEqualTo("SYSTEM");
		assertThat(side(dispute)).containsExactlyInAnyOrder(this.vy, this.minh);
		for (UUID member : List.of(this.vy, this.minh)) {
			assertThat(notices("dispute.dispute_opened", member)).isOne();
			assertThat(openTodos(member)).isOne();
		}
		state(this.vy).andExpect(status().isOk()).andExpect(jsonPath("$.open.statements[0].side").value("CREW"));
		assertThat(openTodos(this.minh)).isZero();
	}

	@Test
	void theGrantReadsTheCrewChatAndThePackageNamesWhoHandedOver() throws Exception {
		Administrator ha = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương");
		RequestPostProcessor admin = IdentityTestSupport.signedIn(this.sessions, ha.accountId(), Role.ADMINISTRATOR,
				this.clock.instant());
		Timestamp at = Timestamp.from(this.clock.instant().minus(Duration.ofDays(2)));
		message(chat("CREW"), "Mình bàn giao lại sau khi sửa theo lý do khách nêu.", at);
		returnedHandover();
		open(this.vy).andExpect(status().isCreated());
		UUID dispute = dispute();

		this.mvc.perform(post("/api/v1/admin/disputes/" + dispute + "/take").with(admin).with(csrf()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.openedBy").value("CREW"))
			.andExpect(jsonPath("$.selfMentored").value(true))
			.andExpect(jsonPath("$.crewSide").value(2))
			.andExpect(jsonPath("$.evidenceReadable").value(true));
		// The two sides talk in the Crew Chat: the grant reads it, in place of the Job Chat.
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/crew-chat/messages").with(admin))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Mình bàn giao lại sau khi sửa")));
		assertThat(text("SELECT items::text FROM chat.admin_read_grant WHERE reason_id = '" + dispute + "'"))
			.contains("CREW_CHAT").doesNotContain("JOB_CHAT");
		this.mvc.perform(get("/api/v1/admin/disputes/" + dispute + "/evidence/criteria").with(admin))
			.andExpect(status().isOk())
			// The member's name as an Administrator reads any account's.
			.andExpect(jsonPath("$[0].handedOverByName").value(this.accounts.names(Set.of(this.vy)).get(this.vy)))
			.andExpect(jsonPath("$[0].returned").value(true))
			.andExpect(jsonPath("$[0].returnReason").value("Chưa chạy được trên máy của tôi"))
			.andExpect(jsonPath("$[0].daysLate").value(2));
	}

	@Test
	void aNormalJobIsAsItWas() throws Exception {
		HeldCrewJob normal = HeldCrewJob.create(this.jdbc, this.clock.instant());
		String address = "/api/v1/boards/" + normal.job();

		this.mvc.perform(get(address + "/dispute").with(as(normal.vy()))).andExpect(status().isOk())
			.andExpect(jsonPath("$.audience").value("CREW"))
			.andExpect(jsonPath("$.canOpen").value(false));
		this.mvc.perform(post(address + "/disputes").with(as(normal.vy())).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"reason\":\"Khách không nghiệm thu\"}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.reason").value("MENTOR_ONLY"));
		this.mvc.perform(post(address + "/disputes").with(as(normal.lan())).with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"reason\":\"Giai đoạn 1 chưa đạt tiêu chí\"}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.open.openedBy").value("CUSTOMER"));
		UUID dispute = this.jdbc.sql("SELECT id FROM dispute.dispute WHERE job_id = :job").param("job", normal.job())
			.query(UUID.class).single();

		assertThat(text("SELECT self_mentored::text FROM dispute.dispute WHERE id = '" + dispute + "'")).isEqualTo("false");
		assertThat(side(dispute)).isEmpty();
		assertThat(notices("dispute.dispute_opened", normal.hung())).isOne();
		assertThat(notices("dispute.dispute_opened", normal.vy())).isZero();
		assertThat(openTodos(normal.hung())).isOne();
		// The Crew reads that a Dispute is open, and no statement.
		this.mvc.perform(post(address + "/dispute/statement").with(as(normal.vy())).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"Bên nhóm\"}")).andExpect(status().isNotFound());
		this.mvc.perform(get(address + "/dispute").with(as(normal.vy()))).andExpect(status().isOk())
			.andExpect(jsonPath("$.selfMentored").value(false))
			.andExpect(jsonPath("$.onSide").value(false))
			.andExpect(jsonPath("$.open.statements").isEmpty());
	}

	/**
	 * FR-54, AD-47 exception 7 (confirmed by the author on 2026-12-01): the decision is told to the Customer and to the
	 * Crew side fixed at the opening, and to nobody else who is or was on the Crew. A member picked after the Dispute
	 * froze the Job is no party of the release it decides (the money check's M-09).
	 */
	@Test
	void theDecisionIsToldToTheCustomerAndTheCrewSideAndToNobodyElseOfTheCrew() throws Exception {
		Administrator ha = AdministratorTestSupport.create(this.context, "ha.phuong@vibefix.test", "Hà Phương");
		// An was a member and left before the Dispute: on no side while members count.
		UUID an = joined();
		released(an);
		this.clock.advance(Duration.ofMinutes(1));
		open(this.vy).andExpect(status().isCreated());
		UUID dispute = dispute();
		assertThat(side(dispute)).containsExactlyInAnyOrder(this.vy, this.minh);
		state(this.lan).andExpect(status().isOk());
		this.clock.advance(Duration.ofMinutes(1));
		// Since the opening Bình joined and Minh left: Bình is a member and on no side, Minh is on the side and gone.
		UUID binh = joined();
		released(this.minh);
		RequestPostProcessor admin = IdentityTestSupport.signedIn(this.sessions, ha.accountId(), Role.ADMINISTRATOR,
				this.clock.instant());
		this.mvc.perform(post("/api/v1/admin/disputes/" + dispute + "/take").with(admin).with(csrf()))
			.andExpect(status().isOk());

		this.mvc.perform(post("/api/v1/admin/disputes/" + dispute + "/decision").with(admin).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"releaseVnd\":" + HeldCrewJob.PRICE + ",\"refundVnd\":0,\"nextState\":\"CANCEL\","
					+ "\"reasoning\":\"Nhóm đã làm xong giai đoạn\",\"stepUpCode\":\""
					+ AdministratorTestSupport.code(ha, this.clock.instant()) + "\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("DECIDED"))
			.andExpect(jsonPath("$.execution.status").value("DONE"));

		assertThat(notices("dispute.dispute_decided", this.lan)).isOne();
		assertThat(notices("dispute.dispute_decided", this.vy)).as("on the side").isOne();
		assertThat(notices("dispute.dispute_decided", this.minh)).as("on the side, though gone").isOne();
		assertThat(notices("dispute.dispute_decided", binh)).as("joined after the opening, on no side").isZero();
		assertThat(notices("dispute.dispute_decided", an)).as("left before the opening, on no side").isZero();
		assertThat(this.jdbc.sql("""
				SELECT p.party_account_id FROM job.milestone_split_party p JOIN job.milestone_split s ON s.id = p.split_id
				WHERE s.job_id = :job
				""").param("job", this.job).query(UUID.class).list())
			.as("the members when the Dispute froze the Job: Minh left after it and keeps his part, An left before it and"
					+ " has none (R72), and Bình joined after it (M-09)")
			.containsExactlyInAnyOrder(this.vy, this.minh);
	}

	private void selfMentored(UUID jobId) {
		this.jdbc.sql("""
				UPDATE job.job SET self_mentored = TRUE, self_mentored_notice_version = '1.0',
				    mentor_account_id = customer_account_id, selected_application_id = NULL WHERE id = :id
				""").param("id", jobId).update();
	}

	/** One more member, who signs now. */
	private UUID joined() {
		UUID an = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :student, 'ACTIVE', :at, :at, now())
				""").param("id", UUID.randomUUID()).param("job", this.job).param("student", an)
			.param("at", Timestamp.from(this.clock.instant())).update();
		return an;
	}

	/** The Held Milestone waits for the Customer's decision on a handover sent now. */
	private void handedOver() {
		this.jdbc.sql("""
				UPDATE job.milestone SET state = 'SUBMITTED', submitted_at = :at, handover_sent_at = :at, handover_id = :handover
				WHERE id = :id
				""").param("at", Timestamp.from(this.clock.instant())).param("handover", UUID.randomUUID())
			.param("id", this.world.milestone()).update();
	}

	/** The member's row as a leave releases it: they were active until now. */
	private void released(UUID member) {
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				UPDATE job.crew_row SET status = 'RELEASED', released_at = :now, released_reason = 'LEFT', window_end = :now
				WHERE job_id = :job AND member_account_id = :member
				""").param("now", now).param("job", this.job).param("member", member).update();
	}

	/** Vy's handover of the Held Milestone, two days late, which the Customer returned with a reason. */
	private void returnedHandover() {
		Timestamp at = Timestamp.from(this.clock.instant().minus(Duration.ofDays(1)));
		this.jdbc.sql("""
				INSERT INTO delivery.handover (id, job_id, product_id, milestone_id, milestone_number, milestone_title, round,
				    mentor_account_id, status, job_version, transition_id, check_by, created_at, voided_at, days_late, returned,
				    returned_by_account_id, return_reason)
				VALUES (:id, :job, :product, :milestone, 1, 'Giai đoạn 1', 1, :member, 'VOIDED', 5, :transition, :at, :at, :at, 2,
				    TRUE, :customer, 'Chưa chạy được trên máy của tôi')
				""").param("id", UUID.randomUUID()).param("job", this.job).param("product", this.world.product())
			.param("milestone", this.world.milestone()).param("member", this.vy).param("transition", UUID.randomUUID())
			.param("at", at).param("customer", this.lan).update();
	}

	private UUID chat(String kind) {
		UUID chat = UUID.randomUUID();
		this.jdbc.sql("INSERT INTO chat.chat (id, job_id, product_id, kind, opened_at) VALUES (:id, :job, :product, :kind, now())")
			.param("id", chat).param("job", this.job).param("product", this.world.product()).param("kind", kind).update();
		return chat;
	}

	private void message(UUID chat, String body, Timestamp at) {
		this.jdbc.sql("INSERT INTO chat.message (id, chat_id, author_account_id, body, sent_at) VALUES (:id, :chat, :author, :body, :at)")
			.param("id", UUID.randomUUID()).param("chat", chat).param("author", this.vy).param("body", body).param("at", at)
			.update();
	}

	private ResultActions read(UUID account) throws Exception {
		return this.mvc.perform(get("/api/v1/boards/" + this.job + "/dispute").with(as(account)));
	}

	private ResultActions open(UUID account) throws Exception {
		return this.mvc.perform(post("/api/v1/boards/" + this.job + "/disputes").with(as(account)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Khách không nghiệm thu giai đoạn 1\"}"));
	}

	private ResultActions state(UUID account) throws Exception {
		return this.mvc.perform(post("/api/v1/boards/" + this.job + "/dispute/statement").with(as(account)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"Bản bàn giao chưa đạt tiêu chí 1.\"}"));
	}

	private UUID dispute() {
		return this.jdbc.sql("SELECT id FROM dispute.dispute WHERE job_id = :job").param("job", this.job).query(UUID.class)
			.single();
	}

	private List<UUID> side(UUID dispute) {
		return this.jdbc.sql("SELECT member_account_id FROM dispute.crew_side WHERE dispute_id = :id").param("id", dispute)
			.query(UUID.class).list();
	}

	private long notices(String type, UUID account) {
		await().atMost(Duration.ofSeconds(15))
			.until(() -> count("SELECT count(*) FROM platform.event_publication WHERE completion_date IS NULL") == 0);
		return this.jdbc.sql("SELECT count(*) FROM notification.notification WHERE type = :type AND account_id = :account")
			.param("type", type).param("account", account).query(Long.class).single();
	}

	private long openTodos(UUID account) {
		return this.jdbc.sql("""
				SELECT count(*) FROM notification.todo
				WHERE todo_key = 'dispute.submit_statement' AND account_id = :account AND closed_at IS NULL
				""").param("account", account).query(Long.class).single();
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

	private String text(String sql) {
		return this.jdbc.sql(sql).query(String.class).single();
	}

	private RequestPostProcessor as(UUID account) {
		return IdentityTestSupport.signedIn(this.sessions, account, Role.CUSTOMER, this.clock.instant());
	}

}
