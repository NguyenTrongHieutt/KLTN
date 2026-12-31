package vn.vibefix.job.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import com.jayway.jsonpath.JsonPath;

import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.job.JobFreezes;
import vn.vibefix.job.MilestoneFunding;
import vn.vibefix.job.MilestoneHandovers;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestPeople;
import vn.vibefix.timers.internal.DeadlinePoller;

/**
 * FR-48, AD-7, AD-33: a held Milestone due on 20/01 reminds the Mentor and the active Crew on 19/01 at
 * 00:00 Vietnam time and is flagged overdue on 21/01 at 00:00, telling the three sides; the flag moves no
 * state and no money. A handover first leaves both obsolete, and a Change Request to a later date clears
 * the flag and schedules a new pair.
 */
class OverdueIT extends IntegrationTest {

	private static final LocalDate DUE = LocalDate.parse("2026-01-20");

	private static final LocalDate NEW_DUE = LocalDate.parse("2026-02-10");

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private DueDates dueDates;

	@Autowired
	private DeadlinePoller poller;

	@Autowired
	private MilestoneHandovers handovers;

	@Autowired
	private MilestoneFunding funding;

	@Autowired
	private JobFreezes freezes;

	@Autowired
	private TransactionTemplate transactions;

	private UUID lan;

	private UUID hung;

	private UUID vy;

	private UUID milestone;

