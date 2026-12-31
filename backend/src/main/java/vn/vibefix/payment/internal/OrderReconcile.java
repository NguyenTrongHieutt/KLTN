package vn.vibefix.payment.internal;

import java.time.Duration;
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
 * <li>A signed answer that the payment succeeded, for this order's own amount, is booked as the IPN would have booked
 * it ({@link PaymentOrders#settle}): applied when the order is still open, and otherwise unapplied and refunded.</li>
 * <li>A signed answer that it did not succeed, or that VNPay knows no such payment ({@code 91}), expires an open order
 * and tells the Customer.</li>
 * <li>No answer about the payment, which is an unreachable API, an unsigned answer, or {@code 94} "Request is
 * duplicated" (Spike S2), is asked again later; the order waits meanwhile, open to its IPN.</li>
 * <li>Anything else waits for an Administrator (FR-64), and the order expires so that it does not wait for good: the
 * last attempt without an answer, a signed refusal of the query, an answer about another payment, or a paid answer
 * whose amount is not the order's. That amount is not booked on VNPay's word, since a refund would return it. A retry
 * from the Administrator's queue asks VNPay again, and a payment it then finds on the expired order is refunded.</li>
 * </ul>
 * Each attempt is a request of its own. It runs outside any transaction; the orders are looked up on use, since
 * {@code operations} collects its handlers first.
 */
@Component
class OrderReconcile implements OperationHandler {

	static final String TYPE = "payment.order_reconcile";

	/** Six attempts, the second two minutes after the first: a query repeated within minutes gets no answer (Spike S2). */
	static final OperationPolicy POLICY = new OperationPolicy(6, Duration.ofMinutes(2));

	private final ObjectProvider<PaymentOrders> orders;

	private final VnpaySandbox sandbox;

	private final IdGenerator ids;

	OrderReconcile(ObjectProvider<PaymentOrders> orders, VnpaySandbox sandbox, IdGenerator ids) {
		this.orders = orders;
		this.sandbox = sandbox;
		this.ids = ids;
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
			orders.expire(order.id());
			return new Outcome.Aborted("PAYMENT_NOT_CONFIGURED");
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
		if (!answer.hashVerified()) {
			return unanswered(run, orders, order, "VNPAY_UNSIGNED_ANSWER");
		}
		Map<String, String> fields = answer.fields();
		String code = String.valueOf(fields.get("vnp_ResponseCode"));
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
		if (!"00".equals(fields.get("vnp_TransactionStatus"))) {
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
