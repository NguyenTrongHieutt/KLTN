package vn.vibefix.payment.internal;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.audit.AuditActor;
import vn.vibefix.audit.AuditEntry;
import vn.vibefix.audit.AuditLog;
import vn.vibefix.audit.AuditObject;
import vn.vibefix.identity.Administrators;
import vn.vibefix.job.JobRoles;
import vn.vibefix.job.MilestoneFunding;
import vn.vibefix.job.MilestoneFunding.Funded;
import vn.vibefix.job.MilestoneFunding.FundingJob;
import vn.vibefix.job.MilestoneFunding.FundingMilestone;
import vn.vibefix.notification.Audience;
import vn.vibefix.notification.NotificationRequest;
import vn.vibefix.notification.Notifications;
import vn.vibefix.notification.Recipient;
import vn.vibefix.notification.Todos;
import vn.vibefix.operations.ExternalOperations;
import vn.vibefix.operations.OperationRequest;
import vn.vibefix.payment.internal.VnpaySandbox.Answer;
import vn.vibefix.payment.internal.VnpaySandbox.PayRequest;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.IdGenerator;
import vn.vibefix.timers.DeadlineOutcome;
import vn.vibefix.timers.DeadlineRequest;
import vn.vibefix.timers.Deadlines;

/**
 * Payment Orders and the IPN (FR-41, AD-14, AD-15). "Thanh toán" creates an order for one Milestone's
 * exact price at the confirmed Agreement version, voiding the Job's open one, and answers VNPay's
 * signed sandbox URL. Only VNPay's own word changes state: the IPN, classified in AD-14's order, or
 * VNPay's signed answer to the query at the order's expiry ({@link #atExpiry}, {@link OrderReconcile}).
 * Either way a success is applied through {@code job}'s non-throwing M1 cascade and booked as a FUND
 * keyed by {@code vnp_TransactionNo}, so the two never book one payment twice. Money that cannot apply (a closed order, a wrong amount, a refused guard, a price
 * a Change Request moved since the order was made) is booked in the unapplied bucket and never rejected; its refund
 * is Story 4.7. A {@code TOP_UP} order pays
 * the difference a Change Request waits for (FR-36, Story 14.2): its success applies the request through
 * {@code job.tryTopUp} and is booked as a FUND in the Change Request bucket with a TOPUP_APPLIED on the
 * Milestone.
 */
@Component
class PaymentOrders {

	static final String FUND_TODO = "payment.fund_milestone";

	static final String TOP_UP_TODO = "payment.fund_top_up";

	static final String RECEIVED = "payment.payment_received";

	static final String FAILED = "payment.payment_failed";

	static final String UNKNOWN = "payment.unknown_payment";

	static final String EXPIRY = "payment.order_expiry";

	/** The generation of the Deadline at an order's expiry, which asks VNPay about it ({@link #atExpiry}). */
	static final String AT_EXPIRY = "OPEN";

	/** The generation of the Deadline that expires an order whose query has not settled it ({@link #UNSETTLED_AFTER}). */
	static final String UNSETTLED = "UNSETTLED";

	/**
	 * How long after the query was asked for the order's second Deadline comes: longer than every attempt of
	 * {@link OrderReconcile} takes together, so it normally finds the order settled. It is counted from the request, not
	 * from the order's expiry, which may lie hours back when the backend was down.
	 */
	static final Duration UNSETTLED_AFTER = Duration.ofHours(2);

	/** One order as the screens and the IPN read it. */
	record Order(UUID id, UUID jobId, UUID productId, UUID milestoneId, @Nullable UUID customerId, long amountVnd, String txnRef,
			String status, Instant createdAt, Instant expiresAt, @Nullable Instant finishedAt, String purpose,
			@Nullable UUID changeRequestId) {

		boolean topUp() {
			return "TOP_UP".equals(this.purpose);
		}

	}

	/** A new order, with the sandbox page to open. */
	record Created(UUID id, String payUrl, Instant expiresAt) {
	}

	/** The IPN's answer to VNPay (AD-14). */
	record IpnAnswer(String rspCode, String message) {

		static final IpnAnswer CONFIRMED = new IpnAnswer("00", "Confirm Success");

		static final IpnAnswer UNKNOWN_ORDER = new IpnAnswer("01", "Order not Found");

