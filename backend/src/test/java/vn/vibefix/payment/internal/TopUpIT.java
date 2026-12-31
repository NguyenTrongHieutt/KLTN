package vn.vibefix.payment.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import com.jayway.jsonpath.JsonPath;

import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.notification.Audience;
import vn.vibefix.notification.TodoRequest;
import vn.vibefix.notification.Todos;
import vn.vibefix.payment.Ledger;
import vn.vibefix.payment.Releases;
import vn.vibefix.shared.ApiException;
import vn.vibefix.support.HeldCrewJob;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.timers.internal.DeadlinePoller;

/**
 * Story 14.2 (FR-36, FR-43, AD-14, AD-15, NFR-4): a Change Request that raises the Held Milestone's price
 * waits for the Customer's top-up, whose IPN applies it and books the money as a FUND in the Change Request
 * bucket with a TOPUP_APPLIED; a cut takes effect at once and its difference is refunded with the release;
 * a top-up paid after its request lapsed is refunded.
 */
class TopUpIT extends IntegrationTest {

	private static final String TMN = "TOPUPTMN";

	private static final String SECRET = "top-up-it-" + UUID.randomUUID();

	private static final Path SECRET_FILE = secretFile();

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private TransactionTemplate transactions;

	@Autowired
	private Releases releases;

	@Autowired
	private Ledger ledger;

	@Autowired
	private JdbcLedger entries;

	@Autowired
	private PaymentOrders orders;

	@Autowired
	private Todos todos;

	@Autowired
	private DeadlinePoller poller;

	private HeldCrewJob world;

	@DynamicPropertySource
	static void merchant(DynamicPropertyRegistry registry) {
		registry.add("vibefix.payment.vnpay.tmn-code", () -> TMN);
		registry.add("vibefix.payment.vnpay.hash-secret-file", SECRET_FILE::toString);
		registry.add("vibefix.payment.vnpay.return-url", () -> "http://localhost:5173/thanh-toan");
	}

	@BeforeEach
	void aHeldMilestoneOfOneMillion() {
		this.world = HeldCrewJob.create(this.jdbc, this.clock.instant());
	}

