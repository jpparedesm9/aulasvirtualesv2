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
 * Webhook de PayPal (spec A §7): verifica, deduplica por id y despacha. Devuelve el código HTTP a responder. No es transaccional: el
 * procesamiento es leer, llamar a PayPal ({@code reconcile}) y escribir en transacciones cortas, y nunca sostiene una conexión
 * mientras espera a PayPal. Nunca registra el cuerpo ni las cabeceras. Las suscripciones que no son planes de plataforma se ofrecen,
 * siempre por su id de PayPal, a los {@link PayPalSubscriptionHandler} (membresías, spec B R1).
 */
@Service
public class PayPalWebhookService {

    private static final Logger log = LoggerFactory.getLogger(PayPalWebhookService.class);
    /**
     * Constant: MAX_BODY
     *
     * Tope del cuerpo en bytes (spec §7); el controlador lee a lo sumo uno más para saber si se pasó.
     */
    public static final int MAX_BODY = 64 * 1024;
    static final String UNKNOWN_SUBSCRIPTION = "unknown subscription";
    /**
     * Constant: LATE_CHARGE
     *
     * Nota del evento de un cobro tardío de plan (spec §4.1.3).
     */
    public static final String LATE_CHARGE = "cobro tardío: se reembolsa entero";
    /**
     * Constant: PAID_AFTER_FAILURE
     *
     * Nota de un {@code PAYMENT.FAILED} que llegó después de que un reintento sí cobrara: no se marca {@code PAST_DUE}.
     */
    static final String PAID_AFTER_FAILURE = "cobrado después del fallo: no se marca el pago atrasado";
    /**
     * Constant: LATE_CHARGE_ABSORBED
     *
     * Nota del evento del reembolso o reversión de un cobro tardío: no se asienta nada.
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
     * Verifica la firma del webhook de PayPal, deduplica por id de evento y despacha según el tipo. Un cuerpo ausente, vacío, mayor que
     * {@link #MAX_BODY}, ilegible o sin firma válida da 401; un fallo al procesar da 500 (el evento queda sin {@code processed_at} y PayPal
     * reintenta); un duplicado ya procesado da 200.
     *
     * Parameters:
     *
     *    headers - Cabeceras de la petición, para verificar la firma.
     *    rawBody - El cuerpo tal cual llegó, o {@code null} si superó {@link #MAX_BODY}.
     *
     * Returns:
     *
     *    El código HTTP a responder: 200, 401 o 500.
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
            if (!events.insertIfAbsent(id, type, resourceId) && events.isProcessed(id)) return 200;   // duplicado ya procesado
            events.markDone(id, process(id, type, resource));
            return 200;
        } catch (RuntimeException e) {
            log.warn("Webhook PayPal {} ({}) falló: {}", id, type, e.getClass().getSimpleName());
            try {
                events.markProcessed(id, e.getClass().getSimpleName());   // processed_at sigue NULL: PayPal reintenta y se reprocesa
            } catch (RuntimeException ignored) {
                // sin base de datos tampoco hay dónde anotarlo: el 500 basta para que PayPal reintente
            }
            return 500;
        }
    }

    /**
     * Function: process
     *
     * Despacha un evento verificado según su tipo (suscripción, venta, reembolso o reversión, captura de un paquete); los demás tipos se
     * marcan procesados sin acción.
     *
     * Returns:
     *
     *    La nota para guardar junto al evento ya procesado ({@code null} = sin nota).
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
                // Pago único de un paquete (ADR-0101): custom_id = pack:<pedido>; otros pagos únicos no son nuestros y quedan anotados.
                Integer cents = null;
                try {
                    cents = new BigDecimal(resource.path("amount").path("value").asString("")).movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
                } catch (NumberFormatException | ArithmeticException ignored) { /* sin importe legible: se usa el del pedido */ }
                yield packs.onCaptureCompleted(resource.path("custom_id").asString(null), resource.path("id").asString(null), cents);
            }
            default -> null;   // otros tipos: se guardan y se marcan procesados sin acción
        };
    }

    /**
     * Function: paidAfterFailure
     *
     * PayPal reintenta un cobro fallido y la suscripción sigue {@code ACTIVE} mientras tanto, así que un {@code PAYMENT.FAILED} puede llegar
     * (o reentregarse) cuando un reintento ya cobró: marcarlo {@code PAST_DUE} avisaría de un pago atrasado que ya está pagado. Se miran en
     * PayPal las ventas {@code COMPLETED} posteriores a la hora del fallo ({@code billing_info.last_failed_payment.time} del aviso); vale
     * igual para planes y membresías. Sin hora del fallo, o si PayPal no responde, se marca como antes (el repaso y el webhook de la venta
     * lo devuelven a {@code ACTIVE}).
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
     * Venta recuperada por el repaso ({@link SaleRecoveryImpl}): su {@code PAYMENT.SALE.COMPLETED} no llegó. Mismo camino que el webhook
     * (plan de plataforma o el manejador que la reclame), sin pasar por {@code paypal_event}: la idempotencia es la del id de venta.
     */
    String replaySale(String paypalSubscriptionId, PayPalSubscriptionHandler.Sale sale) {
        return withSub(paypalSubscriptionId, s -> saleCompleted(s, sale), new PayPalSubscriptionHandler.Event("PAYMENT.SALE.COMPLETED", paypalSubscriptionId, sale));
    }

    /**
     * Function: withSub
     *
     * Suscripción de plataforma por su id de PayPal; si no lo es, la primera SPI que la reclame; si nadie, «unknown subscription».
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
     * Venta con id e importe válidos (centavos que caben en int), o {@code null}. Sin fecha válida, ahora y marcada sin fecha
     * ({@code paidAtKnown = false}): nunca será un cobro tardío. La tarifa ({@code transaction_fee.value}) se analiza igual que el
     * importe y queda nula ante cualquier fallo.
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
     * Centavos (int) de un importe decimal no negativo, o {@code null} si falta o no es válido.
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
     * Registra el pago (el sale id es único: un reintento no lo duplica), concilia (extiende el periodo; un PAST_DUE vuelve a ACTIVE) y
     * avisa solo la primera vez. Si PayPal no responde en la conciliación, el pago y el aviso ya están y se relanza el fallo: PayPal
     * reintenta y la conciliación se completa. Un cobro tardío (ejecutado después de pedida la baja) sigue {@link #lateCharge}.
     */
    private String saleCompleted(Sub s, PayPalSubscriptionHandler.Sale sale) {
        if (sale == null) {
            log.warn("Venta de PayPal sin id o con importe no válido para la suscripción {}", s.id());
            subscriptions.reconcile(s);
            return "invalid sale";
        }
        Optional<String> late = lateCharge(s, sale);
        if (late.isPresent()) return late.get();
        // bajo el bloqueo de la suscripción (la baja se registra bajo el mismo): un cobro legítimo con la baja pedida alarga aquí el periodo,
        // porque la conciliación de una fila con la baja pedida no lo mueve (y PayPal, ya cancelada, no da el próximo cobro)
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
     * Cobro tardío de un plan (spec §4.1.3): bajo el bloqueo de la suscripción se relee su baja; si el cobro es posterior a la petición,
     * se guarda el pago con {@code late_charge} y nada más (sin conciliar, así que el periodo no se extiende, y sin «pago recibido»).
     * Fuera de la transacción se reembolsa entero (si falla, lo reintenta el tic rápido) y se reintenta la baja en PayPal. Nunca lanza
     * por PayPal. Vacío si el cobro no es tardío.
     */
    private Optional<String> lateCharge(Sub s, PayPalSubscriptionHandler.Sale sale) {
        Optional<UUID> recorded = tx.execute(st -> {
            subs.lock(s.id());
            Sub fresh = subs.byId(s.id()).orElse(s);
            if (!sale.paidAtKnown()) {   // sin la hora del cobro no se compara con la llegada: se trata como legítimo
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
        if (recorded.isPresent()) {   // un reenvío no vuelve a reembolsar: si el primero falló, el tic lo reintenta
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
     * Reembolso o reversión. Un cobro tardío, sea del tipo que sea, no entró en el libro mayor: nada se asienta ni se ofrece a los
     * manejadores (nota {@link #LATE_CHARGE_ABSORBED}) y pasa a REFUNDED si la reversión o el reembolso es total. Un pago que no es de
     * membresía pasa a REFUNDED sin más. Uno de membresía se ofrece a los manejadores dentro de una transacción y con la fila del pago
     * bloqueada (P3): el manejador calcula bajo ese bloqueo lo que queda por reembolsar, así que dos reembolsos simultáneos no debitan
     * más que el pago. Después, en la misma transacción, el pago pasa a REFUNDED solo si lo
     * reembolsado en el libro mayor alcanza el bruto; uno parcial lo deja COMPLETED. La referencia externa es el id del reembolso
     * ({@code resource.id}) o, en una reversión (cuyo recurso es la propia venta), el id del evento, que PayPal repite al reintentar
     * (pendiente de comprobar en sandbox). El derecho del miembro no se toca (decisión humana). La nota del primer manejador que la dé
     * se guarda con el evento.
     */
    private String saleReversed(String eventId, String type, JsonNode resource) {
        String saleId = resource.path("sale_id").asString(resource.path("id").asString(null));
        if (saleId == null || saleId.isBlank()) return "unknown payment";
        Optional<PaymentStore.Payment> found = payments.bySaleId(saleId);
        if (found.isEmpty()) return "unknown payment";
        PaymentStore.Payment p = found.get();
        if (p.lateCharge()) {
            // uno parcial (hecho a mano en PayPal) lo deja COMPLETED: el tic pide el reembolso total, que devuelve lo que falte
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
     * Reembolso TOTAL cuyo webhook no llegó (ADR-0122), por el mismo camino que {@code PAYMENT.SALE.REFUNDED}: sin importe (el pago
     * entero) y con la referencia {@link #recoveredRefundRef}. Si el webhook llega después, el libro mayor no debita más que el pago.
     *
     * Parameters:
     *
     *    saleId - Id de la venta de PayPal cuyo reembolso total se recuperó.
     *
     * Returns:
     *
     *    La nota que habría guardado el evento ({@code null} = sin nota).
     */
    String replayRefund(String saleId) {
        return saleReversed(recoveredRefundRef(saleId), "PAYMENT.SALE.REFUNDED", mapper.createObjectNode().put("sale_id", saleId));
    }

    /**
     * Function: recoveredRefundRef
     *
     * Referencia externa de un reembolso recuperado por el repaso (no hay id de reembolso de PayPal).
     */
    static String recoveredRefundRef(String saleId) { return "recovered-refund:" + saleId; }

    /**
     * Function: refundedCents
     *
     * Importe reembolsado ({@code amount.total} del reembolso) limitado al del pago; si falta o no es válido, el pago entero.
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