		static final IpnAnswer REPLAYED = new IpnAnswer("02", "Order already confirmed");

		static final IpnAnswer BAD_CHECKSUM = new IpnAnswer("97", "Invalid Checksum");

		/** A signed success that names no usable amount or no transaction: VNPay sends it again. */
		static final IpnAnswer UNREADABLE = new IpnAnswer("99", "Unknown error");

	}

	private static final String COLUMNS = """
			id, job_id, product_id, milestone_id, customer_account_id, amount_vnd, txn_ref, status, created_at, expires_at,
			finished_at, purpose, change_request_id
			""";

	private final JdbcClient jdbc;

	private final MilestoneFunding funding;

	private final JobRoles roles;

	private final VnpaySandbox sandbox;

	private final Deadlines deadlines;

	private final Notifications notifications;

	private final Todos todos;

	private final Administrators administrators;

	private final AuditLog auditLog;

	private final IdGenerator ids;

	private final Clock clock;

	private final Refunds refunds;

	private final ExternalOperations operations;

	PaymentOrders(JdbcClient jdbc, MilestoneFunding funding, JobRoles roles, VnpaySandbox sandbox, Deadlines deadlines,
			Notifications notifications, Todos todos, Administrators administrators, AuditLog auditLog, IdGenerator ids,
			Clock clock, Refunds refunds, ExternalOperations operations) {
		this.roles = roles;
		this.operations = operations;
		this.refunds = refunds;
		this.jdbc = jdbc;
		this.funding = funding;
		this.sandbox = sandbox;
		this.deadlines = deadlines;
		this.notifications = notifications;
		this.todos = todos;
		this.administrators = administrators;
		this.auditLog = auditLog;
		this.ids = ids;
		this.clock = clock;
	}

	/**
	 * "Thanh toán" (FR-41): an order for the Milestone's exact price, at the {@code Job.version} the
	 * screen loaded; the Job's open order, if any, is voided first. It is made under the Job lock (AD-4), taken once the
	 * Job is known to be the Customer's, so the price and the version are the ones in force when the order is written.
	 * @throws ApiException {@code NOT_FOUND}; {@code STALE}; {@code CONFLICT JOB_FROZEN};
	 * {@code GUARD_FAILED} with {@code job}'s refusal or {@code PAYMENT_NOT_CONFIGURED}
	 */
	@Transactional
	Created create(UUID customerId, UUID jobId, UUID milestoneId, long version, String ipAddr) {
		FundingJob job = locked(customerId, jobId);
		FundingMilestone milestone = job.milestones()
			.stream()
			.filter(found -> found.milestoneId().equals(milestoneId))
			.findFirst()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		if (job.version() != version) {
			throw new ApiException(ErrorCode.STALE);
		}
		ApiException refusal = this.funding.refusal(jobId, milestoneId);
		if (refusal != null) {
			throw refusal;
		}
		if (this.sandbox.missingSetting() != null) {
			throw new ApiException(ErrorCode.GUARD_FAILED, PaymentReason.PAYMENT_NOT_CONFIGURED);
		}
		Instant now = this.clock.instant();
		this.jdbc.sql("UPDATE payment.payment_order SET status = 'VOIDED', finished_at = :now WHERE job_id = :job AND status = 'OPEN'")
			.param("job", jobId)
			.param("now", Timestamp.from(now))
			.update();
		ensureAccount(milestoneId, jobId, job.productId(), now);
		UUID id = this.ids.newId();
		String txnRef = id.toString().replace("-", "").toUpperCase(Locale.ROOT);
		PayRequest pay = this.sandbox.payUrl(txnRef, milestone.priceVnd(), "Thanh toan Giai doan " + milestone.number()
				+ " vibefix " + txnRef.substring(0, 8), ipAddr, this.sandbox.returnUrl(id.toString()), now);
		try {
			this.jdbc.sql("""
					INSERT INTO payment.payment_order (id, job_id, product_id, milestone_id, customer_account_id, purpose, amount_vnd,
					    agreement_version_no, txn_ref, status, created_at, expires_at)
					VALUES (:id, :job, :product, :milestone, :customer, 'FUNDING', :amount, :version, :ref, 'OPEN', :now, :expires)
					""")
				.param("id", id)
				.param("job", jobId)
				.param("product", job.productId())
				.param("milestone", milestoneId)
				.param("customer", customerId)
				.param("amount", milestone.priceVnd())
				.param("version", job.agreementVersionNo())
				.param("ref", txnRef)
				.param("now", Timestamp.from(now))
				.param("expires", Timestamp.from(pay.expiresAt()))
				.update();
		}
		catch (DuplicateKeyException concurrent) {
			throw new ApiException(ErrorCode.STALE);
		}
		this.deadlines.schedule(new DeadlineRequest(EXPIRY, id, AT_EXPIRY, jobId, pay.expiresAt()));
		this.auditLog.record(AuditEntry.of(AuditActor.user(customerId), "payment.order_created",
				AuditObject.of("payment.payment_order", id)).forJob(jobId));
		return new Created(id, pay.url(), pay.expiresAt());
	}

