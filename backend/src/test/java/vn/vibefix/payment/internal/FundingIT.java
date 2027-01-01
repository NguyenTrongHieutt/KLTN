package vn.vibefix.payment.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;

import vn.vibefix.authz.JobContent;
import vn.vibefix.github.internal.SourceAppFixture;
import vn.vibefix.identity.AccountLocked;
import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.job.CrewEmptied;
import vn.vibefix.job.CrewMemberAdded;
import vn.vibefix.operations.FailedOperations;
import vn.vibefix.operations.Lane;
import vn.vibefix.operations.internal.OperationWorker;
import vn.vibefix.payment.Ledger;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.MutableClock;
import vn.vibefix.support.TestPeople;

/**
 * FR-41, FR-43, AD-4, AD-14, AD-15, AD-41, SM-6: funding a Milestone through the VNPay sandbox's IPN, and
 * refunding money that cannot apply, once per FUND.
 */
class FundingIT extends IntegrationTest {

	private static final String TMN = "TESTTMN1";

	private static final String SECRET = "funding-it-" + UUID.randomUUID();

	private static final Path SECRET_FILE = secretFile();

	/** The Customer's Source App, through which the contributors are read (Story 23.5b). */
	private static final SourceAppFixture SOURCE = new SourceAppFixture();

	private static final HttpServer GITHUB = start();

	private static final UUID MILESTONE = UUID.fromString("00000000-0000-7000-8000-00000000b001");

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private ApplicationContext context;

	@Autowired
	private ApplicationEventPublisher events;

	@Autowired
	private PlatformTransactionManager transactions;

	@Autowired
	private PaymentOrders orders;

	@Autowired
	private OperationWorker worker;

	@Autowired
	private LedgerCheck ledgerCheck;

	@Autowired
	private FailedOperations failedOperations;

	@Autowired
	private Ledger ledger;

	@Autowired
	private RefundOperation refundOperation;

	private UUID lan;

	private UUID hung;

	private UUID vy;

	private UUID job;

	@DynamicPropertySource
	static void merchant(DynamicPropertyRegistry registry) {
		registry.add("vibefix.github.api-url", () -> "http://127.0.0.1:" + GITHUB.getAddress().getPort());
		SOURCE.register(registry);
		registry.add("vibefix.payment.vnpay.tmn-code", () -> TMN);
		registry.add("vibefix.payment.vnpay.hash-secret-file", SECRET_FILE::toString);
		registry.add("vibefix.payment.vnpay.return-url", () -> "http://localhost:5173/thanh-toan");
	}