	@Test
	void aFundedMilestoneIsRemindedThenFlaggedOverdueWithoutMovingAnything() throws Exception {
		UUID job = world();
		this.dueDates.schedule(job, this.milestone);
		assertThat(dueAt("job.milestone_due_soon")).isEqualTo(Instant.parse("2026-01-18T17:00:00Z"));
		assertThat(dueAt("job.milestone_overdue")).isEqualTo(Instant.parse("2026-01-20T17:00:00Z"));

		this.clock.setInstant(Instant.parse("2026-01-19T03:00:00Z"));
		this.poller.runDue();
		assertThat(notifications(job, "job.milestone_due_soon")).isEqualTo(2);
		assertThat(notifications(job, "job.milestone_due_soon", this.lan)).isZero();
		assertThat(notifications(job, "job.milestone_overdue")).isZero();

		this.clock.setInstant(Instant.parse("2026-01-21T03:00:00Z"));
		this.poller.runDue();
		assertThat(notifications(job, "job.milestone_overdue")).isEqualTo(3);
		assertThat(text("SELECT state FROM job.milestone WHERE id = '" + this.milestone + "'")).isEqualTo("FUNDED");
		assertThat(count("SELECT count(*) FROM job.milestone WHERE id = '" + this.milestone + "' AND overdue_since IS NOT NULL"))
			.isEqualTo(1);
		assertThat(count("SELECT count(*) FROM payment.refund WHERE milestone_id = '" + this.milestone + "'")).isZero();
		this.mvc.perform(get("/api/v1/boards/" + job + "/progress").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.milestones[0].state").value("FUNDED"))
			.andExpect(jsonPath("$.milestones[0].overdueSince").value("2026-01-20T17:00:00Z"));
		assertThat(text("SELECT state FROM job.job WHERE id = '" + job + "'")).isEqualTo("ACTIVE");
	}

	@Test
	void aHandoverFirstLeavesBothObsolete() throws Exception {
		UUID job = world();
		this.dueDates.schedule(job, this.milestone);
		this.jdbc.sql("""
				UPDATE job.milestone SET state = 'SUBMITTED', submitted_at = now(), handover_id = :handover WHERE id = :id
				""").param("id", this.milestone).param("handover", UUID.randomUUID()).update();
		this.clock.setInstant(Instant.parse("2026-01-21T03:00:00Z"));
		this.poller.runDue();
		assertThat(notifications(job, "job.milestone_due_soon")).isZero();
		assertThat(notifications(job, "job.milestone_overdue")).isZero();
		assertThat(count("SELECT count(*) FROM timers.deadline WHERE subject_id = '" + this.milestone
				+ "' AND status = 'OBSOLETE'")).isEqualTo(2);
		assertThat(count("SELECT count(*) FROM job.milestone WHERE id = '" + this.milestone + "' AND overdue_since IS NULL"))
			.isEqualTo(1);
	}

	@Test
	void aChangeRequestToALaterDateClearsTheFlagAndSchedulesANewPair() throws Exception {
		UUID job = world();
		this.dueDates.schedule(job, this.milestone);
		this.clock.setInstant(Instant.parse("2026-01-21T03:00:00Z"));
		this.poller.runDue();
		assertThat(count("SELECT count(*) FROM job.milestone WHERE id = '" + this.milestone + "' AND overdue_since IS NOT NULL"))
			.isEqualTo(1);

		String body = """
				{"description":"Cần thêm thời gian","impact":"Thêm ba tuần","items":[{"milestoneId":"%s","newDueOn":"%s"}],
				 "version":%d}
				""".formatted(this.milestone, NEW_DUE, version(job));
		this.mvc.perform(post("/api/v1/boards/" + job + "/change-requests").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content(body)).andExpect(status().isCreated());
		String request = JsonPath.read(this.mvc.perform(get("/api/v1/boards/" + job + "/change-requests")
			.with(as(this.lan, Role.CUSTOMER))).andReturn().getResponse().getContentAsString(), "$.open.id");
		command(this.lan, Role.CUSTOMER, request, "approve", job).andExpect(status().isOk());
		command(this.hung, Role.MENTOR, request, "confirm", job).andExpect(status().isOk());

		assertThat(count("SELECT count(*) FROM job.milestone WHERE id = '" + this.milestone + "' AND overdue_since IS NULL"))
			.isEqualTo(1);
		assertThat(count("SELECT count(*) FROM timers.deadline WHERE subject_id = '" + this.milestone + "' AND generation = '"
				+ NEW_DUE + "' AND status = 'PENDING'")).isEqualTo(2);
		this.mvc.perform(get("/api/v1/boards/" + job + "/progress").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].dueOn").value(NEW_DUE.toString()))
			.andExpect(jsonPath("$.milestones[0].overdueSince").doesNotExist());
	}

	/**
	 * FR-87, AD-48 (Story 25.1): a revision requested on 22/01, after the due date of 20/01, moves the due date to
	 * 27/01. The pair that waited for 20/01 ends obsolete without flagging anything, the three sides are told, and the
	 * Milestone is reminded and flagged on the new date as it would have been on the first.
	 */
	@Test
	void aRevisionAfterTheDueDateLeavesTheOldPairObsoleteAndFlagsOnTheNewDate() throws Exception {
		UUID job = world();
		this.dueDates.schedule(job, this.milestone);
		UUID handover = submitted();
		this.clock.setInstant(Instant.parse("2026-01-22T03:00:00Z"));

		this.handovers.requestRevision(job, this.milestone, this.lan, version(job), handover, 1);

		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + this.milestone + "'")).isEqualTo("2026-01-27");
		assertThat(notifications(job, "job.milestone_rework_due")).isEqualTo(3);
		this.poller.runDue();
		assertThat(count("SELECT count(*) FROM timers.deadline WHERE subject_id = '" + this.milestone
				+ "' AND generation = '2026-01-20' AND status = 'OBSOLETE'")).isEqualTo(2);
		assertThat(count("SELECT count(*) FROM timers.deadline WHERE subject_id = '" + this.milestone
				+ "' AND generation = '2026-01-27' AND status = 'PENDING'")).isEqualTo(2);
		assertThat(notifications(job, "job.milestone_overdue")).isZero();
		assertThat(count("SELECT count(*) FROM job.milestone WHERE id = '" + this.milestone + "' AND overdue_since IS NULL"))
			.isEqualTo(1);