	/**
	 * "Thanh toán thêm" (FR-36, Story 14.2): an order for the difference the Job's waiting Change Request
	 * names, at the {@code Job.version} the screen loaded; the Job's open order, if any, is voided first. No order is
	 * made while its payment would not apply the request (AD-14). It is made under the Job lock (AD-4), so the request
	 * it pays for still waits when the order is written.
	 * @throws ApiException {@code NOT_FOUND}; {@code STALE}; {@code CONFLICT JOB_FROZEN}; {@code GUARD_FAILED
	 * NO_TOP_UP} or {@code PAYMENT_NOT_CONFIGURED}; what {@link MilestoneFunding#topUpRefusal} answers
	 */
	@Transactional
	Created createTopUp(UUID customerId, UUID jobId, long version, String ipAddr) {
		FundingJob job = locked(customerId, jobId);
		if (job.version() != version) {
			throw new ApiException(ErrorCode.STALE);
		}
		ApiException refusal = this.funding.topUpRefusal(jobId);
		if (refusal != null) {
			throw refusal;
		}
		MilestoneFunding.TopUp topUp = this.funding.topUpOf(jobId).orElseThrow();
		if (this.sandbox.missingSetting() != null) {
			throw new ApiException(ErrorCode.GUARD_FAILED, PaymentReason.PAYMENT_NOT_CONFIGURED);
		}
		Instant now = this.clock.instant();
		this.jdbc.sql("UPDATE payment.payment_order SET status = 'VOIDED', finished_at = :now WHERE job_id = :job AND status = 'OPEN'")
			.param("job", jobId)
			.param("now", Timestamp.from(now))
			.update();
		ensureAccount(topUp.milestoneId(), jobId, job.productId(), now);
		UUID id = this.ids.newId();
		String txnRef = id.toString().replace("-", "").toUpperCase(Locale.ROOT);
		PayRequest pay = this.sandbox.payUrl(txnRef, topUp.amountVnd(), "Thanh toan them Giai doan " + topUp.number()
				+ " vibefix " + txnRef.substring(0, 8), ipAddr, this.sandbox.returnUrl(id.toString()), now);
		try {
			this.jdbc.sql("""
					INSERT INTO payment.payment_order (id, job_id, product_id, milestone_id, customer_account_id, purpose, amount_vnd,
					    agreement_version_no, txn_ref, status, created_at, expires_at, change_request_id)
					VALUES (:id, :job, :product, :milestone, :customer, 'TOP_UP', :amount, :version, :ref, 'OPEN', :now, :expires,
					    :request)
					""")
				.param("id", id)
				.param("job", jobId)
				.param("product", job.productId())
				.param("milestone", topUp.milestoneId())
				.param("customer", customerId)
				.param("amount", topUp.amountVnd())
				.param("version", job.agreementVersionNo())
				.param("ref", txnRef)
				.param("now", Timestamp.from(now))
				.param("expires", Timestamp.from(pay.expiresAt()))
				.param("request", topUp.changeRequestId())
				.update();
		}
		catch (DuplicateKeyException concurrent) {
			throw new ApiException(ErrorCode.STALE);
		}
		this.deadlines.schedule(new DeadlineRequest(EXPIRY, id, AT_EXPIRY, jobId, pay.expiresAt()));
		this.auditLog.record(AuditEntry.of(AuditActor.user(customerId), "payment.top_up_order_created",
				AuditObject.of("payment.payment_order", id)).forJob(jobId));
		return new Created(id, pay.url(), pay.expiresAt());
	}