	/** A paid Milestone 1 starts the Code Job (J6) and funds the Milestone (M1), which records when, and pins nothing. */
	@Test
	void aPaidMilestoneOneStartsTheCodeJob() throws Exception {
		confirmedAgreement("BUG_FIX");
		UUID admin = administrator();
		assertThat(openTodos("payment.fund_milestone", this.lan)).isOne();
		assertThat(count("SELECT count(*) FROM payment.ledger_account WHERE job_id = '" + this.job + "'")).isOne();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/funding").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.configured").value(true))
			.andExpect(jsonPath("$.milestones[0].fundable").value(true))
			.andExpect(jsonPath("$.milestones[0].state").value("PLANNED"));

		order(jobVersion() - 1).andExpect(status().isConflict());
		String created = order(jobVersion()).andExpect(status().isCreated())
			.andExpect(jsonPath("$.payUrl").value(org.hamcrest.Matchers.startsWith("https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?")))
			.andReturn().getResponse().getContentAsString();
		UUID orderId = UUID.fromString(JsonPath.read(created, "$.id"));
		String payUrl = JsonPath.read(created, "$.payUrl");
		assertThat(payUrl).contains("vnp_Amount=80000000").contains("vnp_TmnCode=" + TMN)
			.contains("vnp_ReturnUrl=" + java.net.URLEncoder.encode("http://localhost:5173/thanh-toan/" + orderId, StandardCharsets.UTF_8))
			.doesNotContain(SECRET);
		assertThat(count("SELECT count(*) FROM timers.deadline WHERE kind = 'payment.order_expiry' AND subject_id = '" + orderId + "'"))
			.isOne();
		String ref = txnRef(orderId);

		ipn(paid(ref, "14000001", 800000), "bad").andExpect(jsonPath("$.RspCode").value("97"));
		Map<String, String> foreign = paid(ref, "14000001", 800000);
		foreign.put("vnp_TmnCode", "OTHER");
		ipn(foreign, null).andExpect(jsonPath("$.RspCode").value("97"));
		ipn(paid("UNKNOWNREF", "14000002", 800000), null).andExpect(jsonPath("$.RspCode").value("01"));
		assertThat(notifications("payment.unknown_payment", admin)).isOne();
		assertThat(orderStatus(orderId)).isEqualTo("OPEN");

		// FR-40, Story 25.4: the Agreement stall passed before the Customer paid.
		this.jdbc.sql("UPDATE job.job SET stall_deadline_passed_at = now() - INTERVAL '1 day' WHERE id = :id")
			.param("id", this.job).update();

		ipn(paid(ref, "14000001", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));

		assertThat(orderStatus(orderId)).isEqualTo("PAID");
		assertThat(this.jdbc.sql("SELECT state FROM job.job WHERE id = :id").param("id", this.job).query(String.class).single())
			.isEqualTo("STARTING");
		assertThat(this.jdbc.sql("SELECT stall_deadline_passed_at IS NULL FROM job.job WHERE id = :id").param("id", this.job)
			.query(Boolean.class).single()).as("J6 forgot the Agreement stall")
			.isTrue();
		this.mvc.perform(get("/api/v1/boards/" + this.job + "/cancellation").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.canCancelAlone").value(false));
		assertThat(this.jdbc.sql("SELECT state || ' ' || (funded_at IS NOT NULL) FROM job.milestone WHERE id = :id")
			.param("id", MILESTONE).query(String.class).single()).isEqualTo("FUNDED true");
		assertThat(this.jdbc
			.sql("SELECT DISTINCT serialized_event FROM platform.event_publication WHERE event_type LIKE '%JobTransitioned'")
			.query(String.class)
			.list()).as("J6's and M1's facts name no pin")
			.anySatisfy(event -> assertThat(event).contains("\"transition\":\"J6\""))
			.anySatisfy(event -> assertThat(event).contains("\"transition\":\"M1\"").contains("paymentOrderId"))
			.allSatisfy(event -> assertThat(event).doesNotContain("crewTermsVersionNo"));
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'FUND' AND bucket = 'MILESTONE'"
				+ " AND amount_vnd = 800000 AND milestone_id = '" + MILESTONE + "'")).isOne();
		assertThat(notifications("payment.payment_received", this.lan)).isOne();
		assertThat(notifications("job.milestone_funded", this.hung) + notifications("job.milestone_funded", this.vy)).isEqualTo(2);
		for (UUID account : List.of(this.lan, this.hung, this.vy)) {
			assertThat(notifications("job.job_starting", account)).isOne();
		}
		assertThat(openTodos("payment.fund_milestone", this.lan)).isZero();
		assertThat(count("SELECT count(*) FROM audit.audit_entry WHERE action IN ('job.transition_j6', 'job.transition_m1')"
				+ " AND job_id = '" + this.job + "'")).isEqualTo(2);

		ipn(paid(ref, "14000001", 800000), null).andExpect(jsonPath("$.RspCode").value("02"));
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'FUND'")).as("a replay credits nothing").isOne();
		assertThat(this.orders.expire(orderId)).as("a paid order does not expire").isFalse();
		assertThat(this.ledger.releasable(MILESTONE)).isEqualTo(800000);
		assertThat(this.ledger.releasedTotal(MILESTONE)).isZero();

		ipn(paid(ref, "14000009", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'FUND' AND bucket = 'MILESTONE'"))
			.as("a duplicate payment credits the Milestone nothing twice").isOne();
		assertThat(refundReasons()).containsExactly("ORDER_CLOSED 800000");
		assertThat(this.ledger.releasable(MILESTONE)).as("an unapplied refund is not the Milestone's").isEqualTo(800000);
	}

	/**
	 * R6 (Story 23.11a): an Assessment Job no longer reaches J7 in M1's cascade. It waits in Starting, with its funds
	 * held, for the same Setup a Code Job runs -- one private read-only copy made on the Customer's own GitHub
	 * Actions -- and reaches J7 only when that copy reads back. The cascade is J6 and M1, and nothing else.
	 */
	@Test
	void anAssessmentJobStaysInStartingUntilItsReadOnlyCopyIsMade() throws Exception {
		confirmedAgreement("ASSESSMENT");
		UUID orderId = UUID.fromString(JsonPath.read(order(jobVersion()).andExpect(status().isCreated()).andReturn().getResponse()
			.getContentAsString(), "$.id"));
		UUID milestone = this.jdbc.sql("SELECT milestone_id FROM payment.payment_order WHERE id = :id").param("id", orderId)
			.query(UUID.class).single();

		ipn(paid(txnRef(orderId), "14000003", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));

		assertThat(this.jdbc.sql("SELECT state FROM job.job WHERE id = :id").param("id", this.job).query(String.class).single())
			.isEqualTo("STARTING");
		assertThat(this.jdbc.sql("SELECT state FROM job.milestone WHERE id = :id").param("id", milestone).query(String.class).single())
			.as("the funds are held while the copy is made").isEqualTo("FUNDED");
		assertThat(count("SELECT count(*) FROM audit.audit_entry WHERE action = 'job.transition_j6' AND job_id = '" + this.job + "'"))
			.isOne();
		assertThat(count("SELECT count(*) FROM audit.audit_entry WHERE action = 'job.transition_j7' AND job_id = '" + this.job + "'"))
			.as("J7 waits for the read-only copy").isZero();
		assertThat(notifications("job.job_starting", this.lan)).as("no write access to prepare").isZero();
	}

	@Test
	void moneyThatCannotApplyIsBookedUnappliedAndFailuresAndExpiriesAreTold() throws Exception {
		confirmedAgreement("BUG_FIX");
		UUID first = created();
		ipn(paid(txnRef(first), "14000010", 500000), null).andExpect(jsonPath("$.RspCode").value("00"));
		assertThat(orderStatus(first)).as("a wrong amount").isEqualTo("UNAPPLIED");
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'FUND' AND bucket = 'UNAPPLIED' AND amount_vnd = 500000")).isOne();
		assertThat(this.jdbc.sql("SELECT state FROM job.milestone WHERE id = :id").param("id", MILESTONE).query(String.class).single())
			.isEqualTo("PLANNED");

		UUID second = created();
		Map<String, String> cancelled = paid(txnRef(second), "14000011", 800000);
		cancelled.put("vnp_ResponseCode", "24");
		cancelled.put("vnp_TransactionStatus", "02");
		ipn(cancelled, null).andExpect(jsonPath("$.RspCode").value("00"));
		assertThat(orderStatus(second)).isEqualTo("FAILED");
		assertThat(notifications("payment.payment_failed", this.lan)).isOne();

		UUID voided = created();
		UUID latest = created();
		assertThat(orderStatus(voided)).as("a new order voids the open one").isEqualTo("VOIDED");
		ipn(paid(txnRef(voided), "14000012", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));
		assertThat(orderStatus(voided)).isEqualTo("UNAPPLIED");

		assertThat(this.orders.expire(latest)).isTrue();
		assertThat(orderStatus(latest)).isEqualTo("EXPIRED");
		assertThat(notifications("payment.payment_failed", this.lan)).isEqualTo(2);
		ipn(paid(txnRef(latest), "14000013", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));
		assertThat(orderStatus(latest)).as("paid after it expired").isEqualTo("UNAPPLIED");
		assertThat(this.jdbc.sql("SELECT state FROM job.job WHERE id = :id").param("id", this.job).query(String.class).single())
			.isEqualTo("AGREEMENT");

		assertThat(refundReasons()).containsExactlyInAnyOrder("WRONG_AMOUNT 500000", "ORDER_CLOSED 800000", "ORDER_CLOSED 800000");
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'REFUND_REQUESTED' AND bucket = 'UNAPPLIED'"))
			.isEqualTo(3);
		assertThat(notifications("payment.simulated_refund_requested", this.lan)).as("ledger-recorded in tests").isEqualTo(3);
		ipn(paid(txnRef(first), "14000010", 500000), null).andExpect(jsonPath("$.RspCode").value("02"));
		assertThat(count("SELECT count(*) FROM payment.refund")).as("refunded once per vnp_TransactionNo").isEqualTo(3);

		this.worker.runDue(Lane.VNPAY);
		assertThat(count("SELECT count(*) FROM payment.refund WHERE status = 'CONFIRMED' AND gateway = 'LEDGER'")).isEqualTo(3);
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'REFUND_CONFIRMED'")).isEqualTo(3);
		assertThat(notifications("payment.refund_confirmed", this.lan)).as("confirmed at the first answer: one notice per refund")
			.isZero();
		UUID refund = this.jdbc.sql("SELECT id FROM payment.refund WHERE reason = 'WRONG_AMOUNT'").query(UUID.class).single();
		assertThat(this.refundOperation.run(new vn.vibefix.operations.OperationRun(UUID.randomUUID(), "payment.refund:" + refund,
				RefundOperation.TYPE, 2, Map.of("refundId", refund.toString()), null))).isInstanceOf(vn.vibefix.operations.Outcome.Succeeded.class);
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'REFUND_CONFIRMED'"))
			.as("a replayed confirmation credits nothing twice").isEqualTo(3);
		this.mvc.perform(get("/api/v1/payment-orders/" + first).with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.refund.reason").value("WRONG_AMOUNT"))
			.andExpect(jsonPath("$.refund.simulated").value(true))
			.andExpect(jsonPath("$.refund.status").value("CONFIRMED"));
	}

	/**
	 * AD-14: a payment VNPay confirms in its answer to a query, with no IPN, funds the Milestone as the IPN would have:
	 * M1 with J6 for Milestone 1, a FUND in the Milestone's bucket under the transaction's own key, and the order paid.
	 * The IPN that comes after all, or the same answer once more, books nothing twice.
	 */
	@Test
	void aPaymentVnpayConfirmsOnAQueryFundsTheMilestoneAsItsIpnWould() throws Exception {
		confirmedAgreement("BUG_FIX");
		UUID order = created();

		assertThat(this.orders.settle(order, "14000050", 800000)).isTrue();

		assertThat(orderStatus(order)).isEqualTo("PAID");
		assertThat(this.jdbc.sql("SELECT state FROM job.milestone WHERE id = :id").param("id", MILESTONE).query(String.class).single())
			.isEqualTo("FUNDED");
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'FUND' AND bucket = 'MILESTONE'"
				+ " AND amount_vnd = 800000 AND operation_key = 'FUND:14000050'")).isOne();
		assertThat(notifications("payment.payment_received", this.lan)).isOne();
		ipn(paid(txnRef(order), "14000050", 800000), null).andExpect(jsonPath("$.RspCode").value("02"));
		assertThat(this.orders.settle(order, "14000050", 800000)).isFalse();
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'FUND'")).isOne();
	}

	/**
	 * AD-4, AD-14: an order is made under the Job lock. A Change Request that changes the Milestone's price holds that
	 * lock while it takes effect; "Thanh toán" pressed at that moment waits for it, and then answers that the screen is
	 * out of date. No order is made for the price that just stopped standing, which nothing would void afterwards.
	 */
	@Test
	void noOrderIsMadeForAPriceAChangeRequestIsChangingAtThatMoment() throws Exception {
		confirmedAgreement("BUG_FIX");
		long version = jobVersion();
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> request = executor.submit(() -> new TransactionTemplate(this.transactions).executeWithoutResult(status -> {
				this.jdbc.sql("SELECT id FROM job.job WHERE id = :id FOR UPDATE").param("id", this.job).query(UUID.class).single();
				this.jdbc.sql("UPDATE job.milestone SET price_vnd = 900000 WHERE id = :id").param("id", MILESTONE).update();
				this.jdbc.sql("UPDATE job.job SET version = version + 1 WHERE id = :id").param("id", this.job).update();
				locked.countDown();
				try {
					release.await(20, TimeUnit.SECONDS);
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
			}));
			assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
			Future<Object> order = executor.submit(() -> {
				try {
					return this.orders.create(this.lan, this.job, MILESTONE, version, "127.0.0.1");
				}
				catch (vn.vibefix.shared.ApiException refused) {
					return refused;
				}
			});
			assertThatThrownBy(() -> order.get(700, TimeUnit.MILLISECONDS)).as("it waits for the Job lock")
				.isInstanceOf(TimeoutException.class);
			release.countDown();
			request.get(10, TimeUnit.SECONDS);

			assertThat(order.get(10, TimeUnit.SECONDS)).isInstanceOfSatisfying(vn.vibefix.shared.ApiException.class,
					refused -> assertThat(refused.code()).isEqualTo(vn.vibefix.shared.ErrorCode.STALE));
			assertThat(count("SELECT count(*) FROM payment.payment_order WHERE job_id = '" + this.job + "'")).isZero();
		}
		finally {
			release.countDown();
			executor.shutdownNow();
		}
	}

	/**
	 * AD-14, FR-36: M1 funds a Milestone only with its price as it stands when the money arrives. The order was made for
	 * 800,000; the Milestone's price then moved, as a Change Request writes it when it takes effect, and the order was
	 * not voided yet. The payment of the old price funds nothing: it is booked unapplied and refunded, the Milestone
	 * stays Planned and the Job in Agreement.
	 */
	@Test
	void aPaymentOfAPriceTheMilestoneNoLongerHasFundsNothingAndIsRefunded() throws Exception {
		confirmedAgreement("BUG_FIX");
		UUID orderId = created();
		this.jdbc.sql("UPDATE job.milestone SET price_vnd = 1000000 WHERE id = :id").param("id", MILESTONE).update();

		ipn(paid(txnRef(orderId), "14000060", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));

		assertThat(orderStatus(orderId)).isEqualTo("UNAPPLIED");
		assertThat(this.jdbc.sql("SELECT state FROM job.milestone WHERE id = :id").param("id", MILESTONE).query(String.class).single())
			.as("not funded at the old price").isEqualTo("PLANNED");
		assertThat(this.jdbc.sql("SELECT state FROM job.job WHERE id = :id").param("id", this.job).query(String.class).single())
			.isEqualTo("AGREEMENT");
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'FUND' AND bucket = 'MILESTONE'")).isZero();
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'FUND' AND bucket = 'UNAPPLIED'"
				+ " AND amount_vnd = 800000")).isOne();
		assertThat(refundReasons()).containsExactly("WRONG_AMOUNT 800000");
	}

	/**
	 * AD-14: a Change Request that changes a Milestone's price voids that Milestone's open FUNDING order once it takes
	 * effect, so the Customer's screens stop offering it. Money that still arrives on the voided order is refunded as on
	 * any closed order, and an order made afterwards, for the new price, is left alone and funds the Milestone.
	 */
	@Test
	void aPriceChangingChangeRequestVoidsTheMilestonesOpenOrder() throws Exception {
		confirmedAgreement("BUG_FIX");
		UUID old = created();

		changePrice(1000000);

		assertThat(count("SELECT price_vnd FROM job.milestone WHERE id = '" + MILESTONE + "'"))
			.as("a Planned Milestone's new price takes effect at once").isEqualTo(1000000);
		await().atMost(Duration.ofSeconds(10)).until(() -> "VOIDED".equals(orderStatus(old)));
		ipn(paid(txnRef(old), "14000061", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));
		assertThat(orderStatus(old)).isEqualTo("UNAPPLIED");
		assertThat(refundReasons()).containsExactly("ORDER_CLOSED 800000");
		assertThat(this.jdbc.sql("SELECT state FROM job.milestone WHERE id = :id").param("id", MILESTONE).query(String.class).single())
			.isEqualTo("PLANNED");

		UUID fresh = created();
		assertThat(count("SELECT amount_vnd FROM payment.payment_order WHERE id = '" + fresh + "'")).isEqualTo(1000000);
		assertThat(this.orders.voidOutdated(this.job)).as("an order for the price in force is left alone").isFalse();
		assertThat(orderStatus(fresh)).isEqualTo("OPEN");
		ipn(paid(txnRef(fresh), "14000062", 1000000), null).andExpect(jsonPath("$.RspCode").value("00"));
		assertThat(orderStatus(fresh)).isEqualTo("PAID");
		assertThat(this.jdbc.sql("SELECT state FROM job.milestone WHERE id = :id").param("id", MILESTONE).query(String.class).single())
			.isEqualTo("FUNDED");
		assertThat(this.ledger.releasable(MILESTONE)).isEqualTo(1000000);
	}

	/**
	 * A recipient's own data never fails the payment: M1 tells the Mentor inside the IPN's transaction, and the Mentor's
	 * contact email is one the mailer refuses, which a profile once accepted. The payment is still booked and the
	 * Milestone funded; the Mentor gets the item, and nothing is written to the refused address.
	 */
	@Test
	void aMentorsContactEmailTheMailerRefusesDoesNotKeepThePaymentFromFunding() throws Exception {
		confirmedAgreement("BUG_FIX");
		JobContent.customerProfile(this.jdbc, this.hung, "Đỗ Mạnh Hùng", "hung@cong_ty.vn");
		UUID orderId = created();

		ipn(paid(txnRef(orderId), "14000070", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));

		assertThat(orderStatus(orderId)).isEqualTo("PAID");
		assertThat(this.jdbc.sql("SELECT state FROM job.milestone WHERE id = :id").param("id", MILESTONE).query(String.class).single())
			.isEqualTo("FUNDED");
		assertThat(notifications("job.milestone_funded", this.hung)).isOne();
		assertThat(count("SELECT count(*) FROM operations.external_operation WHERE personal_data ->> 'to' = 'hung@cong_ty.vn'"))
			.isZero();
	}

	@Test
	void theDailyCheckSendsAnUnbalancedLedgerToTheFailedQueue() throws Exception {
		confirmedAgreement("BUG_FIX");
		UUID orderId = created();
		ipn(paid(txnRef(orderId), "14000030", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));
		assertThat(this.ledgerCheck.check()).as("a funded, running Milestone is not final").isEmpty();

		this.jdbc.sql("UPDATE job.milestone SET state = 'CANCELLED' WHERE id = :id").param("id", MILESTONE).update();
		assertThat(this.ledgerCheck.check()).containsExactly(MILESTONE);
		this.worker.runDue(Lane.VNPAY);

		assertThat(this.failedOperations.findAll()).extracting(FailedOperations.FailedOperation::type, FailedOperations.FailedOperation::errorCode)
			.contains(org.assertj.core.groups.Tuple.tuple(LedgerMismatchOperation.TYPE, "LEDGER_MISMATCH"));
		this.ledgerCheck.check();
		assertThat(count("SELECT count(*) FROM operations.external_operation WHERE type = 'payment.ledger_mismatch'"))
			.as("once a day").isOne();
	}

	/**
	 * The run the scheduler starts at 03:00 has no transaction around it, and the failed queue takes a request only
	 * inside one: the scheduled run must reach the queue as a direct call of the check does.
	 */
	@Test
	void theScheduledRunOfTheDailyCheckReachesTheFailedQueue() throws Exception {
		confirmedAgreement("BUG_FIX");
		UUID orderId = created();
		ipn(paid(txnRef(orderId), "14000031", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));
		this.jdbc.sql("UPDATE job.milestone SET state = 'CANCELLED' WHERE id = :id").param("id", MILESTONE).update();

		new LedgerCheck.Scheduler(this.ledgerCheck).run();

		assertThat(count("SELECT count(*) FROM operations.external_operation WHERE type = 'payment.ledger_mismatch'")).isOne();
		// The tests run with scheduling off, so the bean is absent here: what makes it one in a running backend is read.
		assertThat(LedgerCheck.Scheduler.class).hasAnnotation(org.springframework.stereotype.Component.class);
		assertThat(LedgerCheck.Scheduler.class.getDeclaredMethod("run")
			.isAnnotationPresent(org.springframework.scheduling.annotation.Scheduled.class)).isTrue();
	}

	@Test
	void theHistoryCountsAConfirmedRefundOfALiveJob() throws Exception {
		confirmedAgreement("BUG_FIX");
		UUID orderId = created();
		ipn(paid(txnRef(orderId), "14000050", 700000), null).andExpect(jsonPath("$.RspCode").value("00"));
		this.mvc.perform(get("/api/v1/payments/history").with(as(this.lan, Role.CUSTOMER))).andExpect(jsonPath("$.refundedVnd").value(0));

		this.worker.runDue(Lane.VNPAY);

		this.mvc.perform(get("/api/v1/payments/history").with(as(this.lan, Role.CUSTOMER))).andExpect(jsonPath("$.refundedVnd").value(700000));
	}

	@Test
	void historiesAndBalancesShowEachSideItsOwnFiguresOnly() throws Exception {
		confirmedAgreement("BUG_FIX");
		UUID orderId = created();
		ipn(paid(txnRef(orderId), "14000040", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));
		UUID release = UUID.randomUUID();
		for (Object[] part : new Object[][] { { this.hung, 1000000L, 12 }, { this.vy, 7316429L, 88 } }) {
			this.jdbc.sql("""
					INSERT INTO payment.ledger_entry (id, operation_key, entry_type, job_id, product_id, milestone_id, amount_vnd,
					    party_account_id, split_version_no, share_percent, base_amount_vnd, created_at)
					SELECT :id, :key, 'RELEASE', job_id, product_id, milestone_id, :amount, :party, 1, :percent, 8316429, now()
					FROM payment.ledger_account WHERE milestone_id = :milestone
					""")
				.param("id", UUID.randomUUID()).param("key", "RELEASE:" + release + ":" + part[0]).param("amount", part[1])
				.param("party", part[0]).param("percent", part[2]).param("milestone", MILESTONE).update();
		}
		UUID other = member("Trần Quang Minh");

		String customer = this.mvc.perform(get("/api/v1/payments/history").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.releasedVnd").value(8316429))
			.andExpect(jsonPath("$.jobs[0].rows[0].kind").value("FUNDING"))
			.andExpect(jsonPath("$.jobs[0].milestones[0].releasedTotalVnd").value(8316429))
			.andReturn().getResponse().getContentAsString();
		String job7 = this.mvc.perform(get("/api/v1/jobs/" + this.job + "/funding").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].releasedTotalVnd").value(8316429))
			.andExpect(jsonPath("$.milestones[0].fundedVnd").value(800000))
			.andReturn().getResponse().getContentAsString();
		assertThat(customer + job7).as("CREW_SHARE never reaches the Customer (SG-55)").doesNotContain("7316429")
			.doesNotContain("1000000");

		this.mvc.perform(get("/api/v1/balance").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.balanceVnd").value(1000000))
			.andExpect(jsonPath("$.sentToCrewVnd").value(7316429))
			.andExpect(jsonPath("$.lines[0].crew[0].amountVnd").value(7316429))
			.andExpect(jsonPath("$.lines[0].crew[0].name").value("Lê Thảo Vy"));
		this.mvc.perform(get("/api/v1/balance").with(as(this.vy, Role.STUDENT)))
			.andExpect(jsonPath("$.balanceVnd").value(7316429))
			.andExpect(jsonPath("$.lines[0].yourPercent").value(88))
			.andExpect(jsonPath("$.lines[0].crew.length()").value(0));
		String otherBalance = this.mvc.perform(get("/api/v1/balance").with(as(other, Role.STUDENT)))
			.andExpect(jsonPath("$.balanceVnd").value(0)).andReturn().getResponse().getContentAsString();
		assertThat(otherBalance).doesNotContain("7316429");

		this.mvc.perform(get("/api/v1/mentor/jobs/" + this.job + "/funding").with(as(this.hung, Role.MENTOR)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.milestones[0].crewTermsVersionNo").doesNotExist())
			.andExpect(jsonPath("$.milestones[0].releases.length()").value(2))
			.andExpect(jsonPath("$.milestones[0].releases[0].splitVersionNo").value(1))
			.andExpect(jsonPath("$.milestones[0].releases[0].role").value("MENTOR"))
			.andExpect(jsonPath("$.milestones[0].releases[0].name").value("Đỗ Mạnh Hùng"))
			.andExpect(jsonPath("$.milestones[0].releases[1].role").value("CREW"))
			.andExpect(jsonPath("$.milestones[0].releases[1].name").value("Lê Thảo Vy"));
		this.mvc.perform(get("/api/v1/mentor/jobs/" + this.job + "/funding").with(as(this.vy, Role.STUDENT)))
			.andExpect(status().isNotFound());
	}

	/**
	 * R7, Story 21.5: the Agreement is confirmed with no member signed; J6's guard (FR-75) refuses Milestone 1's Payment
	 * Order until one signs, and then it is fundable.
	 */
	@Test
	void noPaymentOrderForMilestoneOneUntilAMemberSigns() throws Exception {
		confirmedAgreement("BUG_FIX");
		this.jdbc.sql("DELETE FROM job.crew_row WHERE job_id = :job").param("job", this.job).update();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/funding").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].fundable").value(false))
			.andExpect(jsonPath("$.milestones[0].blockedReason").value("NO_SIGNED_CREW"));
		order(jobVersion()).andExpect(status().is(422)).andExpect(jsonPath("$.code").value("GUARD_FAILED"))
			.andExpect(jsonPath("$.reason").value("NO_SIGNED_CREW"));
		assertThat(count("SELECT count(*) FROM payment.payment_order WHERE job_id = '" + this.job + "'")).isZero();

		signed(this.vy);
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/funding").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].fundable").value(true));
	}

	/**
	 * AD-49, R76 (Story 26.5): another running Job that is no Assessment, of a Product linked to the same repository,
	 * holds Milestone 1 back at J6; an Assessment on it does not count.
	 */
	@Test
	void anotherRunningJobOnTheSameRepositoryHoldsMilestoneOneBack() throws Exception {
		confirmedAgreement("BUG_FIX");
		long github = this.jdbc.sql("""
				SELECT p.repository_github_id FROM product.product p JOIN job.job j ON j.product_id = p.id WHERE j.id = :id
				""").param("id", this.job).query(Long.class).single();
		UUID other = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ đặt bàn, bản cũ', 'Đặt bàn.', ARRAY['LOVABLE'], :github,
				    'lan/so-dat-ban', 'User', 'main', '1.0', '1.0', '1.0', :now, :now)
				""").param("id", other).param("owner", this.lan).param("github", github).param("now", now).update();
		UUID running = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, mentor_account_id, selected_application_id, selected_at,
				    state, title, problem, expected, app_users, job_types, budget, deadline, rules, selection_days, opened_at,
				    lapses_at, version, created_at, updated_at)
				VALUES (:id, :product, :owner, :mentor, :application, :now, 'ACTIVE', 'Thêm nhắc lịch', 'Lỗi', 'Đúng', 'Khách',
				    ARRAY['NEW_FEATURE'], 'UNDER_2M', DATE '2026-12-01', '{"REVISION_ROUNDS":2}'::jsonb, 14, :now, :lapses, 1,
				    :now, :now)
				""").param("id", running).param("product", other).param("owner", this.lan).param("mentor", this.hung)
			.param("application", UUID.randomUUID()).param("now", now)
			.param("lapses", Timestamp.from(now.toInstant().plus(Duration.ofDays(14)))).update();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/funding").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].fundable").value(false))
			.andExpect(jsonPath("$.milestones[0].blockedReason").value("REPOSITORY_HAS_RUNNING_JOB"));
		order(jobVersion()).andExpect(status().is(422)).andExpect(jsonPath("$.reason").value("REPOSITORY_HAS_RUNNING_JOB"));

		this.jdbc.sql("UPDATE job.job SET job_types = ARRAY['ASSESSMENT'] WHERE id = :id").param("id", running).update();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/funding").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].fundable").value(true));
	}

	/** Story 20.4: the lock released the last member's row, so J6's guard fails until another member signs. */
	@Test
	void aLockedCrewMemberHoldsMilestoneOneBack() throws Exception {
		confirmedAgreement("BUG_FIX");
		UUID orderId = created();
		AccountLocked locked = new AccountLocked(UUID.randomUUID(), this.vy, this.clock.instant());
		new TransactionTemplate(this.transactions).executeWithoutResult(status -> this.events.publishEvent(locked));
		await().atMost(Duration.ofSeconds(10)).until(() -> count("SELECT count(*) FROM job.crew_row WHERE status = 'RELEASED'"
				+ " AND released_reason = 'LEFT' AND job_id = '" + this.job + "'") == 1);

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/funding").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].fundable").value(false))
			.andExpect(jsonPath("$.milestones[0].blockedReason").value("NO_SIGNED_CREW"));
		order(jobVersion()).andExpect(status().is(422)).andExpect(jsonPath("$.reason").value("NO_SIGNED_CREW"));

		ipn(paid(txnRef(orderId), "14000020", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));
		assertThat(orderStatus(orderId)).as("J6's Crew guard refused it").isEqualTo("UNAPPLIED");
		assertThat(refundReasons()).containsExactly("CREW_CHANGED 800000");
		assertThat(this.jdbc.sql("SELECT state FROM job.job WHERE id = :id").param("id", this.job).query(String.class).single())
			.isEqualTo("AGREEMENT");
	}

	/**
	 * Story 21.6 (FR-17, FR-41, AD-14), as on the lock path: the last member left before J6, so the phase is back to finding
	 * a Crew, no order can be made and the Customer's to-do closes; an order already open stays open and is refunded at its
	 * IPN with {@code CREW_CHANGED}, never voided, since a closed order would answer {@code ORDER_CLOSED}. The next signature
	 * opens the to-do again.
	 */
	@Test
	void theLastMemberLeavingHoldsMilestoneOneBack() throws Exception {
		confirmedAgreement("BUG_FIX");
		await().atMost(Duration.ofSeconds(10)).until(() -> openTodos("payment.fund_milestone", this.lan) == 1);
		UUID orderId = created();

		this.mvc.perform(post("/api/v1/jobs/" + this.job + "/crew/leave").with(as(this.vy, Role.STUDENT)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{}"))
			.andExpect(status().isNoContent());
		await().atMost(Duration.ofSeconds(10)).until(() -> openTodos("payment.fund_milestone", this.lan) == 0);

		assertThat(orderStatus(orderId)).as("an order already open stays open").isEqualTo("OPEN");
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/role").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.phase").value("FINDING_CREW"))
			.andExpect(jsonPath("$.noCrew").value(false));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/funding").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].fundable").value(false))
			.andExpect(jsonPath("$.milestones[0].blockedReason").value("NO_SIGNED_CREW"));
		order(jobVersion()).andExpect(status().is(422)).andExpect(jsonPath("$.code").value("GUARD_FAILED"))
			.andExpect(jsonPath("$.reason").value("NO_SIGNED_CREW"));

		ipn(paid(txnRef(orderId), "14000022", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));
		assertThat(orderStatus(orderId)).as("J6's Crew guard refused it").isEqualTo("UNAPPLIED");
		assertThat(refundReasons()).containsExactly("CREW_CHANGED 800000");
		assertThat(this.jdbc.sql("SELECT state FROM job.job WHERE id = :id").param("id", this.job).query(String.class).single())
			.isEqualTo("AGREEMENT");

		UUID an = member("Phan Văn An");
		signed(an);
		UUID row = this.jdbc.sql("SELECT id FROM job.crew_row WHERE member_account_id = :id").param("id", an).query(UUID.class).single();
		new TransactionTemplate(this.transactions).executeWithoutResult(status -> this.events
			.publishEvent(new CrewMemberAdded(UUID.randomUUID(), this.job, row, an, "AGREEMENT")));
		await().atMost(Duration.ofSeconds(10)).until(() -> openTodos("payment.fund_milestone", this.lan) == 1);
	}

	/** Story 21.6: the event reaches {@code payment} after a member signed again, so Milestone 1 can still be funded. */
	@Test
	void aCrewEmptiedEventWithASignedMemberPresentKeepsTheFundingToDoOpen() throws Exception {
		confirmedAgreement("BUG_FIX");
		await().atMost(Duration.ofSeconds(10)).until(() -> openTodos("payment.fund_milestone", this.lan) == 1);

		new TransactionTemplate(this.transactions).executeWithoutResult(status -> this.events
			.publishEvent(new CrewEmptied(UUID.randomUUID(), this.job, this.hung, "AGREEMENT", true, null)));
		await().atMost(Duration.ofSeconds(15))
			.until(() -> count("SELECT count(*) FROM platform.event_publication WHERE completion_date IS NULL") == 0);

		assertThat(openTodos("payment.fund_milestone", this.lan)).isOne();
	}

	/**
	 * Story 20.4 (AD-41): the lock committed but its listener has not run, so the member's row is still ACTIVE; J6
	 * counts it only while the account is unlocked, read under the Job lock, so Milestone 1 waits all the same.
	 */
	@Test
	void aLockWhoseListenerHasNotRunHoldsMilestoneOneBackToo() throws Exception {
		confirmedAgreement("BUG_FIX");
		UUID orderId = created();
		IdentityTestSupport.lock(this.jdbc, this.vy, "Vi phạm quy tắc");
		assertThat(count("SELECT count(*) FROM job.crew_row WHERE status = 'ACTIVE' AND job_id = '" + this.job + "'")).isOne();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/funding").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.milestones[0].fundable").value(false))
			.andExpect(jsonPath("$.milestones[0].blockedReason").value("NO_SIGNED_CREW"));
		order(jobVersion()).andExpect(status().is(422)).andExpect(jsonPath("$.code").value("GUARD_FAILED"))
			.andExpect(jsonPath("$.reason").value("NO_SIGNED_CREW"));

		ipn(paid(txnRef(orderId), "14000021", 800000), null).andExpect(jsonPath("$.RspCode").value("00"));
		assertThat(orderStatus(orderId)).as("J6's Crew guard refused it").isEqualTo("UNAPPLIED");
		assertThat(refundReasons()).containsExactly("CREW_CHANGED 800000");
	}

	// ---- The way to a confirmed Agreement ----------------------------------------------------

	private void confirmedAgreement(String jobType) throws Exception {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		UUID product = product(this.lan);
		this.job = UUID.randomUUID();
		Instant now = this.clock.instant();
		this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, problem, expected, app_users,
				    job_types, budget, deadline, rules, selection_days, opened_at, lapses_at, version, created_at, updated_at)
				VALUES (:id, :product, :owner, 'OPEN', 'Sửa lỗi đặt bàn', 'Lỗi', 'Đúng', 'Khách', ARRAY[:type],
				    'UNDER_2M', DATE '2026-12-01', '{"REVISION_ROUNDS":2}'::jsonb, 14, :now, :lapses, 1, :now, :now)
				""")
			.param("id", this.job).param("product", product).param("owner", this.lan).param("type", jobType)
			.param("now", Timestamp.from(now)).param("lapses", Timestamp.from(now.plus(Duration.ofDays(14)))).update();
		this.hung = TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng", List.of(TestPeople.REACT),
				"React");
		this.vy = member("Lê Thảo Vy");
		UUID application = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO matching.application (id, job_id, product_id, customer_account_id, mentor_account_id, status,
				    price_vnd, timeline_days, approach, public_code_notice_version, submitted_at)
				VALUES (:id, :job, :product, :lan, :hung, 'SUBMITTED', 800000, 7, 'Cách làm', '1.0', :now)
				""")
			.param("id", application).param("job", this.job).param("product", product).param("lan", this.lan)
			.param("hung", this.hung).param("now", Timestamp.from(now)).update();
		this.mvc.perform(post("/api/v1/jobs/" + this.job + "/applications/" + application + "/select")
			.with(as(this.lan, Role.CUSTOMER)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"version\":1}")).andExpect(status().isOk());
		this.mvc.perform(post("/api/v1/mentor/jobs/" + this.job + "/nda").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"ndaVersion\":\"2.0\",\"commitEmailNoticeAcknowledged\":true}")).andExpect(status().isNoContent());
		boolean assessment = "ASSESSMENT".equals(jobType);
		UUID milestone = assessment ? UUID.fromString(JsonPath.read(this.mvc.perform(get("/api/v1/mentor/jobs/" + this.job + "/agreement")
			.with(as(this.hung, Role.MENTOR))).andReturn().getResponse().getContentAsString(), "$.content.milestones[0].id")) : MILESTONE;
		this.mvc.perform(put("/api/v1/mentor/jobs/" + this.job + "/agreement").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"revision":0,"scope":"Sửa lỗi hai khách đặt trùng bàn.","priceVnd":800000,"skillIds":[],
					 "milestones":[{"id":"%s","title":"Sửa lỗi trùng giờ","priceVnd":800000,"dueOn":"2026-11-20","revisionRounds":2,
					   "criteria":[{"id":"%s","statement":"Hai khách không đặt trùng bàn","checkSteps":"1. Mở. 2. Đặt."}]}],
					 "externalAccess":[]}
					""".formatted(milestone, UUID.randomUUID()))).andExpect(status().isOk());
		this.mvc.perform(post("/api/v1/mentor/jobs/" + this.job + "/agreement/share").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1}")).andExpect(status().isOk());
		signed(this.vy);
		this.mvc.perform(post("/api/v1/jobs/" + this.job + "/agreement/approve").with(as(this.lan, Role.CUSTOMER)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"version\":%d,\"versionNo\":1,\"freezeCommitment\":%s,\"liveAccessIds\":[]}".formatted(jobVersion(), !assessment)))
			.andExpect(status().isNoContent());
		this.mvc.perform(post("/api/v1/mentor/jobs/" + this.job + "/agreement/confirm").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"version\":%d,\"crewVersion\":%d}".formatted(jobVersion(), crewVersion())))
			.andExpect(status().isOk());
		await().atMost(Duration.ofSeconds(10)).until(() -> openTodos("payment.fund_milestone", this.lan) == 1);
	}

	// ---- Helpers ----------------------------------------------------------------------------

	/** A member who signed (Story 21.5): an {@code ACTIVE} row, as {@code job.activateCrew} leaves it. */
	private void signed(UUID member) {
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :member, 'ACTIVE', :now, :now, :now)
				""").param("id", UUID.randomUUID()).param("job", this.job).param("member", member).param("now", now).update();
		this.jdbc.sql("UPDATE job.job SET crew_version = crew_version + 1 WHERE id = :id").param("id", this.job).update();
	}

	private ResultActions order(long version) throws Exception {
		UUID milestone = this.jdbc.sql("SELECT id FROM job.milestone WHERE job_id = :job AND removed_at IS NULL ORDER BY position LIMIT 1")
			.param("job", this.job).query(UUID.class).single();
		return this.mvc.perform(post("/api/v1/jobs/" + this.job + "/milestones/" + milestone + "/payment-orders")
			.with(as(this.lan, Role.CUSTOMER)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"version\":" + version + "}"));
	}

	private UUID created() throws Exception {
		return UUID.fromString(JsonPath.read(order(jobVersion()).andExpect(status().isCreated()).andReturn().getResponse()
			.getContentAsString(), "$.id"));
	}

	/**
	 * A Change Request that sets Milestone 1's price and nothing else (FR-36): the Mentor proposes it with its impact,
	 * the Customer approves, and the Mentor confirms, each on the Job version in force.
	 */
	private void changePrice(long priceVnd) throws Exception {
		this.mvc.perform(post("/api/v1/boards/" + this.job + "/change-requests").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"impact\":\"Đổi giá giai đoạn 1\",\"items\":[],\"version\":" + jobVersion() + ",\"milestones\":[{\"milestoneId\":\""
					+ MILESTONE + "\",\"priceVnd\":" + priceVnd + ",\"remove\":false}]}"))
			.andExpect(status().isCreated());
		String request = this.jdbc.sql("SELECT id::text FROM job.change_request WHERE job_id = :job").param("job", this.job)
			.query(String.class).single();
		this.mvc.perform(post("/api/v1/change-requests/" + request + "/approve").with(as(this.lan, Role.CUSTOMER)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"version\":" + jobVersion() + "}"))
			.andExpect(status().isOk());
		this.mvc.perform(post("/api/v1/change-requests/" + request + "/confirm").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"version\":" + jobVersion() + "}"))
			.andExpect(status().isOk());
	}

	/** What VNPay sends for a paid order. */
	private static Map<String, String> paid(String txnRef, String transactionNo, long amountVnd) {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("vnp_Amount", Long.toString(amountVnd * 100));
		fields.put("vnp_BankCode", "NCB");
		fields.put("vnp_OrderInfo", "Thanh toan Giai doan 1");
		fields.put("vnp_PayDate", "20261020100500");
		fields.put("vnp_ResponseCode", "00");
		fields.put("vnp_TmnCode", TMN);
		fields.put("vnp_TransactionNo", transactionNo);
		fields.put("vnp_TransactionStatus", "00");
		fields.put("vnp_TxnRef", txnRef);
		return fields;
	}

	/** The IPN as VNPay calls it, signed with the merchant's secret unless a hash is given. */
	private ResultActions ipn(Map<String, String> fields, String hash) throws Exception {
		MockHttpServletRequestBuilder request = get("/webhooks/vnpay/ipn");
		fields.forEach(request::param);
		request.param("vnp_SecureHash", hash != null ? hash : VnpaySigner.hmacSha512(SECRET, VnpaySigner.queryHashData(fields)));
		return this.mvc.perform(request).andExpect(status().isOk());
	}

	private List<String> refundReasons() {
		return this.jdbc.sql("SELECT reason || ' ' || amount_vnd FROM payment.refund ORDER BY requested_at").query(String.class).list();
	}

	private String txnRef(UUID orderId) {
		return this.jdbc.sql("SELECT txn_ref FROM payment.payment_order WHERE id = :id").param("id", orderId).query(String.class).single();
	}

	private String orderStatus(UUID orderId) {
		return this.jdbc.sql("SELECT status FROM payment.payment_order WHERE id = :id").param("id", orderId).query(String.class).single();
	}

	private UUID member(String name) {
		return TestPeople.student(this.jdbc, name, true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
	}

	/** An Administrator with credentials, as {@code Administrators.activeIds} counts them. */
	private UUID administrator() {
		UUID admin = IdentityTestSupport.insertAccount(this.jdbc, Role.ADMINISTRATOR, null);
		this.jdbc.sql("""
				INSERT INTO identity.administrator_credential (account_id, email, display_name, password_hash,
				    totp_key_version, totp_nonce, totp_ciphertext, created_at)
				VALUES (:id, :email, 'Quản trị', '$argon2id$x', 1, '\\x00'::bytea, '\\x00'::bytea, now())
				""").param("id", admin).param("email", "qt-" + admin.toString().substring(0, 8) + "@vibefix.vn").update();
		return admin;
	}

	private long crewVersion() {
		return this.jdbc.sql("SELECT crew_version FROM job.job WHERE id = :id").param("id", this.job).query(Long.class).single();
	}

	private long jobVersion() {
		return this.jdbc.sql("SELECT version FROM job.job WHERE id = :id").param("id", this.job).query(Long.class).single();
	}

	private long notifications(String type, UUID account) {
		return this.jdbc.sql("SELECT count(*) FROM notification.notification WHERE type = :type AND account_id = :account")
			.param("type", type).param("account", account).query(Long.class).single();
	}

	private long openTodos(String key, UUID account) {
		return this.jdbc.sql("""
				SELECT count(*) FROM notification.todo WHERE todo_key = :key AND account_id = :account AND closed_at IS NULL
				""").param("key", key).param("account", account).query(Long.class).single();
	}

	private long count(String sql) {
		return this.jdbc.sql(sql).query(Long.class).single();
	}

	/** A Product of {@code owner}'s, bound to a Source App installation of its own (Story 23.5b). */
	private UUID product(UUID owner) {
		UUID id = UUID.randomUUID();
		long github = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
		Timestamp now = Timestamp.from(MutableClock.DEFAULT_INSTANT);
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, ai_tools, repository_github_id,
				    repository_full_name, repository_owner_type, repository_default_branch, public_notice_version,
				    copy_permission_version, detection_notice_version, acknowledged_at, created_at)
				VALUES (:id, :owner, 'Sổ đặt bàn Quán Mây', 'Đặt bàn.', ARRAY['LOVABLE'], :github,
				    'lan/so-dat-ban', 'User', 'main', '1.0', '1.0', '1.0', :now, :now)
				""")
			.param("id", id).param("owner", owner).param("github", github).param("now", now).update();
		SOURCE.bind(this.jdbc, id, owner, github, "lan/so-dat-ban");
		return id;
	}

	private RequestPostProcessor as(UUID account, Role role) {
		return IdentityTestSupport.signedIn(this.sessions, account, role, this.clock.instant());
	}

	private static Path secretFile() {
		try {
			Path file = Files.createTempFile("vnpay-hash-secret-", ".txt");
			Files.writeString(file, SECRET);
			file.toFile().deleteOnExit();
			return file;
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	/** GitHub answering, through the Customer's Source App, that the Source Repository has no contributor yet. */
	private static HttpServer start() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/", exchange -> {
				if (SOURCE.answer(exchange)) {
					return;
				}
				boolean contributors = exchange.getRequestURI().getPath().endsWith("/contributors");
				byte[] body = (contributors ? "[]" : "{}").getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().add("Content-Type", "application/json");
				exchange.sendResponseHeaders(contributors ? 200 : 404, body.length);
				try (OutputStream out = exchange.getResponseBody()) {
					out.write(body);
				}
			});
			server.start();
			return server;
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

}
