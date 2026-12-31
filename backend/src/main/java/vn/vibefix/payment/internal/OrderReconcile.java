package vn.vibefix.payment.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import vn.vibefix.operations.Lane;
import vn.vibefix.operations.OperationHandler;
import vn.vibefix.operations.OperationPolicy;
import vn.vibefix.operations.OperationRun;
import vn.vibefix.operations.Outcome;
import vn.vibefix.payment.internal.PaymentOrders.Order;
import vn.vibefix.payment.internal.VnpaySandbox.Answer;
import vn.vibefix.shared.IdGenerator;

/**
 * {@value #TYPE} (AD-14, AD-6): what VNPay knows of an order at its expiry, asked with {@code querydr}, so that a
 * payment whose IPN never came is not lost. The order's Deadline requests it ({@link PaymentOrders#atExpiry}) for an
 * order still open or voided; an order its IPN settled meanwhile is not asked about.
 * <ul>
 * <li><b>Paid.</b> A signed answer that the payment succeeded, for this order's own amount, is booked as the IPN would
 * have booked it ({@link PaymentOrders#settle}): applied when the order is still open, and otherwise unapplied and
 * refunded.</li>
 * <li><b>Not paid.</b> A signed answer that the payment failed or was reversed, or that VNPay knows no such payment
 * ({@code 91}), expires an open order and tells the Customer, as an IPN of that status marks it failed.</li>
 * <li><b>Not completed yet.</b> Status {@code 01} is no final answer: the Customer may be confirming with the bank as
 * the order's time ends. An unsigned {@code 91} is none either: it is not VNPay's signed word. For both, VNPay is asked
 * again every {@link #PENDING_RETRY} until {@link #PENDING_GRACE} after the order's expiry, and those queries use up
 * no attempt. Then the order expires, so that nobody waits on, but the query is not closed on such an answer: it goes
 * on through its attempts, and a payment a later one finds is refunded. Only when the last attempt still hears the
 * same does the query end, with nothing for an Administrator, since an order nobody paid is no failure.</li>
 * <li><b>No answer.</b> An unreachable API, an unsigned answer, {@code 94} "Request is duplicated" (Spike S2), or a
 * merchant setting missing here, is asked again later; the order waits meanwhile, open to its IPN.</li>
 * <li><b>For an Administrator (FR-64).</b> The last attempt without an answer, a signed refusal of the query, an
 * answer about another payment, or a paid answer whose amount is not the order's: the order expires, so that it does
 * not wait, and the query fails into the queue. That amount is not booked on VNPay's word, since a refund would
 * return it. A retry from the queue asks VNPay again, and a payment it then finds on the expired order is
 * refunded.</li>
 * </ul>
 * Each attempt is a request of its own. It runs outside any transaction; the orders are looked up on use, since
 * {@code operations} collects its handlers first. An order whose query ends without settling it, as when its last
 * attempt dies with the process, is expired by its second Deadline ({@link PaymentOrders#unsettled}).
 */
@Component
class OrderReconcile implements OperationHandler {

	static final String TYPE = "payment.order_reconcile";

	/** Six attempts, the second two minutes after the first: a query repeated within minutes gets no answer (Spike S2). */
	static final OperationPolicy POLICY = new OperationPolicy(6, Duration.ofMinutes(2));

	/** How long after its expiry an order is still asked about while VNPay calls its payment not completed. */
	static final Duration PENDING_GRACE = Duration.ofMinutes(10);

	/**
	 * The wait between two such queries. A query repeated "within a few minutes" got an unsigned {@code 94} in Spike S2,
	 * which did not measure that window; five minutes is taken to be past it.
	 */
	static final Duration PENDING_RETRY = Duration.ofMinutes(5);

	private final ObjectProvider<PaymentOrders> orders;

	private final VnpaySandbox sandbox;

	private final IdGenerator ids;

	private final Clock clock;

	OrderReconcile(ObjectProvider<PaymentOrders> orders, VnpaySandbox sandbox, IdGenerator ids, Clock clock) {
		this.orders = orders;
		this.sandbox = sandbox;
		this.ids = ids;
		this.clock = clock;
	}

	@Override
	public String type() {
		return TYPE;
	}

	@Override
	public Lane lane() {
		return Lane.VNPAY;
	}

	@Override
	public OperationPolicy policy() {
		return POLICY;
	}