	/**
	 * The Customer's Job, read under its row lock. Ownership is checked first, so that nobody locks a Job that is not
	 * theirs, and the Job is read again once the lock is held.
	 * @throws ApiException {@code NOT_FOUND}
	 */
	private FundingJob locked(UUID customerId, UUID jobId) {
		this.funding.forCustomer(customerId, jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		this.funding.lockForOrder(jobId);
		return this.funding.forCustomer(customerId, jobId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
	}

	/**
	 * The IPN (AD-14), classified in order: a bad hash, a foreign terminal, or a currency other than
	 * VND answers {@code 97} and records nothing; an unknown reference {@code 01} and alerts; a
	 * transaction number already booked {@code 02}; a failure marks the open order failed; a success is
	 * applied or booked unapplied. Both answer {@code 00}. A success that cannot be booked, because it names
	 * no transaction or no whole, positive amount, answers {@code 99} and records nothing: the order stays
	 * open for VNPay to send it again and for its reconciliation at expiry, and is never marked failed on a
	 * message that says paid.
	 */
	@Transactional
	IpnAnswer ipn(Map<String, String> params) {
		if (this.sandbox.missingSetting() != null) {
			return IpnAnswer.BAD_CHECKSUM;
		}
		Answer verified = this.sandbox.verifyReturn(params);
		String currency = params.get("vnp_CurrCode");
		if (!verified.hashVerified() || !String.valueOf(this.sandbox.configuredTmnCode()).equals(params.get("vnp_TmnCode"))
				|| (currency != null && !"VND".equals(currency))) {
			return IpnAnswer.BAD_CHECKSUM;
		}
		String txnRef = String.valueOf(params.get("vnp_TxnRef"));
		Order order = byReference(txnRef).orElse(null);
		String transactionNo = params.get("vnp_TransactionNo");
		if (order == null) {
			this.notifications.send(new NotificationRequest(UNKNOWN, cause("unknown:" + txnRef + ":" + transactionNo),
					this.administrators.activeIds().stream().map(admin -> new Recipient(admin, Audience.ADMIN)).toList(), Map.of(),
					"/quan-tri", null, null));
			return IpnAnswer.UNKNOWN_ORDER;
		}
		if (transactionNo != null && funded(transactionNo)) {
			return IpnAnswer.REPLAYED;
		}
		Instant now = this.clock.instant();
		String responseCode = params.get("vnp_ResponseCode");
		String transactionStatus = params.get("vnp_TransactionStatus");
		if (!"00".equals(responseCode) || !"00".equals(transactionStatus)) {
			int failed = this.jdbc.sql("""
					UPDATE payment.payment_order SET status = 'FAILED', finished_at = :now, response_code = :code,
					    transaction_status = :status WHERE id = :id AND status = 'OPEN'
					""")
				.param("id", order.id())
				.param("now", Timestamp.from(now))
				.param("code", responseCode)
				.param("status", transactionStatus)
				.update();
			if (failed == 1) {
				notifyFailed(order);
			}
			return IpnAnswer.CONFIRMED;
		}
		Long amount = wholeVnd(params.get("vnp_Amount"));
		if (amount == null || transactionNo == null || transactionNo.isBlank()) {
			return IpnAnswer.UNREADABLE;
		}
		book(order, amount, transactionNo, responseCode, transactionStatus, now);
		return IpnAnswer.CONFIRMED;
	}

	/**
	 * A payment VNPay confirms in its signed answer to a query (AD-14, {@link OrderReconcile}): booked as its IPN would
	 * have booked it, under the same key. An order still open that the amount pays is applied; any other is booked
	 * unapplied and refunded.
	 * @return whether it was booked here; {@code false} when the payment is booked already
	 */
	@Transactional
	boolean settle(UUID orderId, String transactionNo, long amountVnd) {
		Order order = byId(orderId).orElseThrow();
		if (funded(transactionNo)) {
			return false;
		}
		book(order, amountVnd, transactionNo, "00", "00", this.clock.instant());
		return true;
	}

	/**
	 * Books a verified success: applied through {@code job} when the order is open and the amount is its own, and
	 * otherwise in the unapplied bucket with its refund. The caller checked that the transaction is not booked yet.
	 */
	private void book(Order order, long amount, String transactionNo, String responseCode, String transactionStatus,
			Instant now) {
		boolean open = "OPEN".equals(order.status());
		boolean applies = open && amount == order.amountVnd();
		if (order.topUp()) {
			bookTopUp(order, amount, applies, transactionNo, responseCode, transactionStatus, now);
			return;
		}
		Funded funded = applies ? this.funding.tryFund(order.jobId(), order.milestoneId(), order.id(), amount).orElse(null) : null;
		Refunds.Reason reason = !open ? Refunds.Reason.ORDER_CLOSED
				: amount != order.amountVnd() ? Refunds.Reason.WRONG_AMOUNT : funded == null ? notFundable(order) : null;
		lockAccount(order.milestoneId(), order.jobId(), order.productId(), now);
		UUID fund = this.ids.newId();
		this.jdbc.sql("""
				INSERT INTO payment.ledger_entry (id, operation_key, entry_type, bucket, job_id, product_id, milestone_id,
				    payment_order_id, amount_vnd, vnp_transaction_no, created_at)
				VALUES (:id, :key, 'FUND', :bucket, :job, :product, :milestone, :order, :amount, :no, :now)
				""")
			.param("id", fund)
			.param("key", "FUND:" + transactionNo)
			.param("bucket", funded != null ? "MILESTONE" : "UNAPPLIED")
			.param("job", order.jobId())
			.param("product", order.productId())
			.param("milestone", order.milestoneId())
			.param("order", order.id())
			.param("amount", amount)
			.param("no", transactionNo)
			.param("now", Timestamp.from(now))
			.update();
		this.jdbc.sql("""
				UPDATE payment.payment_order SET status = :status, finished_at = :now, response_code = :code,
				    transaction_status = :tstatus, vnp_transaction_no = :no WHERE id = :id
				""")
			.param("id", order.id())
			.param("status", funded != null ? "PAID" : "UNAPPLIED")
			.param("now", Timestamp.from(now))
			.param("code", responseCode)
			.param("tstatus", transactionStatus)
			.param("no", transactionNo)
			.update();
		this.auditLog.record(AuditEntry.of(AuditActor.system(), funded != null ? "payment.fund_applied" : "payment.fund_unapplied",
				AuditObject.of("payment.payment_order", order.id())).forJob(order.jobId()));
		if (reason != null && amount > 0) {
			this.refunds.request(fund, order, amount, reason);
		}
		if (funded != null) {
			this.todos.closeAll(FUND_TODO, order.milestoneId());
			String title = this.funding.byId(order.jobId()).map(FundingJob::title).orElse("");
			this.notifications.send(new NotificationRequest(RECEIVED, order.id(),
					List.of(new Recipient(order.customerId(), Audience.CUSTOMER)),
					Map.of("job", title, "amount", vnd(amount), "n", String.valueOf(funded.number())),
					"/thanh-toan/" + order.id(), order.jobId(), null));
		}
	}

	/**
	 * A verified top-up: applied with its Change Request, booked as a FUND in the Change Request bucket and a
	 * TOPUP_APPLIED on the Milestone; otherwise booked unapplied and refunded (FR-36, AD-15).
	 */
	private void bookTopUp(Order order, long amount, boolean applies, String transactionNo, String responseCode,
			String transactionStatus, Instant now) {
		UUID request = Objects.requireNonNull(order.changeRequestId());
		MilestoneFunding.TopUp applied = applies ? this.funding.tryTopUp(order.jobId(), request, order.id()).orElse(null) : null;
		Refunds.Reason reason = !"OPEN".equals(order.status()) ? Refunds.Reason.ORDER_CLOSED
				: amount != order.amountVnd() ? Refunds.Reason.WRONG_AMOUNT : applied == null ? Refunds.Reason.NOT_FUNDABLE : null;
		lockAccount(order.milestoneId(), order.jobId(), order.productId(), now);
		UUID fund = this.ids.newId();
		this.jdbc.sql("""
				INSERT INTO payment.ledger_entry (id, operation_key, entry_type, bucket, job_id, product_id, milestone_id,
				    payment_order_id, amount_vnd, vnp_transaction_no, created_at)
				VALUES (:id, :key, 'FUND', :bucket, :job, :product, :milestone, :order, :amount, :no, :now)
				""")
			.param("id", fund)
			.param("key", "FUND:" + transactionNo)
			.param("bucket", applied != null ? "CHANGE_REQUEST" : "UNAPPLIED")
			.param("job", order.jobId())
			.param("product", order.productId())
			.param("milestone", order.milestoneId())
			.param("order", order.id())
			.param("amount", amount)
			.param("no", transactionNo)
			.param("now", Timestamp.from(now))
			.update();
		if (applied != null) {
			this.jdbc.sql("""
					INSERT INTO payment.ledger_entry (id, operation_key, entry_type, job_id, product_id, milestone_id, payment_order_id,
					    amount_vnd, created_at)
					VALUES (:id, :key, 'TOPUP_APPLIED', :job, :product, :milestone, :order, :amount, :now)
					""")
				.param("id", this.ids.newId())
				.param("key", "TOPUP_APPLIED:" + transactionNo)
				.param("job", order.jobId())
				.param("product", order.productId())
				.param("milestone", order.milestoneId())
				.param("order", order.id())
				.param("amount", amount)
				.param("now", Timestamp.from(now))
				.update();
		}
		this.jdbc.sql("""
				UPDATE payment.payment_order SET status = :status, finished_at = :now, response_code = :code,
				    transaction_status = :tstatus, vnp_transaction_no = :no WHERE id = :id
				""")
			.param("id", order.id())
			.param("status", applied != null ? "PAID" : "UNAPPLIED")
			.param("now", Timestamp.from(now))
			.param("code", responseCode)
			.param("tstatus", transactionStatus)
			.param("no", transactionNo)
			.update();
		this.auditLog.record(AuditEntry.of(AuditActor.system(), applied != null ? "payment.top_up_applied" : "payment.fund_unapplied",
				AuditObject.of("payment.payment_order", order.id())).forJob(order.jobId()));
		if (reason != null && amount > 0) {
			this.refunds.request(fund, order, amount, reason);
		}
		if (applied != null) {
			String title = this.funding.byId(order.jobId()).map(FundingJob::title).orElse("");
			this.notifications.send(new NotificationRequest(RECEIVED, order.id(),
					List.of(new Recipient(order.customerId(), Audience.CUSTOMER)),
					Map.of("job", title, "amount", vnd(amount), "n", String.valueOf(applied.number())), "/thanh-toan/" + order.id(),
					order.jobId(), null));
		}
	}

	/**
	 * AD-14: a Change Request that changed a Milestone's price voids that Milestone's open {@code FUNDING} order. Called
	 * once a later Agreement version is in force, it voids the Job's open funding order when its amount is no longer its
	 * Milestone's price, so the Customer's screens stop offering an order for a price that no longer stands. The order is
	 * closed here only: VNPay's page stays payable until the order's 15 minutes pass, and money that still arrives on it
	 * is refunded as on any closed order. A top-up order pays a difference, not a price, and is left alone. So is the
	 * order of a Milestone the request removed, which is not this rule's case: M1 refuses its money by the Milestone's
	 * state. This is a courtesy to the Customer and no guard: M1 compares the money with the price under the Job lock in
	 * any case ({@code tryFund}), which also holds for an order made while the request was taking effect.
	 * @return whether an order was voided
	 */
	@Transactional
	boolean voidOutdated(UUID jobId) {
		Order open = this.jdbc
			.sql("SELECT " + COLUMNS + " FROM payment.payment_order WHERE job_id = :job AND status = 'OPEN' AND purpose = 'FUNDING'")
			.param("job", jobId)
			.query(PaymentOrders::order)
			.optional()
			.orElse(null);
		if (open == null || !outdated(open)) {
			return false;
		}
		int voided = this.jdbc
			.sql("UPDATE payment.payment_order SET status = 'VOIDED', finished_at = :now WHERE id = :id AND status = 'OPEN'")
			.param("id", open.id())
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
		if (voided == 1) {
			this.auditLog.record(AuditEntry.of(AuditActor.system(), "payment.order_voided",
					AuditObject.of("payment.payment_order", open.id())).forJob(jobId));
		}
		return voided == 1;
	}

	/**
	 * {@value #EXPIRY} (AD-14): 15 minutes after its creation an order is reconciled with VNPay, in the Deadline's
	 * transaction. Where VNPay's API is in use, an order still open, or one a later order voided, is asked about with
	 * {@code querydr} ({@link OrderReconcile}) and stays as it is until VNPay answers: the Customer may have paid it and
	 * its IPN may never have come. The query runs behind the refunds in the VNPay lane. An open order also gets a second
	 * Deadline, {@link #UNSETTLED_AFTER} from now, which expires it if the query ended without settling it
	 * ({@link #unsettled}). Where refunds are recorded on the platform alone (AD-15) that API is not in use, and an open
	 * order expires at once.
	 * @return whether there was anything to do
	 */
	@Transactional
	boolean atExpiry(UUID orderId) {
		if (!this.refunds.throughVnpay()) {
			return expire(orderId);
		}
		Order order = byId(orderId).orElse(null);
		if (order == null || !("OPEN".equals(order.status()) || "VOIDED".equals(order.status()))) {
			return false;
		}
		this.operations.request(new OperationRequest(OrderReconcile.TYPE, order.id(),
				Map.of("orderId", order.id().toString(), "jobId", order.jobId().toString()), null, null, 1));
		if ("OPEN".equals(order.status())) {
			this.deadlines.schedule(new DeadlineRequest(EXPIRY, order.id(), UNSETTLED, order.jobId(),
					this.clock.instant().plus(UNSETTLED_AFTER)));
		}
		return true;
	}

	/**
	 * {@value #EXPIRY}, generation {@value #UNSETTLED}: the order is still open long after VNPay was to be asked about
	 * it. While the query is still under way, as after a backend that was down for hours, the order goes on waiting for
	 * its answer and this comes again at the next poll: expiring it now would have a payment refunded that the query is
	 * about to apply. Once the query has ended and left the order open, because its last attempt died with the process
	 * or failed in an unforeseen way, the order expires here, so that none waits for good. A payment found afterwards,
	 * by an Administrator's retry or a late IPN, is booked on the expired order and refunded.
	 * @return {@code FIRED} when the order expired here, {@code REARM} while its query is under way, {@code OBSOLETE}
	 * for an order no longer open
	 */
	@Transactional
	DeadlineOutcome unsettled(UUID orderId) {
		Order order = byId(orderId).orElse(null);
		if (order == null || !"OPEN".equals(order.status())) {
			return DeadlineOutcome.OBSOLETE;
		}
		boolean underWay = this.operations.find(OrderReconcile.TYPE + ":" + orderId)
			.filter(query -> !query.status().isCompleted())
			.isPresent();
		if (underWay) {
			return DeadlineOutcome.REARM;
		}
		return expire(orderId) ? DeadlineOutcome.FIRED : DeadlineOutcome.OBSOLETE;
	}

	/** An order still open expires and its Customer is told (AD-14); any other is left as it is. */
	@Transactional
	boolean expire(UUID orderId) {
		Order order = byId(orderId).orElse(null);
		if (order == null || !"OPEN".equals(order.status())) {
			return false;
		}
		int expired = this.jdbc
			.sql("UPDATE payment.payment_order SET status = 'EXPIRED', finished_at = :now WHERE id = :id AND status = 'OPEN'")
			.param("id", orderId)
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
		if (expired == 0) {
			return false;
		}
		notifyFailed(order);
		return true;
	}

	Optional<Order> byId(UUID orderId) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM payment.payment_order WHERE id = :id")
			.param("id", orderId)
			.query(PaymentOrders::order)
			.optional();
	}

	List<Order> ofJob(UUID jobId) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM payment.payment_order WHERE job_id = :job ORDER BY created_at DESC, id")
			.param("job", jobId)
			.query(PaymentOrders::order)
			.list();
	}

