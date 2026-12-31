package vn.vibefix.payment.internal;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import vn.vibefix.timers.DeadlineHandler;
import vn.vibefix.timers.DeadlineKind;
import vn.vibefix.timers.DeadlineOutcome;
import vn.vibefix.timers.DueDeadline;

/**
 * {@value PaymentOrders#EXPIRY} (AD-14): 15 minutes after its creation, an order is reconciled with VNPay
 * ({@link PaymentOrders#atExpiry}): one still open, or voided by a later order, is asked about with
 * {@code querydr} and expires once VNPay says nobody paid it. An order settled already leaves the Deadline
 * {@code OBSOLETE}. A second Deadline of this kind, generation {@value PaymentOrders#UNSETTLED}, expires an
 * order that the query has not settled two hours later ({@link PaymentOrders#unsettled}). Not pausable: a
 * Dispute freezes new orders, not this one.
 */
@Component
class OrderExpiry implements DeadlineHandler {

	static final DeadlineKind KIND = new DeadlineKind(PaymentOrders.EXPIRY, false, true);

	private final ObjectProvider<PaymentOrders> orders;

	OrderExpiry(ObjectProvider<PaymentOrders> orders) {
		this.orders = orders;
	}

	@Override
	public DeadlineKind kind() {
		return KIND;
	}

	@Override
	public DeadlineOutcome handle(DueDeadline deadline) {
		PaymentOrders orders = this.orders.getObject();
		boolean done = PaymentOrders.UNSETTLED.equals(deadline.generation()) ? orders.unsettled(deadline.subjectId())
				: orders.atExpiry(deadline.subjectId());
		return done ? DeadlineOutcome.FIRED : DeadlineOutcome.OBSOLETE;
	}

}
