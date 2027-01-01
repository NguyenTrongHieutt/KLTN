package vn.vibefix.payment.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.operations.FailedOperations;
import vn.vibefix.operations.Lane;
import vn.vibefix.operations.internal.OperationWorker;
import vn.vibefix.support.HeldCrewJob;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.timers.internal.DeadlinePoller;

/**
 * AD-14 (audit M2): an order still open after its 15 minutes is reconciled with VNPay's {@code querydr} before it
 * expires, against a local stub that signs its answers as the sandbox does. A payment VNPay took whose IPN never came
 * is booked as the IPN would have booked it; an order nobody paid expires and the Customer is told; a payment VNPay
 * calls not completed yet is asked about again for ten minutes; an answer that is none (unsigned, {@code 94}) is asked
 * again later, and the order waits meanwhile; when VNPay never answers, or answers what cannot be booked, the order
 * expires and the query waits for an Administrator (FR-64); and an order whose query ended without settling it still
 * expires, while one whose query is still under way goes on waiting. The hash secret is fake, built at run time.
 */
class OrderReconcileIT extends IntegrationTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String TMN = "RECONTMN";

	private static final String SECRET = "order-reconcile-it-" + UUID.randomUUID();

	private static final Path SECRET_FILE = secretFile();

	/** What the stub says of one payment. */
	private record Reply(String code, String status, boolean signed, String amount, String transactionNo) {

		static final Reply NOT_COMPLETED = new Reply("00", "01", true, "20000000", "0");

		static Reply paid(String transactionNo) {
			return new Reply("00", "00", true, "20000000", transactionNo);
		}

	}

	/** The stub's answer by payment reference; any other reference gets {@link #DEFAULT}. */
	private static final Map<String, Reply> REPLIES = new ConcurrentHashMap<>();

	private static final AtomicReference<Reply> DEFAULT = new AtomicReference<>(Reply.NOT_COMPLETED);

	/** Fields the stub writes into its {@code querydr} answer in place of its own, before it signs. */
	private static final Map<String, String> OVERRIDES = new ConcurrentHashMap<>();

	/** Each {@code querydr} request as VNPay received it, with {@code verified} when its hash checked out. */
	private static final List<Map<String, String>> QUERIES = Collections.synchronizedList(new ArrayList<>());

	private static final HttpServer VNPAY = start();

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private DeadlinePoller poller;

	@Autowired
	private OperationWorker worker;

	@Autowired
	private FailedOperations failedOperations;

	private HeldCrewJob world;

	@DynamicPropertySource
	static void merchant(DynamicPropertyRegistry registry) {
		registry.add("vibefix.payment.refund-gateway", () -> "vnpay");
		registry.add("vibefix.payment.vnpay.tmn-code", () -> TMN);
		registry.add("vibefix.payment.vnpay.hash-secret-file", SECRET_FILE::toString);
		registry.add("vibefix.payment.vnpay.return-url", () -> "http://localhost:5173/thanh-toan");
		registry.add("vibefix.payment.vnpay.api-url",
				() -> "http://127.0.0.1:" + VNPAY.getAddress().getPort() + "/merchant_webapi/api/transaction");
		registry.add("vibefix.payment.vnpay.allow-local-stub", () -> "true");
	}

	@AfterAll
	static void stop() {
		VNPAY.stop(0);
	}

	/** A Held Milestone of one million whose Change Request to 1,200,000 waits for a top-up of 200,000. */
	@BeforeEach
	void aRequestThatWaitsForItsTopUp() throws Exception {
		REPLIES.clear();
		OVERRIDES.clear();
		DEFAULT.set(Reply.NOT_COMPLETED);
		QUERIES.clear();
		this.world = HeldCrewJob.create(this.jdbc, this.clock.instant());
		this.mvc.perform(post("/api/v1/boards/" + this.world.job() + "/change-requests").with(as(this.world.hung(), Role.MENTOR))
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"impact\":\"Đổi giá giai đoạn 1\",\"items\":[],\"version\":" + version() + ",\"milestones\":[{\"milestoneId\":\""
					+ this.world.milestone() + "\",\"priceVnd\":1200000,\"remove\":false}]}"))
			.andExpect(status().isCreated());
		String request = text("SELECT id::text FROM job.change_request WHERE job_id = '" + this.world.job() + "'");
		command(this.world.lan(), Role.CUSTOMER, request, "approve");
		command(this.world.hung(), Role.MENTOR, request, "confirm");
		assertThat(requestStatus()).isEqualTo("AWAITING_TOP_UP");
	}

	/**
	 * The Customer paid, and the IPN never came. At the order's expiry the System asks VNPay, which says it is paid: the
	 * payment is booked and applies the request, as its IPN would have. The order was not told failed meanwhile, and an
	 * IPN that comes after all is a replay.
	 */
	@Test
	void anOrderPaidAtVnpayWhoseIpnNeverCameIsAppliedAtItsExpiry() throws Exception {
		UUID order = topUpOrder();
		REPLIES.put(txnRef(order), Reply.paid("15720001"));

		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();

		assertThat(orderStatus(order)).as("it waits for VNPay's answer").isEqualTo("OPEN");
		assertThat(reconcile(order)).isEqualTo("PENDING ");
		assertThat(count("SELECT priority FROM operations.external_operation WHERE type = 'payment.order_reconcile'"))
			.as("refunds, at priority 0, go first in the VNPay lane").isOne();
		assertThat(this.jdbc.sql("""
				SELECT generation || ' ' || status FROM timers.deadline WHERE kind = 'payment.order_expiry' AND subject_id = :id
				ORDER BY generation
				""").param("id", order).query(String.class).list()).containsExactly("OPEN FIRED", "UNSETTLED PENDING");
		assertThat(notifications("payment.payment_failed")).isZero();
		assertThat(QUERIES).as("VNPay is asked outside the Deadline's transaction").isEmpty();

		this.worker.runDue(Lane.VNPAY);

		assertThat(orderStatus(order)).isEqualTo("PAID");
		assertThat(reconcile(order)).isEqualTo("SUCCEEDED ");
		assertThat(requestStatus()).isEqualTo("APPLIED");
		assertThat(count("SELECT price_vnd FROM job.milestone WHERE id = '" + this.world.milestone() + "'")).isEqualTo(1_200_000);
		assertThat(text("""
				SELECT amount_vnd || ' ' || vnp_transaction_no FROM payment.ledger_entry
				WHERE entry_type = 'FUND' AND bucket = 'CHANGE_REQUEST' AND payment_order_id = '%s'
				""".formatted(order))).isEqualTo("200000 15720001");
		assertThat(count("SELECT amount_vnd FROM payment.ledger_entry WHERE entry_type = 'TOPUP_APPLIED' AND payment_order_id = '"
				+ order + "'")).isEqualTo(200_000);
		assertThat(notifications("payment.payment_received")).isOne();
		assertThat(notifications("payment.payment_failed")).isZero();
		assertThat(QUERIES).hasSize(1);
		assertThat(QUERIES.get(0)).containsEntry("verified", "true")
			.containsEntry("vnp_Command", "querydr")
			.containsEntry("vnp_TxnRef", txnRef(order))
			.containsEntry("vnp_TransactionDate", VnpaySandbox.TIME.format(this.jdbc
				.sql("SELECT created_at FROM payment.payment_order WHERE id = :id")
				.param("id", order)
				.query(java.sql.Timestamp.class)
				.single()
				.toInstant()));

		assertThat(ipn(paid(txnRef(order), "15720001", 200_000))).as("the IPN after all").isEqualTo("02");
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'FUND' AND payment_order_id = '" + order
				+ "'")).isOne();
	}

	/**
	 * Nobody paid: VNPay says the payment failed or was reversed, or that it knows no such payment. The order expires,
	 * the Customer is told, and the request goes on waiting for its top-up.
	 */
	@ParameterizedTest
	@CsvSource({ "00,02", "00,04", "91,''" })
	void anOrderNobodyPaidExpiresOnceVnpaySaysSo(String code, String status) throws Exception {
		UUID order = topUpOrder();
		DEFAULT.set(new Reply(code, status, true, "20000000", "0"));

		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();
		this.worker.runDue(Lane.VNPAY);

		assertThat(orderStatus(order)).isEqualTo("EXPIRED");
		assertThat(reconcile(order)).isEqualTo("SUCCEEDED ");
		assertThat(notifications("payment.payment_failed")).isOne();
		assertThat(requestStatus()).isEqualTo("AWAITING_TOP_UP");
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE payment_order_id = '" + order + "'")).isZero();
	}

	/**
	 * The Customer is still paying when the order's 15 minutes end: VNPay calls the payment not completed yet. That is
	 * no final answer. The order waits, nobody is told it failed, and VNPay is asked again five minutes later, when the
	 * payment has gone through: it is booked.
	 */
	@Test
	void aPaymentNotCompletedYetIsAskedAboutAgainAndBookedOnceItIs() throws Exception {
		UUID order = topUpOrder();
		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();
		this.worker.runDue(Lane.VNPAY);

		assertThat(orderStatus(order)).isEqualTo("OPEN");
		assertThat(text("SELECT status || ' ' || attempt_count FROM operations.external_operation WHERE type = 'payment.order_reconcile'"
				+ " AND payload ->> 'orderId' = '" + order + "'")).as("asking while it is not completed uses up no attempt")
			.isEqualTo("PENDING 0");
		assertThat(notifications("payment.payment_failed")).isZero();
		this.worker.runDue(Lane.VNPAY);
		assertThat(QUERIES).as("not asked again at once").hasSize(1);

		REPLIES.put(txnRef(order), Reply.paid("15720008"));
		this.clock.advance(Duration.ofMinutes(2));
		this.worker.runDue(Lane.VNPAY);
		assertThat(QUERIES).as("a query repeated within minutes gets no answer from VNPay (Spike S2)").hasSize(1);
		this.clock.advance(Duration.ofMinutes(3));
		this.worker.runDue(Lane.VNPAY);

		assertThat(QUERIES).hasSize(2);
		assertThat(orderStatus(order)).isEqualTo("PAID");
		assertThat(requestStatus()).isEqualTo("APPLIED");
	}

	/**
	 * Ten minutes after the order's expiry VNPay still calls its payment not completed, or still answers, unsigned,
	 * that it knows no such payment. The order then expires and the Customer is told, so that nobody waits on. Neither
	 * answer is VNPay's signed word that nobody paid, so the query is not closed on it: VNPay is asked on through the
	 * query's attempts, and only when the last one says the same does the query end, with nothing for an Administrator,
	 * since an order nobody paid is no failure.
	 */
	@ParameterizedTest
	@CsvSource({ "00,01,true,VNPAY_PAYMENT_PENDING", "91,'',false,VNPAY_UNSIGNED_ANSWER" })
	void anOrderStillNotPaidTenMinutesAfterItsExpiryExpiresAndIsAskedAboutToTheLastAttempt(String code, String status,
			boolean signed, String pending) throws Exception {
		UUID order = topUpOrder();
		DEFAULT.set(new Reply(code, status, signed, "20000000", "0"));
		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();

		for (int asked = 0; asked < 12 && "OPEN".equals(orderStatus(order)); asked++) {
			this.worker.runDue(Lane.VNPAY);
			this.clock.advance(Duration.ofMinutes(5));
		}

		assertThat(orderStatus(order)).isEqualTo("EXPIRED");
		assertThat(QUERIES).as("at minutes 16 and 21 it waits, at minute 26 the order stops waiting").hasSize(3);
		assertThat(reconcile(order)).as("the query goes on").isEqualTo("PENDING " + pending);
		assertThat(notifications("payment.payment_failed")).isOne();
		assertThat(requestStatus()).isEqualTo("AWAITING_TOP_UP");

		for (int attempt = 0; attempt < 12 && reconcile(order).startsWith("PENDING"); attempt++) {
			this.clock.advance(Duration.ofHours(2));
			this.worker.runDue(Lane.VNPAY);
		}

		assertThat(reconcile(order)).isEqualTo("SUCCEEDED ");
		assertThat(QUERIES).as("six attempts, the first of them the query at minute 26").hasSize(8);
		assertThat(this.failedOperations.findAll()).extracting(FailedOperations.FailedOperation::type)
			.doesNotContain("payment.order_reconcile");
		assertThat(notifications("payment.payment_failed")).isOne();
	}

	/**
	 * The payment goes through after the order stopped waiting, and its IPN never comes. A later attempt of the query
	 * finds it: the order is closed by then, so the money is booked unapplied and refunded.
	 */
	@Test
	void aPaymentThatGoesThroughAfterTheWaitIsStillFoundAndRefunded() throws Exception {
		UUID order = topUpOrder();
		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();
		for (int asked = 0; asked < 12 && "OPEN".equals(orderStatus(order)); asked++) {
			this.worker.runDue(Lane.VNPAY);
			this.clock.advance(Duration.ofMinutes(5));
		}
		assertThat(orderStatus(order)).isEqualTo("EXPIRED");

		REPLIES.put(txnRef(order), Reply.paid("15720012"));
		this.clock.advance(Duration.ofMinutes(2));
		this.worker.runDue(Lane.VNPAY);

		assertThat(reconcile(order)).isEqualTo("SUCCEEDED ");
		assertThat(orderStatus(order)).isEqualTo("UNAPPLIED");
		assertThat(this.jdbc.sql("SELECT reason || ' ' || amount_vnd FROM payment.refund WHERE payment_order_id = :id")
			.param("id", order)
			.query(String.class)
			.list()).containsExactly("ORDER_CLOSED 200000");
	}

	/**
	 * A paid answer is booked only when it is about this order's payment: its reference, its terminal and a payment, not
	 * a refund, with a transaction number. Any other is booked nowhere, and an Administrator is asked to look.
	 */
	@ParameterizedTest
	@CsvSource({ "vnp_TxnRef,SOMEOTHERREFERENCE,VNPAY_QUERY_MISMATCH", "vnp_TmnCode,OTHERTMN,VNPAY_QUERY_MISMATCH",
			"vnp_TransactionType,02,VNPAY_QUERY_MISMATCH", "vnp_TransactionNo,'',VNPAY_QUERY_UNREADABLE" })
	void aPaidAnswerAboutAnotherPaymentIsBookedNowhere(String field, String value, String code) throws Exception {
		UUID order = topUpOrder();
		REPLIES.put(txnRef(order), Reply.paid("15720013"));
		OVERRIDES.put(field, value);

		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();
		this.worker.runDue(Lane.VNPAY);

		assertThat(reconcile(order)).isEqualTo("FAILED " + code);
		assertThat(orderStatus(order)).isEqualTo("EXPIRED");
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE payment_order_id = '" + order + "'")).isZero();
		assertThat(requestStatus()).isEqualTo("AWAITING_TOP_UP");
		settled();
	}

	/**
	 * The merchant's setting is missing when the order is asked about, as after a start without the integrations. That
	 * is no answer: the order waits, and once the setting is back VNPay is asked and the payment is booked.
	 */
	@Test
	void aMerchantSettingMissingAtTheQueryIsNoAnswerAndIsAskedOnceItIsBack() throws Exception {
		UUID order = topUpOrder();
		REPLIES.put(txnRef(order), Reply.paid("15720009"));
		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();
		Path away = SECRET_FILE.resolveSibling(SECRET_FILE.getFileName() + ".away");
		Files.move(SECRET_FILE, away);
		try {
			this.worker.runDue(Lane.VNPAY);

			assertThat(orderStatus(order)).isEqualTo("OPEN");
			assertThat(reconcile(order)).isEqualTo("PENDING VNPAY_NOT_CONFIGURED");
			assertThat(QUERIES).isEmpty();
		}
		finally {
			Files.move(away, SECRET_FILE);
		}
		this.clock.advance(Duration.ofMinutes(2));
		this.worker.runDue(Lane.VNPAY);

		assertThat(orderStatus(order)).isEqualTo("PAID");
		assertThat(reconcile(order)).isEqualTo("SUCCEEDED ");
	}

	/** An answer that is no JSON, as a gateway's error page, is no answer either. */
	@Test
	void anAnswerThatIsNotVnpaysIsNoAnswer() throws Exception {
		UUID order = topUpOrder();
		DEFAULT.set(new Reply("BAD_GATEWAY", "", false, "", ""));

		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();
		this.worker.runDue(Lane.VNPAY);

		assertThat(orderStatus(order)).isEqualTo("OPEN");
		assertThat(reconcile(order)).isEqualTo("PENDING VNPAY_UNSIGNED_ANSWER");
		assertThat(notifications("payment.payment_failed")).isZero();
	}

	/**
	 * The backend was down from before the order's expiry until hours after it, and every IPN was lost. Back up, it asks
	 * VNPay before anything expires the order: the payment is applied, not refunded, and nobody is told it failed.
	 */
	@Test
	void anOrderAskedAboutLongAfterItsExpiryIsNotExpiredBeforeVnpayAnswers() throws Exception {
		UUID order = topUpOrder();
		REPLIES.put(txnRef(order), Reply.paid("15720011"));

		this.clock.advance(Duration.ofHours(3));
		this.poller.runDue();

		assertThat(orderStatus(order)).as("it waits for VNPay's answer").isEqualTo("OPEN");
		assertThat(this.jdbc.sql("""
				SELECT due_at FROM timers.deadline WHERE kind = 'payment.order_expiry' AND generation = 'UNSETTLED'
				    AND subject_id = :id AND status = 'PENDING'
				""").param("id", order).query(java.sql.Timestamp.class).single().toInstant())
			.as("the second Deadline is counted from now, when VNPay is asked, not from an expiry hours back")
			.isEqualTo(this.clock.instant().plus(Duration.ofHours(2)));
		this.worker.runDue(Lane.VNPAY);

		assertThat(orderStatus(order)).isEqualTo("PAID");
		assertThat(requestStatus()).isEqualTo("APPLIED");
		assertThat(notifications("payment.payment_failed")).isZero();
	}

	/**
	 * The backend stopped after the order's expiry, with the query requested and not yet run, and came back hours
	 * later. The order's second Deadline is due, but the query is still under way: the order waits for it, and the
	 * payment is applied.
	 */
	@Test
	void anOrderWhoseQueryIsStillUnderWayIsNotExpiredByItsSecondDeadline() throws Exception {
		UUID order = topUpOrder();
		REPLIES.put(txnRef(order), Reply.paid("15720014"));
		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();

		this.clock.advance(Duration.ofHours(3));
		this.poller.runDue();

		assertThat(orderStatus(order)).isEqualTo("OPEN");
		assertThat(notifications("payment.payment_failed")).isZero();
		this.worker.runDue(Lane.VNPAY);
		assertThat(orderStatus(order)).isEqualTo("PAID");

		this.clock.advance(Duration.ofMinutes(1));
		this.poller.runDue();
		assertThat(text("SELECT status FROM timers.deadline WHERE kind = 'payment.order_expiry' AND generation = 'UNSETTLED'"
				+ " AND subject_id = '" + order + "'")).isEqualTo("OBSOLETE");
		assertThat(notifications("payment.payment_failed")).isZero();
	}

	/**
	 * The query fails in a way nobody foresaw, here a booking that cannot be written, on every attempt: it ends failed
	 * and has not expired the order. The order's second Deadline does, two hours after the query was asked for, and the
	 * Customer is told, so that no order waits for good.
	 */
	@Test
	void anOrderWhoseQueryFailedUnforeseenStillExpires() throws Exception {
		UUID order = topUpOrder();
		REPLIES.put(txnRef(order), Reply.paid("15720010"));
		// The ledger key this payment would be booked under is taken by an entry of another transaction number.
		this.jdbc.sql("""
				INSERT INTO payment.ledger_entry (id, operation_key, entry_type, bucket, job_id, product_id, milestone_id,
				    amount_vnd, vnp_transaction_no, created_at)
				VALUES (:id, 'FUND:15720010', 'FUND', 'UNAPPLIED', :job, :product, :milestone, 1, 'ANOTHER-NUMBER', now())
				""").param("id", UUID.randomUUID()).param("job", this.world.job()).param("product", this.world.product())
			.param("milestone", this.world.milestone()).update();
		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();

		for (int attempt = 0; attempt < 12 && !reconcile(order).startsWith("FAILED"); attempt++) {
			this.worker.runDue(Lane.VNPAY);
			this.clock.advance(Duration.ofHours(1));
		}
		assertThat(reconcile(order)).isEqualTo("FAILED UNEXPECTED");
		assertThat(orderStatus(order)).as("the query never got to expire it").isEqualTo("OPEN");
		assertThat(requestStatus()).as("the booking that failed left nothing behind").isEqualTo("AWAITING_TOP_UP");
		settled();

		this.poller.runDue();

		assertThat(orderStatus(order)).isEqualTo("EXPIRED");
		assertThat(notifications("payment.payment_failed")).isOne();
	}

	/**
	 * Spike S2: an unsigned {@code 94} "Request is duplicated" is no answer about the payment. The order waits, nobody
	 * is told anything, and VNPay is asked again after a while; its answer then settles the order.
	 */
	@Test
	void anAnswerThatIsNoneIsAskedAgainLaterAndTheOrderWaits() throws Exception {
		UUID order = topUpOrder();
		DEFAULT.set(new Reply("94", "", false, "", ""));

		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();
		this.worker.runDue(Lane.VNPAY);

		assertThat(orderStatus(order)).isEqualTo("OPEN");
		assertThat(text("SELECT status || ' ' || attempt_count FROM operations.external_operation WHERE type = 'payment.order_reconcile'"
				+ " AND payload ->> 'orderId' = '" + order + "'")).isEqualTo("PENDING 1");
		assertThat(notifications("payment.payment_failed")).isZero();
		this.worker.runDue(Lane.VNPAY);
		assertThat(QUERIES).as("not asked again at once").hasSize(1);

		REPLIES.put(txnRef(order), Reply.paid("15720003"));
		this.clock.advance(Duration.ofMinutes(2));
		this.worker.runDue(Lane.VNPAY);

		assertThat(QUERIES).hasSize(2);
		assertThat(QUERIES.get(0).get("vnp_RequestId")).as("each query is a request of its own")
			.isNotEqualTo(QUERIES.get(1).get("vnp_RequestId"));
		assertThat(orderStatus(order)).isEqualTo("PAID");
		assertThat(requestStatus()).isEqualTo("APPLIED");
	}

	/**
	 * VNPay never gives an answer. After the last attempt the order expires, so that it does not wait for good, and the
	 * query waits in the Administrator's queue. Retried there once VNPay answers, it finds the payment: the order is
	 * closed by then, so the money is booked unapplied and refunded.
	 */
	@Test
	void anOrderVnpayNeverAnswersForExpiresAndItsQueryWaitsForAnAdministrator() throws Exception {
		UUID order = topUpOrder();
		DEFAULT.set(new Reply("94", "", false, "", ""));
		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();

		for (int attempt = 0; attempt < 12 && !reconcile(order).startsWith("FAILED"); attempt++) {
			assertThat(orderStatus(order)).as("it waits while attempts are left").isEqualTo("OPEN");
			this.worker.runDue(Lane.VNPAY);
			this.clock.advance(Duration.ofHours(2));
		}

		assertThat(reconcile(order)).isEqualTo("FAILED VNPAY_UNSIGNED_ANSWER");
		assertThat(QUERIES).hasSize(6);
		assertThat(orderStatus(order)).isEqualTo("EXPIRED");
		assertThat(notifications("payment.payment_failed")).isOne();
		settled();

		REPLIES.put(txnRef(order), Reply.paid("15720004"));
		UUID operation = this.jdbc
			.sql("SELECT id FROM operations.external_operation WHERE type = 'payment.order_reconcile' AND payload ->> 'orderId' = :id")
			.param("id", order.toString())
			.query(UUID.class)
			.single();
		assertThat(this.failedOperations.retry(operation)).isTrue();
		this.worker.runDue(Lane.VNPAY);

		assertThat(reconcile(order)).isEqualTo("SUCCEEDED ");
		assertThat(orderStatus(order)).isEqualTo("UNAPPLIED");
		assertThat(text("""
				SELECT amount_vnd || ' ' || vnp_transaction_no FROM payment.ledger_entry
				WHERE entry_type = 'FUND' AND bucket = 'UNAPPLIED' AND payment_order_id = '%s'
				""".formatted(order))).isEqualTo("200000 15720004");
		assertThat(this.jdbc.sql("SELECT reason || ' ' || amount_vnd FROM payment.refund WHERE payment_order_id = :id")
			.param("id", order)
			.query(String.class)
			.list()).containsExactly("ORDER_CLOSED 200000");
		assertThat(requestStatus()).isEqualTo("AWAITING_TOP_UP");
	}

	/**
	 * A new order voided the first, which the Customer then paid all the same, and its IPN never came. Both are asked
	 * about at their expiry: the voided one's money is booked unapplied and refunded, and the open one expires.
	 */
	@Test
	void aVoidedOrderFoundPaidIsBookedUnappliedAndRefunded() throws Exception {
		UUID first = topUpOrder();
		UUID second = topUpOrder();
		assertThat(orderStatus(first)).isEqualTo("VOIDED");
		REPLIES.put(txnRef(first), Reply.paid("15720005"));
		DEFAULT.set(new Reply("00", "02", true, "20000000", "0"));

		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();
		this.worker.runDue(Lane.VNPAY);

		assertThat(orderStatus(first)).isEqualTo("UNAPPLIED");
		assertThat(this.jdbc.sql("SELECT reason || ' ' || amount_vnd FROM payment.refund WHERE payment_order_id = :id")
			.param("id", first)
			.query(String.class)
			.list()).containsExactly("ORDER_CLOSED 200000");
		assertThat(orderStatus(second)).isEqualTo("EXPIRED");
		assertThat(notifications("payment.payment_failed")).as("only the open order is told failed").isOne();
		assertThat(requestStatus()).isEqualTo("AWAITING_TOP_UP");
	}

	/**
	 * VNPay says the payment is paid, with an amount that is not the order's. The answer's amount is not booked on its
	 * word, since a refund would return that amount: nothing is booked, the order expires, and an Administrator is asked
	 * to look.
	 */
	@Test
	void aPaidAnswerWithAnotherAmountBooksNothingAndWaitsForAnAdministrator() throws Exception {
		UUID order = topUpOrder();
		REPLIES.put(txnRef(order), new Reply("00", "00", true, "200000", "15720006"));

		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();
		this.worker.runDue(Lane.VNPAY);

		assertThat(reconcile(order)).isEqualTo("FAILED VNPAY_QUERY_AMOUNT");
		assertThat(QUERIES).as("failed at once, without retries").hasSize(1);
		assertThat(orderStatus(order)).isEqualTo("EXPIRED");
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE payment_order_id = '" + order + "'")).isZero();
		assertThat(count("SELECT count(*) FROM payment.refund WHERE payment_order_id = '" + order + "'")).isZero();
		settled();
	}

	/** A signed answer that refuses the query itself, such as a wrong checksum, is not asked again. */
	@Test
	void aSignedRefusalOfTheQueryExpiresTheOrderAndWaitsForAnAdministrator() throws Exception {
		UUID order = topUpOrder();
		DEFAULT.set(new Reply("97", "", true, "", ""));

		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();
		this.worker.runDue(Lane.VNPAY);

		assertThat(reconcile(order)).isEqualTo("FAILED VNPAY_QUERY_97");
		assertThat(QUERIES).hasSize(1);
		assertThat(orderStatus(order)).isEqualTo("EXPIRED");
		assertThat(notifications("payment.payment_failed")).isOne();
		settled();
	}

	/** The IPN came between the expiry and the query: there is nothing left to ask VNPay about. */
	@Test
	void anOrderItsIpnSettledMeanwhileIsNotAskedAbout() throws Exception {
		UUID order = topUpOrder();
		this.clock.advance(Duration.ofMinutes(16));
		this.poller.runDue();

		assertThat(ipn(paid(txnRef(order), "15720007", 200_000))).isEqualTo("00");
		assertThat(orderStatus(order)).as("an order that waits for VNPay's answer is still open to its IPN").isEqualTo("PAID");
		this.worker.runDue(Lane.VNPAY);

		assertThat(reconcile(order)).isEqualTo("OBSOLETE ORDER_SETTLED");
		assertThat(QUERIES).isEmpty();
		assertThat(notifications("payment.payment_failed")).isZero();
	}

	/** The reconciliation of an order: its status and error code. */
	private String reconcile(UUID order) {
		return this.jdbc.sql("""
				SELECT status || ' ' || coalesce(error_code, '') FROM operations.external_operation
				WHERE type = 'payment.order_reconcile' AND payload ->> 'orderId' = :id
				""").param("id", order.toString()).query(String.class).single();
	}

	/** Waits until the listeners of a failed operation are done, so that none runs into the next test. */
	private void settled() {
		await().atMost(Duration.ofSeconds(15))
			.until(() -> this.jdbc.sql("SELECT count(*) FROM platform.event_publication WHERE completion_date IS NULL")
				.query(Long.class)
				.single() == 0);
	}

	private void command(UUID account, Role role, String request, String action) throws Exception {
		this.mvc.perform(post("/api/v1/change-requests/" + request + "/" + action).with(as(account, role)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"version\":" + version() + "}"))
			.andExpect(status().isOk());
	}

	/** "Thanh toán thêm" on the Job version in force. */
	private UUID topUpOrder() throws Exception {
		String body = this.mvc.perform(post("/api/v1/jobs/" + this.world.job() + "/top-up-orders")
			.with(as(this.world.lan(), Role.CUSTOMER))
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"version\":" + version() + "}")).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return UUID.fromString(JsonPath.read(body, "$.id"));
	}

	/** What VNPay sends for a paid order. */
	private static Map<String, String> paid(String txnRef, String transactionNo, long amountVnd) {
		Map<String, String> fields = new LinkedHashMap<>();
		fields.put("vnp_Amount", Long.toString(amountVnd * 100));
		fields.put("vnp_BankCode", "NCB");
		fields.put("vnp_OrderInfo", "Thanh toan them Giai doan 1");
		fields.put("vnp_PayDate", "20261023100500");
		fields.put("vnp_ResponseCode", "00");
		fields.put("vnp_TmnCode", TMN);
		fields.put("vnp_TransactionNo", transactionNo);
		fields.put("vnp_TransactionStatus", "00");
		fields.put("vnp_TxnRef", txnRef);
		return fields;
	}

	/** Sends the IPN, signed, and returns the platform's {@code RspCode}. */
	private String ipn(Map<String, String> fields) throws Exception {
		MockHttpServletRequestBuilder request = get("/webhooks/vnpay/ipn");
		fields.forEach(request::param);
		request.param("vnp_SecureHash", VnpaySigner.hmacSha512(SECRET, VnpaySigner.queryHashData(fields)));
		return JsonPath.read(this.mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
				"$.RspCode");
	}

	private String txnRef(UUID order) {
		return text("SELECT txn_ref FROM payment.payment_order WHERE id = '" + order + "'");
	}

	private String orderStatus(UUID order) {
		return text("SELECT status FROM payment.payment_order WHERE id = '" + order + "'");
	}

	private String requestStatus() {
		return text("SELECT status FROM job.change_request WHERE job_id = '" + this.world.job() + "'");
	}

	private long version() {
		return count("SELECT version FROM job.job WHERE id = '" + this.world.job() + "'");
	}

	private long notifications(String type) {
		return count("SELECT count(*) FROM notification.notification WHERE type = '" + type + "' AND account_id = '"
				+ this.world.lan() + "'");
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

	private static HttpServer start() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/merchant_webapi/api/transaction", exchange -> {
				JsonNode request = JSON.readTree(exchange.getRequestBody().readAllBytes());
				Map<String, String> fields = new LinkedHashMap<>();
				request.properties().forEach(entry -> fields.put(entry.getKey(), entry.getValue().asString("")));
				boolean refund = "refund".equals(fields.get("vnp_Command"));
				boolean gateway = !refund && "BAD_GATEWAY".equals(REPLIES.getOrDefault(fields.get("vnp_TxnRef"), DEFAULT.get()).code());
				byte[] body = gateway ? "<html>502 Bad Gateway</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8)
						: JSON.writeValueAsBytes(refund ? refunded(fields) : queried(fields));
				exchange.getResponseHeaders().add("Content-Type", gateway ? "text/html" : "application/json");
				exchange.sendResponseHeaders(gateway ? 502 : 200, body.length);
				try (OutputStream stream = exchange.getResponseBody()) {
					stream.write(body);
				}
			});
			server.start();
			return server;
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	/** The stub's {@code querydr} answer for the payment the request names. */
	private static Map<String, String> queried(Map<String, String> fields) {
		String data = VnpaySigner.pipe(fields, "vnp_RequestId", "vnp_Version", "vnp_Command", "vnp_TmnCode", "vnp_TxnRef",
				"vnp_TransactionDate", "vnp_CreateDate", "vnp_IpAddr", "vnp_OrderInfo");
		Map<String, String> seen = new LinkedHashMap<>(fields);
		seen.put("verified", String.valueOf(VnpaySigner.matches(VnpaySigner.hmacSha512(SECRET, data), fields.get("vnp_SecureHash"))));
		QUERIES.add(seen);
		Reply reply = REPLIES.getOrDefault(fields.get("vnp_TxnRef"), DEFAULT.get());
		Map<String, String> answer = new LinkedHashMap<>();
		answer.put("vnp_ResponseId", UUID.randomUUID().toString().replace("-", ""));
		answer.put("vnp_Command", "querydr");
		answer.put("vnp_ResponseCode", reply.code());
		answer.put("vnp_Message", "00".equals(reply.code()) ? "QueryDR success" : "Request is duplicated");
		answer.put("vnp_TmnCode", fields.get("vnp_TmnCode"));
		answer.put("vnp_TxnRef", fields.get("vnp_TxnRef"));
		if ("00".equals(reply.code())) {
			answer.put("vnp_Amount", reply.amount());
			answer.put("vnp_BankCode", "NCB");
			answer.put("vnp_PayDate", fields.get("vnp_CreateDate"));
			answer.put("vnp_TransactionNo", reply.transactionNo());
			answer.put("vnp_TransactionType", "01");
			answer.put("vnp_TransactionStatus", reply.status());
			answer.put("vnp_OrderInfo", fields.get("vnp_OrderInfo"));
			answer.putAll(OVERRIDES);
		}
		if (reply.signed()) {
			answer.put("vnp_SecureHash", VnpaySigner.hmacSha512(SECRET, VnpaySigner.pipe(answer, VnpaySandbox.QUERY_ANSWER)));
		}
		return answer;
	}

	/** The stub accepts every refund, as the sandbox does a first one. */
	private static Map<String, String> refunded(Map<String, String> fields) {
		Map<String, String> answer = new LinkedHashMap<>();
		answer.put("vnp_ResponseId", UUID.randomUUID().toString().replace("-", ""));
		answer.put("vnp_Command", "refund");
		answer.put("vnp_ResponseCode", "00");
		answer.put("vnp_Message", "Refund success");
		answer.put("vnp_TmnCode", fields.get("vnp_TmnCode"));
		answer.put("vnp_TxnRef", fields.get("vnp_TxnRef"));
		answer.put("vnp_Amount", fields.get("vnp_Amount"));
		answer.put("vnp_BankCode", "NCB");
		answer.put("vnp_PayDate", fields.get("vnp_CreateDate"));
		answer.put("vnp_TransactionNo", "15729999");
		answer.put("vnp_TransactionType", fields.get("vnp_TransactionType"));
		answer.put("vnp_TransactionStatus", "05");
		answer.put("vnp_OrderInfo", fields.get("vnp_OrderInfo"));
		answer.put("vnp_SecureHash", VnpaySigner.hmacSha512(SECRET, VnpaySigner.pipe(answer, VnpaySandbox.REFUND_ANSWER)));
		return answer;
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

}