	@Test
	void aRaiseWaitsForTheTopUpAndItsPaymentAppliesIt() throws Exception {
		agree(1_200_000);
		assertThat(text("SELECT status FROM job.change_request WHERE job_id = '" + this.world.job() + "'")).isEqualTo("AWAITING_TOP_UP");
		assertThat(count("SELECT top_up_vnd FROM job.change_request WHERE job_id = '" + this.world.job() + "'")).isEqualTo(200_000);
		assertThat(count("SELECT price_vnd FROM job.milestone WHERE id = '" + this.world.milestone() + "'"))
			.as("not before the top-up").isEqualTo(HeldCrewJob.PRICE);
		assertThat(openTodos("payment.fund_top_up")).isOne();
		assertThat(count("SELECT count(*) FROM notification.notification WHERE type = 'job.change_request_awaiting_top_up'"))
			.isOne();
		this.mvc.perform(get("/api/v1/jobs/" + this.world.job() + "/funding").with(as(this.world.lan(), Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.topUp.amountVnd").value(200_000));

		UUID order = topUpOrder();
		assertThat(this.orders.voidOutdated(this.world.job())).as("a top-up order pays a difference, not the Milestone's price")
			.isFalse();
		assertThat(text("SELECT status FROM payment.payment_order WHERE id = '" + order + "'")).isEqualTo("OPEN");
		ipn(paid(txnRef(order), "TU-" + order.toString().substring(0, 8), 200_000));

		assertThat(text("SELECT status FROM payment.payment_order WHERE id = '" + order + "'")).isEqualTo("PAID");
		assertThat(text("SELECT status FROM job.change_request WHERE job_id = '" + this.world.job() + "'")).isEqualTo("APPLIED");
		assertThat(count("SELECT price_vnd FROM job.milestone WHERE id = '" + this.world.milestone() + "'")).isEqualTo(1_200_000);
		assertThat(count("SELECT amount_vnd FROM payment.ledger_entry WHERE entry_type = 'FUND' AND bucket = 'CHANGE_REQUEST'"))
			.isEqualTo(200_000);
		assertThat(count("SELECT amount_vnd FROM payment.ledger_entry WHERE entry_type = 'TOPUP_APPLIED'")).isEqualTo(200_000);
		assertThat(this.ledger.releasable(this.world.milestone())).isEqualTo(1_200_000);
		assertThat(openTodos("payment.fund_top_up")).isZero();

		release();
		assertThat(count("SELECT coalesce(sum(amount_vnd), 0) FROM payment.ledger_entry WHERE entry_type = 'RELEASE_POOLED'"))
			.isEqualTo(1_200_000);
		assertThat(LedgerMath.balanced(this.entries.entries(this.world.milestone()))).isTrue();
	}

	@Test
	void aCutTakesEffectAtOnceAndItsDifferenceIsRefundedWithTheRelease() throws Exception {
		agree(600_000);
		assertThat(text("SELECT status FROM job.change_request WHERE job_id = '" + this.world.job() + "'")).isEqualTo("APPLIED");
		assertThat(count("SELECT price_vnd FROM job.milestone WHERE id = '" + this.world.milestone() + "'")).isEqualTo(600_000);
		this.mvc.perform(get("/api/v1/jobs/" + this.world.job() + "/funding").with(as(this.world.lan(), Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.milestones[0].refundAtEndVnd").value(400_000));
		assertThat(count("SELECT count(*) FROM payment.refund")).as("nothing is refunded before the end").isZero();

		release();
		assertThat(count("SELECT coalesce(sum(amount_vnd), 0) FROM payment.ledger_entry WHERE entry_type = 'RELEASE_POOLED'"))
			.isEqualTo(600_000);
		assertThat(this.jdbc.sql("SELECT reason || ' ' || amount_vnd FROM payment.refund").query(String.class).list())
			.containsExactly("PRICE_CUT 400000");
		assertThat(this.ledger.releasable(this.world.milestone())).isZero();
		assertThat(LedgerMath.balanced(this.entries.entries(this.world.milestone()))).isTrue();
	}

	@Test
	void aTopUpPaidAfterItsRequestLapsedIsBookedUnappliedAndRefunded() throws Exception {
		agree(1_200_000);
		UUID order = topUpOrder();
		this.jdbc.sql("UPDATE job.change_request SET status = 'LAPSED', closed_at = now() WHERE job_id = :job")
			.param("job", this.world.job()).update();

		ipn(paid(txnRef(order), "TU-" + order.toString().substring(0, 8), 200_000));

		assertThat(text("SELECT status FROM payment.payment_order WHERE id = '" + order + "'")).isEqualTo("UNAPPLIED");
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'FUND' AND bucket = 'UNAPPLIED'")).isOne();
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'TOPUP_APPLIED'")).isZero();
		assertThat(this.jdbc.sql("SELECT reason || ' ' || amount_vnd FROM payment.refund").query(String.class).list())
			.containsExactly("NOT_FUNDABLE 200000");
		assertThat(this.ledger.releasable(this.world.milestone())).isEqualTo(HeldCrewJob.PRICE);
	}

	/**
	 * AD-14: a signed success that cannot be booked, because it names no usable amount (none, no number, nothing, less
	 * than nothing, a fraction of a VND) or no transaction, is answered as an error and records nothing. The order stays
	 * open, so that its reconciliation at expiry can still settle it; it is not marked failed on a message that says paid.
	 */
	@ParameterizedTest
	@CsvSource({ "NONE,14009001", "abc,14009002", "0,14009003", "-20000000,14009004", "20000050,14009005", "20000000,NONE" })
	void aSignedSuccessThatCannotBeBookedRecordsNothingAndIsAnsweredAsAnError(String amount, String transactionNo)
			throws Exception {
		agree(1_200_000);
		UUID order = topUpOrder();
		Map<String, String> fields = paid(txnRef(order), transactionNo, 200_000);
		if ("NONE".equals(amount)) {
			fields.remove("vnp_Amount");
		}
		else {
			fields.put("vnp_Amount", amount);
		}
		if ("NONE".equals(transactionNo)) {
			fields.remove("vnp_TransactionNo");
		}
		MockHttpServletRequestBuilder request = get("/webhooks/vnpay/ipn");
		fields.forEach(request::param);
		request.param("vnp_SecureHash", VnpaySigner.hmacSha512(SECRET, VnpaySigner.queryHashData(fields)));

		this.mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.RspCode").value("99"));

		assertThat(text("SELECT status FROM payment.payment_order WHERE id = '" + order + "'")).isEqualTo("OPEN");
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE payment_order_id = '" + order + "'")).isZero();
		assertThat(count("SELECT count(*) FROM notification.notification WHERE type = 'payment.payment_failed' AND account_id = '"
				+ this.world.lan() + "'")).isZero();
		assertThat(text("SELECT status FROM job.change_request WHERE job_id = '" + this.world.job() + "'"))
			.isEqualTo("AWAITING_TOP_UP");
	}

	/**
	 * AD-4, AD-14: a top-up order is made under the Job lock. The waiting request ends at the moment the Customer presses
	 * "Thanh toán thêm": the order waits for that to finish and is then refused, since no request waits any more. It is
	 * not made for a request that just ended, and the answer is never a server error.
	 */
	@Test
	void noTopUpOrderIsMadeForARequestThatEndsAtThatMoment() throws Exception {
		agree(1_200_000);
		long version = version();
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> ending = executor.submit(() -> this.transactions.executeWithoutResult(status -> {
				this.jdbc.sql("SELECT id FROM job.job WHERE id = :id FOR UPDATE").param("id", this.world.job()).query(UUID.class)
					.single();
				this.jdbc.sql("UPDATE job.change_request SET status = 'LAPSED', closed_at = now() WHERE job_id = :job")
					.param("job", this.world.job()).update();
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
					return this.orders.createTopUp(this.world.lan(), this.world.job(), version, "127.0.0.1");
				}
				catch (ApiException refused) {
					return refused;
				}
			});
			assertThatThrownBy(() -> order.get(700, TimeUnit.MILLISECONDS)).as("it waits for the Job lock")
				.isInstanceOf(TimeoutException.class);
			release.countDown();
			ending.get(10, TimeUnit.SECONDS);

			assertThat(order.get(10, TimeUnit.SECONDS)).isInstanceOfSatisfying(ApiException.class,
					refused -> assertThat(refused.reason()).contains("NO_TOP_UP"));
			assertThat(count("SELECT count(*) FROM payment.payment_order WHERE job_id = '" + this.world.job()
					+ "' AND purpose = 'TOP_UP'")).isZero();
		}
		finally {
			release.countDown();
			executor.shutdownNow();
		}
	}

	/**
	 * The IPN settles the order at the moment it expires: the expiry waits for it, then changes nothing, and nobody is
	 * told that a payment which went through has failed.
	 */
	@Test
	void anOrderItsIpnSettlesAtTheMomentItExpiresIsNotToldFailed() throws Exception {
		agree(1_200_000);
		UUID order = topUpOrder();
		CountDownLatch settling = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> ipn = executor.submit(() -> this.transactions.executeWithoutResult(status -> {
				this.jdbc.sql("UPDATE payment.payment_order SET status = 'PAID', finished_at = now() WHERE id = :id")
					.param("id", order).update();
				settling.countDown();
				try {
					release.await(20, TimeUnit.SECONDS);
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
			}));
			assertThat(settling.await(10, TimeUnit.SECONDS)).isTrue();
			Future<Boolean> expired = executor.submit(() -> this.orders.expire(order));
			assertThatThrownBy(() -> expired.get(700, TimeUnit.MILLISECONDS)).as("it waits for the order's row")
				.isInstanceOf(TimeoutException.class);
			release.countDown();
			ipn.get(10, TimeUnit.SECONDS);

			assertThat(expired.get(10, TimeUnit.SECONDS)).isFalse();
			assertThat(text("SELECT status FROM payment.payment_order WHERE id = '" + order + "'")).isEqualTo("PAID");
			assertThat(count("SELECT count(*) FROM notification.notification WHERE type = 'payment.payment_failed' AND account_id = '"
					+ this.world.lan() + "'")).isZero();
		}
		finally {
			release.countDown();
			executor.shutdownNow();
		}
	}

	/**
	 * Where refunds are recorded on the platform alone, VNPay's API is not in use, so an order is not asked about either:
	 * it expires at its 15 minutes and the Customer is told.
	 */
	@Test
	void anOrderExpiresAtItsFifteenMinutesWhereVnpayIsNotAsked() throws Exception {
		agree(1_200_000);
		UUID order = topUpOrder();

		this.clock.advance(java.time.Duration.ofMinutes(16));
		this.poller.runDue();

		assertThat(text("SELECT status FROM payment.payment_order WHERE id = '" + order + "'")).isEqualTo("EXPIRED");
		assertThat(count("SELECT count(*) FROM operations.external_operation WHERE type = 'payment.order_reconcile'")).isZero();
		assertThat(count("SELECT count(*) FROM notification.notification WHERE type = 'payment.payment_failed' AND account_id = '"
				+ this.world.lan() + "'")).isOne();
	}

	/**
	 * AD-14: no order is made while its payment would not apply. The waiting request's Milestone is handed over, then the
	 * Job is busy, then the Job is closing: "Thanh toán thêm" is refused with the reason, and nothing is made for the
	 * Customer to pay and have refunded. Once the Milestone is sent back and the Job runs free, the order is made.
	 */
	@Test
	void noTopUpOrderIsMadeWhileItsPaymentWouldNotApply() throws Exception {
		agree(1_200_000);

		submitted(true);
		topUp().andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.reason").value("MILESTONE_SUBMITTED"));
		submitted(false);
		busy(true);
		topUp().andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("JOB_BUSY"));
		busy(false);
		// Closing, before its listener has lapsed the request.
		this.jdbc.sql("UPDATE job.job SET state = 'CLOSING' WHERE id = :id").param("id", this.world.job()).update();
		topUp().andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STALE"));
		assertThat(count("SELECT count(*) FROM payment.payment_order WHERE purpose = 'TOP_UP'")).isZero();

		this.jdbc.sql("UPDATE job.job SET state = 'ACTIVE' WHERE id = :id").param("id", this.world.job()).update();
		topUpOrder();
		assertThat(count("SELECT count(*) FROM payment.payment_order WHERE purpose = 'TOP_UP' AND status = 'OPEN'")).isOne();
	}

	/**
	 * An order made before the Milestone was handed over is paid while it is Submitted: the money is booked unapplied
	 * and refunded, and the request goes on waiting, since it applies once the Milestone is sent back.
	 */
	@Test
	void aTopUpPaidWhileItsMilestoneIsSubmittedIsRefundedAndTheRequestGoesOnWaiting() throws Exception {
		agree(1_200_000);
		UUID order = topUpOrder();
		submitted(true);

		ipn(paid(txnRef(order), "TU-" + order.toString().substring(0, 8), 200_000));

		assertThat(text("SELECT status FROM payment.payment_order WHERE id = '" + order + "'")).isEqualTo("UNAPPLIED");
		assertThat(this.jdbc.sql("SELECT reason || ' ' || amount_vnd FROM payment.refund").query(String.class).list())
			.containsExactly("NOT_FUNDABLE 200000");
		assertThat(text("SELECT status FROM job.change_request WHERE job_id = '" + this.world.job() + "'"))
			.isEqualTo("AWAITING_TOP_UP");
		assertThat(openTodos("payment.fund_top_up")).isOne();
		assertThat(count("SELECT price_vnd FROM job.milestone WHERE id = '" + this.world.milestone() + "'"))
			.isEqualTo(HeldCrewJob.PRICE);
	}

	/**
	 * R94, AD-14: a waiting request that also changes the objects of the Milestone it raises, funded since it was
	 * proposed, can never take effect. No order is made for it: the Customer reads why, and the request stays for its
	 * proposer to withdraw.
	 */
	@Test
	void noTopUpOrderIsMadeForARequestThatCanNeverTakeEffect() throws Exception {
		aWaitingRequestThatChangesTheObjectsOfItsFundedMilestone();

		topUp().andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.reason").value("MILESTONE_OBJECTS_FIXED"));

		assertThat(count("SELECT count(*) FROM payment.payment_order WHERE purpose = 'TOP_UP'")).isZero();
		assertThat(text("SELECT status FROM job.change_request WHERE job_id = '" + this.world.job() + "'"))
			.isEqualTo("AWAITING_TOP_UP");
	}

	/**
	 * AD-14: a success is never rejected after money has moved. An order made for such a request before orders read R94
	 * is paid: the top-up is booked unapplied and refunded, VNPay is answered, and the request lapses with its to-do, so
	 * the Customer is not asked to pay it again.
	 */
	@Test
	void aTopUpPaidForARequestThatCanNeverTakeEffectIsRefundedAndTheRequestLapses() throws Exception {
		UUID request = aWaitingRequestThatChangesTheObjectsOfItsFundedMilestone();
		UUID order = anOrderMadeEarlier(request);
		assertThat(openTodos("payment.fund_top_up")).isOne();

		ipn(paid(txnRef(order), "TU-" + order.toString().substring(0, 8), 200_000));

		assertThat(text("SELECT status FROM payment.payment_order WHERE id = '" + order + "'")).isEqualTo("UNAPPLIED");
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'FUND' AND bucket = 'UNAPPLIED'")).isOne();
		assertThat(count("SELECT count(*) FROM payment.ledger_entry WHERE entry_type = 'TOPUP_APPLIED'")).isZero();
		assertThat(this.jdbc.sql("SELECT reason || ' ' || amount_vnd FROM payment.refund").query(String.class).list())
			.containsExactly("NOT_FUNDABLE 200000");
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'"))
			.as("it can never take effect, so it does not go on waiting").isEqualTo("LAPSED");
		assertThat(openTodos("payment.fund_top_up")).as("nothing is left to pay").isZero();
		assertThat(count("SELECT count(*) FROM notification.notification WHERE type = 'job.change_request_lapsed'"))
			.as("both sides are told").isEqualTo(2);
		assertThat(count("SELECT price_vnd FROM job.milestone WHERE id = '" + this.world.milestone() + "'"))
			.isEqualTo(HeldCrewJob.PRICE);
		assertThat(count("SELECT count(*) FROM job.confirmed_agreement WHERE job_id = '" + this.world.job() + "'"))
			.as("no version follows").isOne();
		assertThat(this.ledger.releasable(this.world.milestone())).isEqualTo(HeldCrewJob.PRICE);
		topUp().andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.reason").value("NO_TOP_UP"));
	}

	/**
	 * R94 holds for good, whatever else keeps the request from applying just then: such a request lapses at its top-up
	 * also while its Milestone is handed over, where a request that could still apply goes on waiting.
	 */
	@Test
	void aRequestThatCanNeverTakeEffectLapsesAtItsTopUpAlsoWhileItsMilestoneIsSubmitted() throws Exception {
		UUID request = aWaitingRequestThatChangesTheObjectsOfItsFundedMilestone();
		UUID order = anOrderMadeEarlier(request);
		submitted(true);

		ipn(paid(txnRef(order), "TU-" + order.toString().substring(0, 8), 200_000));

		assertThat(text("SELECT status FROM payment.payment_order WHERE id = '" + order + "'")).isEqualTo("UNAPPLIED");
		assertThat(this.jdbc.sql("SELECT reason || ' ' || amount_vnd FROM payment.refund").query(String.class).list())
			.containsExactly("NOT_FUNDABLE 200000");
		assertThat(text("SELECT status FROM job.change_request WHERE id = '" + request + "'")).isEqualTo("LAPSED");
		assertThat(openTodos("payment.fund_top_up")).isZero();
	}

	/**
	 * A request proposed while the Milestone was Planned, which raises its price and changes its objects; the Milestone
	 * was funded since (R94), and the request waits for the top-up with its to-do, as a confirmation left it before the
	 * confirmation read R94.
	 */
	private UUID aWaitingRequestThatChangesTheObjectsOfItsFundedMilestone() throws Exception {
		this.jdbc.sql("UPDATE job.milestone SET state = 'PLANNED', funded_at = NULL WHERE id = :id")
			.param("id", this.world.milestone()).update();
		this.mvc.perform(post("/api/v1/boards/" + this.world.job() + "/change-requests").with(as(this.world.hung(), Role.MENTOR))
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"impact\":\"Đổi giá và thêm tệp\",\"items\":[],\"version\":" + version() + ",\"milestones\":[{\"milestoneId\":\""
					+ this.world.milestone() + "\",\"priceVnd\":1200000,\"remove\":false,\"objects\":[\"LINK\",\"FILE\"]}]}"))
			.andExpect(status().isCreated());
		String request = text("SELECT id::text FROM job.change_request WHERE job_id = '" + this.world.job() + "'");
		command(this.world.lan(), Role.CUSTOMER, request, "approve");
		this.jdbc.sql("UPDATE job.milestone SET state = 'FUNDED', funded_at = now() WHERE id = :id")
			.param("id", this.world.milestone()).update();
		this.jdbc.sql("""
				UPDATE job.change_request SET status = 'AWAITING_TOP_UP', mentor_confirmed_at = now(), mentor_account_id = :mentor,
				    top_up_vnd = 200000, top_up_milestone_id = :milestone
				WHERE job_id = :job
				""").param("mentor", this.world.hung()).param("milestone", this.world.milestone()).param("job", this.world.job())
			.update();
		UUID id = UUID.fromString(request);
		this.transactions.executeWithoutResult(status -> this.todos.open(new TodoRequest("payment.fund_top_up", this.world.lan(),
				Audience.CUSTOMER, id, Map.of("amount", "200.000 VND"), "/cong-viec/" + this.world.job() + "/thoa-thuan", null,
				this.world.job())));
		return id;
	}

	/** The request's open top-up order of 200,000, as {@code createTopUp} writes it. */
	private UUID anOrderMadeEarlier(UUID request) {
		UUID order = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO payment.payment_order (id, job_id, product_id, milestone_id, customer_account_id, purpose, amount_vnd,
				    agreement_version_no, txn_ref, status, created_at, expires_at, change_request_id)
				VALUES (:id, :job, :product, :milestone, :customer, 'TOP_UP', 200000, 1, :ref, 'OPEN', now(),
				    now() + INTERVAL '15 minutes', :request)
				""")
			.param("id", order).param("job", this.world.job()).param("product", this.world.product())
			.param("milestone", this.world.milestone()).param("customer", this.world.lan())
			.param("ref", order.toString().replace("-", "").toUpperCase(java.util.Locale.ROOT)).param("request", request)
			.update();
		return order;
	}

	/** The Held Milestone handed over, or sent back for a revision. */
	private void submitted(boolean submitted) {
		if (submitted) {
			this.jdbc.sql("UPDATE job.milestone SET state = 'SUBMITTED', submitted_at = now(), handover_id = :handover WHERE id = :id")
				.param("handover", UUID.randomUUID()).param("id", this.world.milestone()).update();
		}
		else {
			this.jdbc.sql("UPDATE job.milestone SET state = 'REVISION_REQUESTED' WHERE id = :id")
				.param("id", this.world.milestone()).update();
		}
	}

	/** The Job's busy marker, as a precondition operation holds it (AD-28). */
	private void busy(boolean busy) {
		this.jdbc.sql(busy ? """
				UPDATE job.job SET busy_operation_key = 'test:busy', busy_purpose = 'ACCEPTANCE', busy_subject = 'test',
				    busy_since = now() WHERE id = :id
				""" : """
				UPDATE job.job SET busy_operation_key = NULL, busy_purpose = NULL, busy_subject = NULL, busy_since = NULL
				WHERE id = :id
				""").param("id", this.world.job()).update();
	}

	/** The Mentor proposes the new price with its impact, the Customer approves, and the Mentor confirms. */
	private void agree(long price) throws Exception {
		this.mvc.perform(post("/api/v1/boards/" + this.world.job() + "/change-requests").with(as(this.world.hung(), Role.MENTOR))
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"impact\":\"Đổi giá giai đoạn 1\",\"items\":[],\"version\":" + version() + ",\"milestones\":[{\"milestoneId\":\""
					+ this.world.milestone() + "\",\"priceVnd\":" + price + ",\"remove\":false}]}"))
			.andExpect(status().isCreated());
		String request = text("SELECT id::text FROM job.change_request WHERE job_id = '" + this.world.job() + "'");
		command(this.world.lan(), Role.CUSTOMER, request, "approve");
		command(this.world.hung(), Role.MENTOR, request, "confirm");
	}

	private void command(UUID account, Role role, String request, String action) throws Exception {
		this.mvc.perform(post("/api/v1/change-requests/" + request + "/" + action).with(as(account, role)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"version\":" + version() + "}"))
			.andExpect(status().isOk());
	}

	private UUID topUpOrder() throws Exception {
		String body = topUp().andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return UUID.fromString(JsonPath.read(body, "$.id"));
	}

	/** "Thanh toán thêm" on the Job version in force. */
	private ResultActions topUp() throws Exception {
		return this.mvc.perform(post("/api/v1/jobs/" + this.world.job() + "/top-up-orders")
			.with(as(this.world.lan(), Role.CUSTOMER))
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"version\":" + version() + "}"));
	}

	private void release() {
		this.transactions.executeWithoutResult(
				status -> this.releases.release(this.world.job(), this.world.milestone(), UUID.randomUUID()));
	}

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

	private void ipn(Map<String, String> fields) throws Exception {
		MockHttpServletRequestBuilder request = get("/webhooks/vnpay/ipn");
		fields.forEach(request::param);
		request.param("vnp_SecureHash", VnpaySigner.hmacSha512(SECRET, VnpaySigner.queryHashData(fields)));
		this.mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.RspCode").value("00"));
	}

	private String txnRef(UUID order) {
		return text("SELECT txn_ref FROM payment.payment_order WHERE id = '" + order + "'");
	}

	private long version() {
		return count("SELECT version FROM job.job WHERE id = '" + this.world.job() + "'");
	}

	private long openTodos(String key) {
		return count("SELECT count(*) FROM notification.todo WHERE todo_key = '" + key + "' AND account_id = '"
				+ this.world.lan() + "' AND closed_at IS NULL");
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