		this.clock.setInstant(Instant.parse("2026-01-27T17:00:01Z"));
		this.poller.runDue();
		assertThat(notifications(job, "job.milestone_due_soon")).isEqualTo(2);
		assertThat(notifications(job, "job.milestone_overdue")).isEqualTo(3);
		assertThat(text("SELECT state FROM job.milestone WHERE id = '" + this.milestone + "'")).isEqualTo("REVISION_REQUESTED");
	}

	/**
	 * FR-68, FR-87: a freeze pushed the overdue check of 20/01 back to the end of 30/01. A revision on 18/01 would give
	 * 23/01, which ends earlier than that, so nothing moves: a rework never takes back the time a freeze gave.
	 */
	@Test
	void aReworkNeverShortensTheTimeAFreezeGaveBack() throws Exception {
		UUID job = world();
		this.dueDates.schedule(job, this.milestone);
		this.jdbc.sql("UPDATE timers.deadline SET due_at = :due WHERE kind = 'job.milestone_overdue' AND subject_id = :id")
			.param("due", Timestamp.from(Instant.parse("2026-01-30T17:00:00Z")))
			.param("id", this.milestone)
			.update();
		UUID handover = submitted();
		this.clock.setInstant(Instant.parse("2026-01-18T03:00:00Z"));

		this.handovers.requestRevision(job, this.milestone, this.lan, version(job), handover, 1);

		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + this.milestone + "'")).isEqualTo("2026-01-20");
		assertThat(dueAt("job.milestone_overdue")).isEqualTo(Instant.parse("2026-01-30T17:00:00Z"));
		assertThat(notifications(job, "job.milestone_rework_due")).isZero();
	}

	/**
	 * FR-68, FR-87 (Story 25.1 part 3): a freeze pushed the overdue check of 20/01 back ten days, to the end of 30/01.
	 * A handover nine days after 20/01 ended is on time: its days late count from the time the freeze left.
	 */
	@Test
	void aHandoverBeforeTheTimeAFreezeLeftIsNotLate() throws Exception {
		UUID job = world();
		this.dueDates.schedule(job, this.milestone);
		pushOverdueCheckTo(Instant.parse("2026-01-30T17:00:00Z"));
		this.clock.setInstant(Instant.parse("2026-01-29T18:00:00Z"));

		assertThat(handOver(job).daysLate()).isZero();

		assertThat(text("SELECT days_late || ' ' || first_days_late FROM job.milestone WHERE id = '" + this.milestone + "'"))
			.isEqualTo("0 0");
	}

	/**
	 * FR-68, FR-87 (Story 25.1 part 3): the same pushed-back check has already run, ten hours before the handover. The
	 * flag keeps the check's own due time, so the handover is 1 day late, not the 11 days since 20/01 ended.
	 */
	@Test
	void aHandoverAfterThePushedBackCheckRanIsLateFromThatTime() throws Exception {
		UUID job = world();
		this.dueDates.schedule(job, this.milestone);
		pushOverdueCheckTo(Instant.parse("2026-01-30T17:00:00Z"));
		this.clock.setInstant(Instant.parse("2026-01-31T03:00:00Z"));
		this.poller.runDue();
		assertThat(text("SELECT to_char(overdue_since AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') FROM job.milestone"
				+ " WHERE id = '" + this.milestone + "'")).isEqualTo("2026-01-30T17:00:00Z");

		assertThat(handOver(job).daysLate()).isEqualTo(1);

		assertThat(text("SELECT days_late || ' ' || first_days_late FROM job.milestone WHERE id = '" + this.milestone + "'"))
			.isEqualTo("1 1");
	}

	/**
	 * FR-48, FR-87: a Change Request moves the held Milestone's due date earlier, from 20/01 to 15/01. The check of 15/01
	 * has run, and the check of 20/01 that the request replaced still waits to end obsolete. A handover on 18/01 is 3 days
	 * late: lateness counts from the date in force, never from a date a request replaced.
	 */
	@Test
	void aHandoverAfterAnEarlierDateInForceIsLateFromThatDate() throws Exception {
		UUID job = world();
		this.dueDates.schedule(job, this.milestone);
		String body = """
				{"description":"Cần xong sớm hơn","impact":"Sớm hơn năm ngày","items":[{"milestoneId":"%s","newDueOn":"2026-01-15"}],
				 "version":%d}
				""".formatted(this.milestone, version(job));
		this.mvc.perform(post("/api/v1/boards/" + job + "/change-requests").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content(body)).andExpect(status().isCreated());
		String request = JsonPath.read(this.mvc.perform(get("/api/v1/boards/" + job + "/change-requests")
			.with(as(this.lan, Role.CUSTOMER))).andReturn().getResponse().getContentAsString(), "$.open.id");
		command(this.lan, Role.CUSTOMER, request, "approve", job).andExpect(status().isOk());
		command(this.hung, Role.MENTOR, request, "confirm", job).andExpect(status().isOk());
		this.clock.setInstant(Instant.parse("2026-01-16T03:00:00Z"));
		this.poller.runDue();
		assertThat(text("SELECT to_char(overdue_since AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') FROM job.milestone"
				+ " WHERE id = '" + this.milestone + "'")).isEqualTo("2026-01-15T17:00:00Z");
		assertThat(count("SELECT count(*) FROM timers.deadline WHERE kind = 'job.milestone_overdue' AND subject_id = '"
				+ this.milestone + "' AND generation = '2026-01-20' AND status = 'PENDING'")).as("the replaced check still waits")
			.isEqualTo(1);
		this.clock.setInstant(Instant.parse("2026-01-18T03:00:00Z"));

		assertThat(handOver(job).daysLate()).isEqualTo(3);

		assertThat(text("SELECT days_late || ' ' || first_days_late FROM job.milestone WHERE id = '" + this.milestone + "'"))
			.isEqualTo("3 3");
	}

	/** A freeze's effect on the world's Milestone: its pending overdue check is due at {@code due} instead. */
	private void pushOverdueCheckTo(Instant due) {
		this.jdbc.sql("UPDATE timers.deadline SET due_at = :due WHERE kind = 'job.milestone_overdue' AND subject_id = :id")
			.param("due", Timestamp.from(due))
			.param("id", this.milestone)
			.update();
	}

	/** M2 by the Mentor on the world's Milestone, with a stand-in handover and Handover Commit. */
	private MilestoneHandovers.Submitted handOver(UUID job) {
		return this.handovers.submit(job, this.milestone, this.hung, version(job), UUID.randomUUID(), "a".repeat(40), null);
	}

	/**
	 * FR-68, FR-87 (Story 25.1 part 3): the Milestone is flagged overdue when 20/01 ends, and a Dispute then freezes
	 * the Job from 22/01 to 06/02. No handover is possible meanwhile, so those 15 days never count: a handover on
	 * 07/02 is 3 days late (34 hours before the freeze and 24 after it), not 18.
	 */
	@Test
	void theTimeAJobWasFrozenAfterTheFlagNeverCountsAsLate() throws Exception {
		UUID job = world();
		this.dueDates.schedule(job, this.milestone);
		this.clock.setInstant(Instant.parse("2026-01-21T03:00:00Z"));
		this.poller.runDue();
		this.clock.setInstant(Instant.parse("2026-01-22T03:00:00Z"));
		this.freezes.freeze(job);
		this.clock.setInstant(Instant.parse("2026-02-06T03:00:00Z"));
		this.freezes.unfreeze(job);
		assertThat(text("SELECT to_char(overdue_since AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') FROM job.milestone"
				+ " WHERE id = '" + this.milestone + "'")).isEqualTo("2026-02-04T17:00:00Z");
		this.clock.setInstant(Instant.parse("2026-02-07T03:00:00Z"));

		assertThat(handOver(job).daysLate()).isEqualTo(3);
	}

	/**
	 * FR-87 (Story 25.1 part 3): a Code Job's M2 applies when the runner has copied the Handover Commit. Sent ten
	 * minutes before the due date ended and copied twenty minutes later, the handover is on time.
	 */
	@Test
	void aHandoverCountsFromWhenItWasSentNotFromWhenItsCopyFinished() throws Exception {
		UUID job = world();
		this.dueDates.schedule(job, this.milestone);
		this.clock.setInstant(Instant.parse("2026-01-20T17:10:00Z"));

		MilestoneHandovers.Submitted submitted = this.handovers.submit(job, this.milestone, this.hung, version(job),
				UUID.randomUUID(), "a".repeat(40), Instant.parse("2026-01-20T16:50:00Z"));

		assertThat(submitted.daysLate()).isZero();
		assertThat(text("SELECT days_late || ' ' || first_days_late FROM job.milestone WHERE id = '" + this.milestone + "'"))
			.isEqualTo("0 0");
	}

	/**
	 * FR-87: a Change Request to 10/02 was proposed against the due date of 20/01; before it is confirmed a rework moves
	 * the due date to 20/02. Confirming it must not pull the date in force back to 10/02: the Agreement records 10/02,
	 * and the Milestone stays due on 20/02.
	 */
	@Test
	void aChangeRequestProposedBeforeAReworkNeverPullsTheDueDateEarlier() throws Exception {
		UUID job = world();
		this.dueDates.schedule(job, this.milestone);
		String body = """
				{"description":"Cần thêm thời gian","impact":"Thêm ba tuần","items":[{"milestoneId":"%s","newDueOn":"%s"}],
				 "version":%d}
				""".formatted(this.milestone, NEW_DUE, version(job));
		this.mvc.perform(post("/api/v1/boards/" + job + "/change-requests").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content(body)).andExpect(status().isCreated());
		String request = JsonPath.read(this.mvc.perform(get("/api/v1/boards/" + job + "/change-requests")
			.with(as(this.lan, Role.CUSTOMER))).andReturn().getResponse().getContentAsString(), "$.open.id");
		this.jdbc.sql("UPDATE job.milestone SET due_on = DATE '2026-02-20' WHERE id = :id").param("id", this.milestone).update();

		command(this.lan, Role.CUSTOMER, request, "approve", job).andExpect(status().isOk());
		command(this.hung, Role.MENTOR, request, "confirm", job).andExpect(status().isOk());

		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + this.milestone + "'")).isEqualTo("2026-02-20");
		this.mvc.perform(get("/api/v1/boards/" + job + "/progress").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].dueOn").value("2026-02-20"))
			.andExpect(jsonPath("$.milestones[0].agreedDueOn").value(NEW_DUE.toString()));
	}

	/**
	 * FR-87, AD-48 (Story 25.1): Milestone 2 was planned to start when Milestone 1 was due, on 20/01. Funded on 24/01, 4
	 * days late, it is due 4 days after its agreed 10/02. The pair of Deadlines waits for the date in force, the three
	 * sides are told with the days, the move is audited, and the Agreement still shows the agreed date.
	 */
	@Test
	void aMilestoneFundedLateIsDueLaterByTheSameDays() throws Exception {
		UUID job = world();
		UUID second = second(job, NEW_DUE);
		// A rework moved Milestone 1's due date in force to 27/01: the planned start is still its agreed 20/01.
		this.jdbc.sql("UPDATE job.milestone SET due_on = DATE '2026-01-27' WHERE id = :id").param("id", this.milestone).update();
		this.clock.setInstant(Instant.parse("2026-01-24T03:00:00Z"));

		assertThat(fund(job, second)).isTrue();

		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + second + "'")).isEqualTo("2026-02-14");
		// The Mentor's hand-over to-do, opened by the same funding, is due by the date in force.
		org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).until(() -> count("""
				SELECT count(*) FROM notification.todo WHERE todo_key = 'delivery.hand_over' AND closed_at IS NULL
				AND account_id = '%s'""".formatted(this.hung)) == 1);
		assertThat(text("""
				SELECT to_char(deadline_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"') FROM notification.todo
				WHERE todo_key = 'delivery.hand_over' AND closed_at IS NULL AND account_id = '%s'""".formatted(this.hung)))
			.isEqualTo("2026-02-14T17:00:00Z");
		assertThat(count("SELECT count(*) FROM timers.deadline WHERE subject_id = '" + second
				+ "' AND generation = '2026-02-14' AND status = 'PENDING'")).isEqualTo(2);
		assertThat(count("SELECT count(*) FROM timers.deadline WHERE subject_id = '" + second + "'")).isEqualTo(2);
		assertThat(notifications(job, "job.milestone_due_moved")).isEqualTo(3);
		assertThat(text("SELECT params ->> 'days' FROM notification.notification WHERE type = 'job.milestone_due_moved'"
				+ " AND job_id = '" + job + "' AND account_id = '" + this.lan + "'")).isEqualTo("4");
		assertThat(count("SELECT count(*) FROM audit.audit_entry WHERE job_id = '" + job
				+ "' AND action = 'job.milestone_due_moved.late_funding'")).isEqualTo(1);
		this.mvc.perform(get("/api/v1/boards/" + job + "/progress").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[1].state").value("FUNDED"))
			.andExpect(jsonPath("$.milestones[1].dueOn").value("2026-02-14"))
			.andExpect(jsonPath("$.milestones[1].agreedDueOn").value(NEW_DUE.toString()));
	}

	/** FR-87: funded on the day it was planned to start, or before it, a Milestone keeps its agreed due date. */
	@Test
	void aMilestoneFundedOnItsPlannedStartKeepsItsDueDate() throws Exception {
		UUID job = world();
		UUID second = second(job, NEW_DUE);
		// 23:30 on 20/01 in Vietnam: still the planned day.
		this.clock.setInstant(Instant.parse("2026-01-20T16:30:00Z"));

		assertThat(fund(job, second)).isTrue();

		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + second + "'")).isEqualTo(NEW_DUE.toString());
		assertThat(notifications(job, "job.milestone_due_moved")).isZero();
		assertThat(count("SELECT count(*) FROM audit.audit_entry WHERE job_id = '" + job
				+ "' AND action LIKE 'job.milestone_due_moved.%'")).isZero();
	}

	/** FR-87: the funding day is the day in Vietnam. 00:30 on 21/01 there is still 20/01 in UTC, and is 1 day late. */
	@Test
	void aMilestoneFundedJustAfterMidnightInVietnamIsOneDayLate() throws Exception {
		UUID job = world();
		UUID second = second(job, NEW_DUE);
		this.clock.setInstant(Instant.parse("2026-01-20T17:30:00Z"));

		assertThat(fund(job, second)).isTrue();

		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + second + "'")).isEqualTo("2026-02-11");
		assertThat(text("SELECT params ->> 'days' FROM notification.notification WHERE type = 'job.milestone_due_moved'"
				+ " AND job_id = '" + job + "' AND account_id = '" + this.lan + "'")).isEqualTo("1");
	}

	/**
	 * FR-87: an Agreement confirmed after the previous Milestone's due date stated the dates again, so only the days
	 * after that confirmation count. Version 2 is confirmed on 22/01 and Milestone 2 funded on 24/01: 2 days, not 4.
	 */
	@Test
	void anAgreementConfirmedAfterThePreviousDueDateIsThePlannedStart() throws Exception {
		UUID job = world();
		this.clock.setInstant(Instant.parse("2026-01-22T03:00:00Z"));
		UUID second = second(job, NEW_DUE);
		this.clock.setInstant(Instant.parse("2026-01-24T03:00:00Z"));

		assertThat(fund(job, second)).isTrue();

		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + second + "'")).isEqualTo("2026-02-12");
		assertThat(text("SELECT params ->> 'days' FROM notification.notification WHERE type = 'job.milestone_due_moved'"
				+ " AND job_id = '" + job + "' AND account_id = '" + this.lan + "'")).isEqualTo("2");
	}

	/**
	 * FR-87: a Milestone that is first only because a Change Request removed the one before it has no planned start,
	 * and is not moved: the day the Agreement was confirmed says nothing about when its work was to begin.
	 */
	@Test
	void aMilestoneLeftFirstByAChangeRequestIsNotMoved() throws Exception {
		UUID job = world();
		UUID second = second(job, NEW_DUE);
		this.jdbc.sql("UPDATE job.milestone SET removed_at = :now WHERE id = :id")
			.param("now", Timestamp.from(this.clock.instant()))
			.param("id", this.milestone)
			.update();
		confirm(job, 3, """
				{"scope":"Sửa lỗi","priceVnd":800000,"codeJob":true,"assessment":false,"skills":[],"externalAccess":[],
				 "milestones":[
				   {"id":"%s","title":"Nhắc lịch","priceVnd":800000,"dueOn":"%s","revisionRounds":2,"criteria":[]}]}
				""".formatted(second, NEW_DUE));
		this.clock.setInstant(Instant.parse("2026-01-24T03:00:00Z"));

		assertThat(fund(job, second)).isTrue();

		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + second + "'")).isEqualTo(NEW_DUE.toString());
		assertThat(notifications(job, "job.milestone_due_moved")).isZero();
	}

	/**
	 * FR-87: the Job's first funding starts it (J6, then M1). The Customer could not pay before a Crew member signed,
	 * so the planned start is the day of that signature, 07/01, not the Agreement's 05/01: funded on 08/01, Milestone 1
	 * is due 1 day later, not 3.
	 */
	@Test
	void theFirstMilestoneFundedAfterTheCrewSignedIsDueLaterByTheDaysSinceTheSignature() throws Exception {
		UUID job = unstarted(Instant.parse("2026-01-07T03:00:00Z"));
		this.clock.setInstant(Instant.parse("2026-01-08T03:00:00Z"));

		assertThat(fund(job, this.milestone)).isTrue();

		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + this.milestone + "'")).isEqualTo("2026-01-21");
		assertThat(text("SELECT params ->> 'days' FROM notification.notification WHERE type = 'job.milestone_due_moved'"
				+ " AND job_id = '" + job + "' AND account_id = '" + this.lan + "'")).isEqualTo("1");
	}

	/** FR-87: funded on the day the first Crew member signed, the first Milestone keeps its agreed due date. */
	@Test
	void theFirstMilestoneFundedOnTheDayTheCrewSignedKeepsItsDueDate() throws Exception {
		UUID job = unstarted(Instant.parse("2026-01-07T03:00:00Z"));
		this.clock.setInstant(Instant.parse("2026-01-07T10:00:00Z"));

		assertThat(fund(job, this.milestone)).isTrue();

		assertThat(text("SELECT due_on::text FROM job.milestone WHERE id = '" + this.milestone + "'")).isEqualTo(DUE.toString());
		assertThat(notifications(job, "job.milestone_due_moved")).isZero();
	}

	/**
	 * The world before the Job starts: in Agreement, its Milestone Planned, and its Crew member signed at
	 * {@code signedAt}.
	 */
	private UUID unstarted(Instant signedAt) {
		UUID job = world();
		this.jdbc.sql("UPDATE job.job SET state = 'AGREEMENT' WHERE id = :id").param("id", job).update();
		this.jdbc.sql("UPDATE job.milestone SET state = 'PLANNED', funded_at = NULL WHERE id = :id")
			.param("id", this.milestone)
			.update();
		this.jdbc.sql("UPDATE job.crew_row SET signed_at = :signed, activated_at = :signed WHERE job_id = :job")
			.param("signed", Timestamp.from(signedAt))
			.param("job", job)
			.update();
		return job;
	}

	/** FR-87: a Milestone with no due date is not moved, however late it is funded. */
	@Test
	void aMilestoneWithNoDueDateIsNotMovedByLateFunding() throws Exception {
		UUID job = world();
		UUID second = second(job, null);
		this.clock.setInstant(Instant.parse("2026-01-24T03:00:00Z"));

		assertThat(fund(job, second)).isTrue();

		assertThat(count("SELECT count(*) FROM job.milestone WHERE id = '" + second + "' AND due_on IS NULL")).isEqualTo(1);
		assertThat(notifications(job, "job.milestone_due_moved")).isZero();
	}

	/**
	 * Milestone 1 accepted, and a second Milestone added to the world's Agreement and its live rows, Planned and due on
	 * {@code dueOn}; returns the second Milestone's ID.
	 */
	private UUID second(UUID job, LocalDate dueOn) {
		UUID second = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("UPDATE job.milestone SET state = 'ACCEPTED', accepted_at = :now WHERE id = :id")
			.param("now", now)
			.param("id", this.milestone)
			.update();
		String due = dueOn == null ? "" : ",\"dueOn\":\"" + dueOn + "\"";
		String content = """
				{"scope":"Sửa lỗi","priceVnd":1600000,"codeJob":true,"assessment":false,"skills":[],"externalAccess":[],
				 "milestones":[
				   {"id":"%s","title":"Sửa lỗi trùng giờ","priceVnd":800000,"dueOn":"%s","revisionRounds":2,"criteria":[]},
				   {"id":"%s","title":"Nhắc lịch","priceVnd":800000%s,"revisionRounds":2,"criteria":[]}]}
				""".formatted(this.milestone, DUE, second, due);
		confirm(job, 2, content);
		this.jdbc.sql("""
				INSERT INTO job.milestone (id, job_id, position, title, price_vnd, due_on, revision_rounds, created_at, state)
				VALUES (:id, :job, 1, 'Nhắc lịch', 800000, :due, 2, :now, 'PLANNED')
				""").param("id", second).param("job", job).param("due", dueOn).param("now", now).update();
		return second;
	}

	/** The Agreement's rows are never rewritten: version {@code version}, confirmed now, becomes the one in force. */
	private void confirm(UUID job, int version, String content) {
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.agreement_version (job_id, version_no, status, content, author_account_id, created_at)
				VALUES (:job, :version, 'SHARED', CAST(:content AS JSONB), :mentor, :now)
				""").param("job", job).param("version", version).param("content", content).param("mentor", this.hung)
			.param("now", now).update();
		this.jdbc.sql("""
				INSERT INTO job.confirmed_agreement (job_id, version_no, draft_version_no, content, crew_usernames,
				    freeze_committed, customer_account_id, approved_at, mentor_account_id, confirmed_at)
				VALUES (:job, :version, :version, CAST(:content AS JSONB), '{}', true, :owner, :now, :mentor, :now)
				""").param("job", job).param("version", version).param("content", content).param("owner", this.lan)
			.param("mentor", this.hung).param("now", now).update();
		this.jdbc.sql("UPDATE job.job SET agreement_version_no = :version WHERE id = :id")
			.param("version", version)
			.param("id", job)
			.update();
	}

	/** M1 as the verified payment applies it, with a stand-in Payment Order paid at the price every Milestone here has. */
	private boolean fund(UUID job, UUID milestone) {
		return Boolean.TRUE.equals(
				this.transactions.execute(status -> this.funding.tryFund(job, milestone, UUID.randomUUID(), 800000).isPresent()));
	}

	/** The world's Milestone handed over, as M2 leaves the Milestone row; returns the handover's ID. */
	private UUID submitted() {
		UUID handover = UUID.randomUUID();
		this.jdbc.sql("""
				UPDATE job.milestone SET state = 'SUBMITTED', submitted_at = now(), handover_id = :handover WHERE id = :id
				""").param("id", this.milestone).param("handover", handover).update();
		return handover;
	}

	/** An Active Job with a confirmed Agreement: its one Milestone, due 20/01, Funded. */
	private UUID world() {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.hung = TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng",
				List.of(TestPeople.REACT), "React");
		this.vy = TestPeople.student(this.jdbc, "Trần Thảo Vy", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		UUID product = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ đặt bàn', 'Đặt bàn.', ARRAY['LOVABLE'], :github, 'lan/so-dat-ban', 'User', 'main',
				    '1.0', '1.0', '1.0', now(), now())
				""").param("id", product).param("owner", this.lan)
			.param("github", ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE)).update();
		UUID job = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, mentor_account_id,
				    selected_application_id, selected_at, version, created_at, updated_at)
				VALUES (:id, :product, :owner, 'ACTIVE', 'Sửa sổ đặt bàn', 'Lỗi', 'Đúng', 'Khách', ARRAY['BUG_FIX'],
				    'UNDER_2M', DATE '2026-03-01', '{}'::jsonb, 14, :now, :now, :mentor, :application, :now, 6, :now, :now)
				""").param("id", job).param("product", product).param("owner", this.lan).param("mentor", this.hung)
			.param("application", UUID.randomUUID()).param("now", now).update();
		this.milestone = UUID.randomUUID();
		String content = """
				{"scope":"Sửa lỗi","priceVnd":800000,"codeJob":true,"assessment":false,"skills":[],"externalAccess":[],
				 "milestones":[
				   {"id":"%s","title":"Sửa lỗi trùng giờ","priceVnd":800000,"dueOn":"%s","revisionRounds":2,"criteria":[]}]}
				""".formatted(this.milestone, DUE);
		this.jdbc.sql("""
				INSERT INTO job.agreement_version (job_id, version_no, status, content, author_account_id, created_at)
				VALUES (:job, 1, 'SHARED', CAST(:content AS JSONB), :mentor, :now)
				""").param("job", job).param("content", content).param("mentor", this.hung).param("now", now).update();
		this.jdbc.sql("""
				INSERT INTO job.confirmed_agreement (job_id, version_no, draft_version_no, content, crew_usernames,
				    freeze_committed, customer_account_id, approved_at, mentor_account_id, confirmed_at)
				VALUES (:job, 1, 1, CAST(:content AS JSONB), '{}', true, :owner, :now, :mentor, :now)
				""").param("job", job).param("content", content).param("owner", this.lan).param("mentor", this.hung)
			.param("now", now).update();
		this.jdbc.sql("UPDATE job.job SET agreement_version_no = 1 WHERE id = :id").param("id", job).update();
		this.jdbc.sql("""
				INSERT INTO job.milestone (id, job_id, position, title, price_vnd, due_on, revision_rounds, created_at, state,
				    funded_at)
				VALUES (:id, :job, 0, 'Sửa lỗi trùng giờ', 800000, :due, 2, :now, 'FUNDED', :now)
				""").param("id", this.milestone).param("job", job).param("due", DUE).param("now", now).update();
		Timestamp signed = Timestamp.from(this.clock.instant().minus(Duration.ofDays(5)));
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :student, 'ACTIVE', :signed, :signed, now())
				""").param("id", UUID.randomUUID()).param("job", job).param("student", this.vy).param("signed", signed).update();
		return job;
	}

	private Instant dueAt(String kind) {
		return this.jdbc.sql("SELECT due_at FROM timers.deadline WHERE kind = :kind AND subject_id = :id")
			.param("kind", kind)
			.param("id", this.milestone)
			.query((rs, n) -> rs.getTimestamp("due_at").toInstant())
			.single();
	}

	private ResultActions command(UUID account, Role role, String request, String action, UUID job) throws Exception {
		return this.mvc.perform(post("/api/v1/change-requests/" + request + "/" + action).with(as(account, role)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"version\":" + version(job) + "}"));
	}

	private long version(UUID job) {
		return this.jdbc.sql("SELECT version FROM job.job WHERE id = :id").param("id", job).query(Long.class).single();
	}

	private long notifications(UUID job, String type) {
		return count("SELECT count(*) FROM notification.notification WHERE type = '" + type + "' AND job_id = '" + job + "'");
	}

	private long notifications(UUID job, String type, UUID account) {
		return count("SELECT count(*) FROM notification.notification WHERE type = '" + type + "' AND job_id = '" + job
				+ "' AND account_id = '" + account + "'");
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

}
