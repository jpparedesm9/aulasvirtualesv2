package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.Cancellation;
import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: PayPalWebhookService
 *
 * PayPal webhook (spec A §7): verifies, deduplicates by id and dispatches. Returns the HTTP code to answer with. It is not transactional:
 * the processing is read, call PayPal ({@code reconcile}) and write in short transactions, and it never holds a connection while waiting
 * for PayPal. It never logs the body or the headers. Subscriptions that are not platform plans are offered, always by their PayPal id, to
 * the {@link PayPalSubscriptionHandler}s (memberships, spec B R1).
 */
@Service
public class PayPalWebhookService {

    private static final Logger log = LoggerFactory.getLogger(PayPalWebhookService.class);
    /**
     * Constant: MAX_BODY
     *
     * Body cap in bytes (spec §7); the controller reads at most one more to know whether it was exceeded.
     */
    public static final int MAX_BODY = 64 * 1024;
    static final String UNKNOWN_SUBSCRIPTION = "unknown subscription";
    /**
     * Constant: LATE_CHARGE
     *
     * Event note for a late charge of a plan (spec §4.1.3).
     */
    public static final String LATE_CHARGE = "cobro tardío: se reembolsa entero";
    /**
     * Constant: PAID_AFTER_FAILURE
     *
     * Note for a {@code PAYMENT.FAILED} that arrived after a retry did charge: it is not marked {@code PAST_DUE}.
     */
    static final String PAID_AFTER_FAILURE = "cobrado después del fallo: no se marca el pago atrasado";
    /**
     * Constant: LATE_CHARGE_ABSORBED
     *
     * Event note for the refund or reversal of a late charge: nothing is recorded.
     */
    public static final String LATE_CHARGE_ABSORBED = "cobro tardío: lo absorbe la plataforma";

    private final PayPalClient paypal;
    private final PayPalConfigProvider config;
    private final PayPalEventStore events;
    private final SubscriptionStore subs;
    private final SubscriptionService subscriptions;
    private final PaymentStore payments;
    private final BillingNotifier notifier;
    private final ObjectMapper mapper;
    private final ObjectProvider<PayPalSubscriptionHandler> handlers;
    private final TransactionTemplate tx;
    private final PackService packs;
    private final LateChargeRefunds lateCharges;