	@Override
	public Outcome run(OperationRun run) {
		PaymentOrders orders = this.orders.getObject();
		Order order = orders.byId(UUID.fromString(String.valueOf(run.payload().get("orderId")))).orElse(null);
		if (order == null) {
			return new Outcome.Obsolete("ORDER_GONE");
		}
		if (!("OPEN".equals(order.status()) || "VOIDED".equals(order.status()) || "EXPIRED".equals(order.status()))) {
			return new Outcome.Obsolete("ORDER_SETTLED");
		}
		if (this.sandbox.missingSetting() != null) {
			return unanswered(run, orders, order, "VNPAY_NOT_CONFIGURED");
		}
		Answer answer;
		try {
			answer = this.sandbox.queryDr(this.ids.newId().toString().replace("-", ""), order.txnRef(),
					VnpaySandbox.TIME.format(order.createdAt()), "Doi soat lenh " + order.txnRef().substring(0, 8),
					VnpayRefund.SERVER_ADDRESS);
		}
		catch (RuntimeException unreachable) {
			return unanswered(run, orders, order, "VNPAY_UNREACHABLE");
		}
		if (answer.status() == 0) {
			return unanswered(run, orders, order, "VNPAY_UNREACHABLE");
		}
		Map<String, String> fields = answer.fields();
		String code = String.valueOf(fields.get("vnp_ResponseCode"));
		if (!answer.hashVerified()) {
			return "91".equals(code) ? notYet(run, orders, order, "VNPAY_UNSIGNED_ANSWER")
					: unanswered(run, orders, order, "VNPAY_UNSIGNED_ANSWER");
		}
		if ("94".equals(code)) {
			return unanswered(run, orders, order, "VNPAY_QUERY_DUPLICATE");
		}
		if ("91".equals(code)) {
			return unpaid(orders, order);
		}
		if (!"00".equals(code)) {
			return refused(orders, order, "VNPAY_QUERY_" + (code.matches("[0-9A-Z]{1,4}") ? code : "UNKNOWN"));
		}
		String type = fields.get("vnp_TransactionType");
		if (!order.txnRef().equals(fields.get("vnp_TxnRef"))
				|| !String.valueOf(this.sandbox.configuredTmnCode()).equals(fields.get("vnp_TmnCode"))
				|| (type != null && !type.isEmpty() && !"01".equals(type))) {
			return refused(orders, order, "VNPAY_QUERY_MISMATCH");
		}
		String status = fields.get("vnp_TransactionStatus");
		if ("01".equals(status)) {
			return notYet(run, orders, order, "VNPAY_PAYMENT_PENDING");
		}
		if (!"00".equals(status)) {
			return unpaid(orders, order);
		}
		String transactionNo = fields.get("vnp_TransactionNo");
		Long amount = PaymentOrders.wholeVnd(fields.get("vnp_Amount"));
		if (transactionNo == null || transactionNo.isBlank()) {
			return refused(orders, order, "VNPAY_QUERY_UNREADABLE");
		}
		if (amount == null || amount != order.amountVnd()) {
			return refused(orders, order, "VNPAY_QUERY_AMOUNT");
		}
		orders.settle(order.id(), transactionNo, amount);
		return Outcome.succeeded();
	}

	/** VNPay says nobody paid: an order still open expires. */
	private static Outcome unpaid(PaymentOrders orders, Order order) {
		orders.expire(order.id());
		return Outcome.succeeded();
	}

	/**
	 * Not paid so far, by an answer that is not final: asked again soon without counting an attempt. Once the grace is
	 * over the order stops waiting, and the query goes on through its attempts; the last of them ends it quietly.
	 */
	private Outcome notYet(OperationRun run, PaymentOrders orders, Order order, String code) {
		Instant now = this.clock.instant();
		if (now.isBefore(order.expiresAt().plus(PENDING_GRACE))) {
			return new Outcome.Deferred(now.plus(PENDING_RETRY));
		}
		orders.expire(order.id());
		return run.attempt() < POLICY.maxAttempts() ? new Outcome.Transient(code) : Outcome.succeeded();
	}

	/** No answer about the payment: asked again later, and at the last attempt the order stops waiting. */
	private static Outcome unanswered(OperationRun run, PaymentOrders orders, Order order, String code) {
		if (run.attempt() >= POLICY.maxAttempts()) {
			orders.expire(order.id());
		}
		return new Outcome.Transient(code);
	}

	/** An answer that cannot be acted on: the order stops waiting, and an Administrator is asked to look. */
	private static Outcome refused(PaymentOrders orders, Order order, String code) {
		orders.expire(order.id());
		return new Outcome.Refused(code);
	}

}