	/** Each Milestone of a confirmed Agreement has its ledger account, created once (AD-15). */
	void ensureAccount(UUID milestoneId, UUID jobId, UUID productId, Instant now) {
		this.jdbc.sql("""
				INSERT INTO payment.ledger_account (milestone_id, job_id, product_id, created_at)
				VALUES (:milestone, :job, :product, :now) ON CONFLICT (milestone_id) DO NOTHING
				""")
			.param("milestone", milestoneId)
			.param("job", jobId)
			.param("product", productId)
			.param("now", Timestamp.from(now))
			.update();
	}

	private Optional<Order> byReference(String txnRef) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM payment.payment_order WHERE txn_ref = :ref")
			.param("ref", txnRef)
			.query(PaymentOrders::order)
			.optional();
	}

	/** AD-4's lock order: after the Job row ({@code tryFund}), the Milestone's ledger account. */
	private void lockAccount(UUID milestoneId, UUID jobId, UUID productId, Instant now) {
		ensureAccount(milestoneId, jobId, productId, now);
		this.jdbc.sql("SELECT milestone_id FROM payment.ledger_account WHERE milestone_id = :id FOR UPDATE")
			.param("id", milestoneId)
			.query(UUID.class)
			.single();
	}

	/**
	 * Why {@code job} refused the payment: J6's Crew guard, a price that moved since the order was made, or anything
	 * else (FR-41, AD-14, AD-41). The price is read after {@code tryFund} took the Job lock, so it is the one M1
	 * compared the payment with.
	 */
	private Refunds.Reason notFundable(Order order) {
		ApiException refusal = this.funding.refusal(order.jobId(), order.milestoneId());
		if (refusal != null && refusal.reason().filter("NO_SIGNED_CREW"::equals).isPresent()) {
			return Refunds.Reason.CREW_CHANGED;
		}
		return outdated(order) ? Refunds.Reason.WRONG_AMOUNT : Refunds.Reason.NOT_FUNDABLE;
	}

	/** Whether the order's Milestone still stands in its Job with another price than the order was made for. */
	private boolean outdated(Order order) {
		return this.funding.byId(order.jobId())
			.stream()
			.flatMap(job -> job.milestones().stream())
			.anyMatch(milestone -> milestone.milestoneId().equals(order.milestoneId())
					&& milestone.priceVnd() != order.amountVnd());
	}

	private boolean funded(String transactionNo) {
		return this.jdbc.sql("SELECT EXISTS (SELECT 1 FROM payment.ledger_entry WHERE entry_type = 'FUND' AND vnp_transaction_no = :no)")
			.param("no", transactionNo)
			.query(Boolean.class)
			.single();
	}

	/** The Customer hears of a failed order, unless the order outlived its Job or its Customer (AD-24). */
	private void notifyFailed(Order order) {
		if (order.customerId() == null || !this.roles.roleOf(order.jobId(), order.customerId()).isCustomer()) {
			return;
		}
		FundingJob job = this.funding.byId(order.jobId()).orElse(null);
		int number = job == null ? 1 : job.milestones()
			.stream()
			.filter(milestone -> milestone.milestoneId().equals(order.milestoneId()))
			.mapToInt(FundingMilestone::number)
			.findFirst()
			.orElse(1);
		this.notifications.send(new NotificationRequest(FAILED, cause("failed:" + order.id()),
				List.of(new Recipient(order.customerId(), Audience.CUSTOMER)),
				Map.of("job", job == null ? "" : job.title(), "n", String.valueOf(number)), "/thanh-toan/" + order.id(),
				order.jobId(), null));
	}

	/**
	 * VNPay's amount, sent in hundredths of a VND, as whole VND.
	 * @return {@code null} when it is missing, no number, not positive, or not a whole number of VND
	 */
	static @Nullable Long wholeVnd(@Nullable String hundredths) {
		try {
			long value = hundredths == null ? 0 : Long.parseLong(hundredths);
			return value > 0 && value % 100 == 0 ? value / 100 : null;
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

	private static UUID cause(String fact) {
		return UUID.nameUUIDFromBytes(fact.getBytes(StandardCharsets.UTF_8));
	}

	/** "2.000.000 VND", as UX-DR20 writes whole VND. */
	static String vnd(long amount) {
		return String.format(Locale.ROOT, "%,d", amount).replace(',', '.') + " VND";
	}

	private static Order order(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
		Timestamp finished = rs.getTimestamp("finished_at");
		return new Order(rs.getObject("id", UUID.class), rs.getObject("job_id", UUID.class),
				rs.getObject("product_id", UUID.class), rs.getObject("milestone_id", UUID.class),
				rs.getObject("customer_account_id", UUID.class), rs.getLong("amount_vnd"), rs.getString("txn_ref"),
				rs.getString("status"), rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("expires_at").toInstant(),
				finished == null ? null : finished.toInstant(), rs.getString("purpose"),
				rs.getObject("change_request_id", UUID.class));
	}

}