    PayPalWebhookService(PayPalClient paypal, PayPalConfigProvider config, PayPalEventStore events, SubscriptionStore subs, SubscriptionService subscriptions,
                         PaymentStore payments, BillingNotifier notifier, ObjectMapper mapper, ObjectProvider<PayPalSubscriptionHandler> handlers,
                         PlatformTransactionManager txManager, PackService packs, LateChargeRefunds lateCharges) {
        this.packs = packs;
        this.lateCharges = lateCharges;
        this.paypal = paypal;
        this.config = config;
        this.events = events;
        this.subs = subs;
        this.subscriptions = subscriptions;
        this.payments = payments;
        this.notifier = notifier;
        this.mapper = mapper;
        this.handlers = handlers;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Function: handle
     *
     * Verifies the PayPal webhook signature, deduplicates by event id and dispatches by type. A missing, empty body, larger than
     * {@link #MAX_BODY}, unreadable or without a valid signature gives 401; a processing failure gives 500 (the event is left without
     * {@code processed_at} and PayPal retries); an already processed duplicate gives 200.
     *
     * Parameters:
     *
     *    headers - Request headers, to verify the signature.
     *    rawBody - The body exactly as it arrived, or {@code null} if it exceeded {@link #MAX_BODY}.
     *
     * Returns:
     *
     *    The HTTP code to answer with: 200, 401 or 500.
     */
    public int handle(Map<String, String> headers, byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0 || rawBody.length > MAX_BODY) return 401;
        PayPalConfig c = config.current();
        if (!paypal.verifyWebhookSignature(c, headers, rawBody)) return 401;
        JsonNode n;
        try {
            n = mapper.readTree(rawBody);
        } catch (JacksonException e) {
            return 401;
        }
        if (n == null || !n.isObject()) return 401;
        String id = n.path("id").asString("");
        String type = n.path("event_type").asString("");
        if (id.isBlank() || type.isBlank()) return 401;
        JsonNode resource = n.path("resource");
        String resourceId = resource.path("id").asString(null);
        try {
            if (!events.insertIfAbsent(id, type, resourceId) && events.isProcessed(id)) return 200;   // already processed duplicate
            events.markDone(id, process(id, type, resource));
            return 200;
        } catch (RuntimeException e) {
            log.warn("Webhook PayPal {} ({}) falló: {}", id, type, e.getClass().getSimpleName());
            try {
                events.markProcessed(id, e.getClass().getSimpleName());   // processed_at stays NULL: PayPal retries and it is reprocessed
            } catch (RuntimeException ignored) {
                // without a database there is nowhere to note it either: the 500 is enough for PayPal to retry
            }
            return 500;
        }
    }

    /**
     * Function: process
     *
     * Dispatches a verified event by type (subscription, sale, refund or reversal, capture of a pack); other types are marked processed
     * with no action.
     *
     * Returns:
     *
     *    The note to store alongside the already processed event ({@code null} = no note).
     */
    private String process(String eventId, String type, JsonNode resource) {
        return switch (type) {
            case "BILLING.SUBSCRIPTION.ACTIVATED", "BILLING.SUBSCRIPTION.UPDATED", "BILLING.SUBSCRIPTION.RE-ACTIVATED",
                 "BILLING.SUBSCRIPTION.CANCELLED", "BILLING.SUBSCRIPTION.EXPIRED" -> {
                String paypalId = resource.path("id").asString(null);
                yield withSub(paypalId, s -> { subscriptions.reconcile(s); return null; }, new PayPalSubscriptionHandler.Event(type, paypalId, null));
            }
            case "BILLING.SUBSCRIPTION.PAYMENT.FAILED", "BILLING.SUBSCRIPTION.SUSPENDED" -> {
                String paypalId = resource.path("id").asString(null);
                if ("BILLING.SUBSCRIPTION.PAYMENT.FAILED".equals(type) && paidAfterFailure(paypalId, resource)) yield PAID_AFTER_FAILURE;
                yield withSub(paypalId, s -> { subscriptions.markPastDue(s); return null; }, new PayPalSubscriptionHandler.Event(type, paypalId, null));
            }
            case "PAYMENT.SALE.COMPLETED" -> {
                String paypalId = resource.path("billing_agreement_id").asString(null);
                PayPalSubscriptionHandler.Sale sale = parseSale(resource);
                yield withSub(paypalId, s -> saleCompleted(s, sale), new PayPalSubscriptionHandler.Event(type, paypalId, sale));
            }
            case "PAYMENT.SALE.REFUNDED", "PAYMENT.SALE.REVERSED" -> saleReversed(eventId, type, resource);
            case "PAYMENT.CAPTURE.COMPLETED" -> {
                // One-time payment for a pack (ADR-0101): custom_id = pack:<order>; other one-time payments are not ours and are just
                // noted.
                Integer cents = null;
                try {
                    cents = new BigDecimal(resource.path("amount").path("value").asString("")).movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
                } catch (NumberFormatException | ArithmeticException ignored) { /* no readable amount: the order's is used */ }
                yield packs.onCaptureCompleted(resource.path("custom_id").asString(null), resource.path("id").asString(null), cents);
            }
            default -> null;   // other types: they are stored and marked processed with no action
        };
    }

    /**
     * Function: paidAfterFailure
     *
     * PayPal retries a failed charge and the subscription stays {@code ACTIVE} in the meantime, so a {@code PAYMENT.FAILED} can arrive (or
     * be redelivered) when a retry has already charged: marking it {@code PAST_DUE} would warn about an overdue payment that is already
     * paid. PayPal is checked for {@code COMPLETED} sales after the failure time ({@code billing_info.last_failed_payment.time} of the
     * notice); it applies equally to plans and memberships. Without a failure time, or if PayPal does not respond, it is marked as before
     * (the sweep and the sale's webhook return it to {@code ACTIVE}).
     */
    private boolean paidAfterFailure(String paypalId, JsonNode resource) {
        Instant failedAt = PayPalClient.paypalTime(resource.path("billing_info").path("last_failed_payment").path("time"));
        if (paypalId == null || failedAt == null) return false;
        try {
            return paypal.listTransactions(config.current(), paypalId, failedAt, Instant.now()).stream()
                    .anyMatch(t -> "COMPLETED".equals(t.status()) && t.time() != null && t.time().isAfter(failedAt));
        } catch (RuntimeException e) {
            log.warn("PAYMENT.FAILED de {}: no se pudieron leer las ventas posteriores ({}); se marca el pago atrasado", paypalId, e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Function: replaySale
     *
     * Sale recovered by the sweep ({@link SaleRecoveryImpl}): its {@code PAYMENT.SALE.COMPLETED} did not arrive. Same path as the webhook
     * (platform plan or the handler that claims it), without going through {@code paypal_event}: idempotency is that of the sale id.
     */
    String replaySale(String paypalSubscriptionId, PayPalSubscriptionHandler.Sale sale) {
        return withSub(paypalSubscriptionId, s -> saleCompleted(s, sale), new PayPalSubscriptionHandler.Event("PAYMENT.SALE.COMPLETED", paypalSubscriptionId, sale));
    }

    /**
     * Function: withSub
     *
     * Platform subscription by its PayPal id; if it is not one, the first SPI that claims it; if nobody does, «unknown subscription».
     */
    private String withSub(String paypalId, Function<Sub, String> action, PayPalSubscriptionHandler.Event forward) {
        if (paypalId == null || paypalId.isBlank()) return UNKNOWN_SUBSCRIPTION;
        Optional<Sub> s = subs.byPayPalId(paypalId);
        if (s.isPresent()) return action.apply(s.get());
        for (PayPalSubscriptionHandler h : handlers.orderedStream().toList()) {
            PayPalSubscriptionHandler.Result r = h.onEvent(forward);
            if (r.handled()) return r.note();
        }
        return UNKNOWN_SUBSCRIPTION;
    }

    /**
     * Function: parseSale
     *
     * Sale with a valid id and amount (cents that fit in an int), or {@code null}. Without a valid date, now and marked without a date
     * ({@code paidAtKnown = false}): it will never be a late charge. The fee ({@code transaction_fee.value}) is parsed the same way as the
     * amount and is null on any failure.
     */
    static PayPalSubscriptionHandler.Sale parseSale(JsonNode resource) {
        String saleId = resource.path("id").asString("");
        Integer amount = cents(resource.path("amount").path("total").asString(""));
        if (amount == null || saleId.isBlank()) return null;
        Instant paidAt;
        boolean known = true;
        try {
            paidAt = Instant.parse(resource.path("create_time").asString(""));
        } catch (DateTimeParseException e) {
            paidAt = Instant.now();
            known = false;
        }
        return new PayPalSubscriptionHandler.Sale(saleId, amount, paidAt, cents(resource.path("transaction_fee").path("value").asString("")), known);
    }

    /**
     * Function: cents
     *
     * Cents (int) of a non-negative decimal amount, or {@code null} if it is missing or not valid.
     */
    private static Integer cents(String value) {
        try {
            BigDecimal v = new BigDecimal(value);
            return v.signum() < 0 ? null : v.movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    /**
     * Function: saleCompleted
     *
     * Records the payment (the sale id is unique: a retry does not duplicate it), reconciles (extends the period; a PAST_DUE goes back to
     * ACTIVE) and warns only the first time. If PayPal does not respond during reconciliation, the payment and the notice are already there
     * and the failure is rethrown: PayPal retries and the reconciliation completes. A late charge (executed after the cancellation was
     * requested) follows {@link #lateCharge}.
     */
    private String saleCompleted(Sub s, PayPalSubscriptionHandler.Sale sale) {
        if (sale == null) {
            log.warn("Venta de PayPal sin id o con importe no válido para la suscripción {}", s.id());
            subscriptions.reconcile(s);
            return "invalid sale";
        }
        Optional<String> late = lateCharge(s, sale);
        if (late.isPresent()) return late.get();
        // under the subscription lock (the cancellation is recorded under the same one): a legitimate charge with the cancellation
        // requested extends the period here, because the reconciliation of a row with the cancellation requested does not move it (and
        // PayPal, once cancelled, does not give the next charge)
        boolean inserted = Boolean.TRUE.equals(tx.execute(st -> {
            subs.lock(s.id());
            Sub fresh = subs.byId(s.id()).orElse(s);
            boolean ins = payments.insertIfAbsent(new PaymentStore.Payment(UUID.randomUUID(), s.tenantId(), s.id(), "PLATFORM_PLAN", sale.amountCents(),
                    sale.saleId(), "COMPLETED", sale.paidAt(), null));
            if (ins) subscriptions.extendForLegitimateSale(fresh, sale.paidAt());
            return ins;
        }));
        RuntimeException failure = null;
        try {
            subscriptions.reconcile(s);
        } catch (RuntimeException e) {
            failure = e;
        }
        if (inserted) notifier.paymentReceived(s, sale.amountCents());
        if (failure != null) throw failure;
        return null;
    }

    /**
     * Function: lateCharge
     *
     * Late charge of a plan (spec §4.1.3): under the subscription lock its cancellation is re-read; if the charge is later than the
     * request, the payment is stored with {@code late_charge} and nothing else (no reconciliation, so the period is not extended, and no
     * «payment received»). Outside the transaction it is fully refunded (if that fails, the fast tick retries it) and the cancellation is
     * retried in PayPal. It never throws because of PayPal. Empty if the charge is not late.
     */
    private Optional<String> lateCharge(Sub s, PayPalSubscriptionHandler.Sale sale) {
        Optional<UUID> recorded = tx.execute(st -> {
            subs.lock(s.id());
            Sub fresh = subs.byId(s.id()).orElse(s);
            if (!sale.paidAtKnown()) {   // without the charge time it is not compared with the arrival: it is treated as legitimate
                if (fresh.cancellation() != null) {
                    log.warn("Venta {} de la suscripción {} sin fecha de cobro legible con la baja pedida: se trata como legítima, revisar", sale.saleId(), s.id());
                }
                return null;
            }
            if (!Cancellation.isLateCharge(fresh.cancellation(), sale.paidAt())) return null;
            UUID id = UUID.randomUUID();
            boolean inserted = payments.insertIfAbsent(new PaymentStore.Payment(id, fresh.tenantId(), fresh.id(), "PLATFORM_PLAN", sale.amountCents(), sale.saleId(),
                    "COMPLETED", sale.paidAt(), null, true));
            return inserted ? Optional.of(id) : Optional.<UUID>empty();
        });
        if (recorded == null) return Optional.empty();
        if (recorded.isPresent()) {   // a resend does not refund again: if the first failed, the tick retries it
            log.warn("Cobro tardío {} de la suscripción {}: llegó con la baja pedida, se reembolsa entero", recorded.get(), s.id());
            lateCharges.refund(recorded.get(), sale.saleId());
            try {
                subscriptions.retryRequestedCancel(s);
            } catch (RuntimeException e) {
                log.warn("Cobro tardío de la suscripción {}: no se pudo reintentar la baja ({})", s.id(), e.getClass().getSimpleName());
            }
        }
        return Optional.of(LATE_CHARGE);
    }

    /**
     * Function: saleReversed
     *
     * Refund or reversal. A late charge, of whatever type, did not enter the ledger: nothing is recorded or offered to the handlers (note
     * {@link #LATE_CHARGE_ABSORBED}) and it moves to REFUNDED if the reversal or refund is total. A payment that is not a membership one
     * moves to REFUNDED straight away. A membership one is offered to the handlers inside a transaction and with the payment row locked
     * (P3): the handler computes under that lock what remains to be refunded, so two simultaneous refunds do not debit more than the
     * payment. Afterwards, in the same transaction, the payment moves to REFUNDED only if the amount refunded in the ledger reaches the
     * gross; a partial one leaves it COMPLETED. The external reference is the refund id ({@code resource.id}) or, in a reversal (whose
     * resource is the sale itself), the event id, which PayPal repeats on retry (to be verified in the sandbox). The member's entitlement
     * is not touched (human decision). The note of the first handler that gives one is stored with the event.
     */
    private String saleReversed(String eventId, String type, JsonNode resource) {
        String saleId = resource.path("sale_id").asString(resource.path("id").asString(null));
        if (saleId == null || saleId.isBlank()) return "unknown payment";
        Optional<PaymentStore.Payment> found = payments.bySaleId(saleId);
        if (found.isEmpty()) return "unknown payment";
        PaymentStore.Payment p = found.get();
        if (p.lateCharge()) {
            // a partial one (done by hand in PayPal) leaves it COMPLETED: the tick requests the total refund, which returns whatever is
            // missing
            if (type.endsWith("REVERSED") || refundedCents(resource, p.amountCents()) >= p.amountCents()) payments.markRefunded(p.id());
            return LATE_CHARGE_ABSORBED;
        }
        if (!"MEMBERSHIP".equals(p.kind())) {
            payments.markRefunded(p.id());
            return null;
        }
        boolean reversal = type.endsWith("REVERSED");
        String kind = reversal ? "REVERSAL" : "REFUND";
        long amount = refundedCents(resource, p.amountCents());
        String refundId = resource.path("id").asString("");
        String externalRef = reversal || refundId.isBlank() ? eventId : refundId;
        return tx.execute(st -> {
            payments.lockForUpdate(p.id());
            String note = null;
            for (PayPalSubscriptionHandler h : handlers.orderedStream().toList()) {
                String n = h.onPaymentReversed(new PayPalSubscriptionHandler.Reversal(p.id(), p.tenantId(), kind, amount, externalRef));
                if (note == null) note = n;
            }
            if (payments.refundedCents(p.id()) >= p.amountCents()) payments.markRefunded(p.id());
            return note;
        });
    }

    /**
     * Function: replayRefund
     *
     * TOTAL refund whose webhook did not arrive (ADR-0122), through the same path as {@code PAYMENT.SALE.REFUNDED}: without an amount (the
     * entire payment) and with the reference {@link #recoveredRefundRef}. If the webhook arrives later, the ledger does not debit more than
     * the payment.
     *
     * Parameters:
     *
     *    saleId - Id of the PayPal sale whose total refund was recovered.
     *
     * Returns:
     *
     *    The note the event would have stored ({@code null} = no note).
     */
    String replayRefund(String saleId) {
        return saleReversed(recoveredRefundRef(saleId), "PAYMENT.SALE.REFUNDED", mapper.createObjectNode().put("sale_id", saleId));
    }

    /**
     * Function: recoveredRefundRef
     *
     * External reference of a refund recovered by the sweep (there is no PayPal refund id).
     */
    static String recoveredRefundRef(String saleId) { return "recovered-refund:" + saleId; }

    /**
     * Function: refundedCents
     *
     * Amount refunded ({@code amount.total} of the refund) limited to that of the payment; if missing or not valid, the entire payment.
     */
    static long refundedCents(JsonNode resource, int paymentCents) {
        try {
            long cents = new BigDecimal(resource.path("amount").path("total").asString("")).abs().movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
            return cents > 0 && cents <= paymentCents ? cents : paymentCents;
        } catch (NumberFormatException | ArithmeticException e) {
            return paymentCents;
        }
    }
}
