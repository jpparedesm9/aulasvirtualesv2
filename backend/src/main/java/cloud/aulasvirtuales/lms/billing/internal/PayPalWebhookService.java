package cloud.aulasvirtuales.lms.billing.internal;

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
 * Webhook de PayPal (spec A §7): verifica, deduplica por id y despacha. Devuelve el código HTTP a responder. No es transaccional: el
 * procesamiento es leer, llamar a PayPal ({@code reconcile}) y escribir en transacciones cortas, y nunca sostiene una conexión
 * mientras espera a PayPal. Nunca registra el cuerpo ni las cabeceras. Las suscripciones que no son planes de plataforma se ofrecen,
 * siempre por su id de PayPal, a los {@link PayPalSubscriptionHandler} (membresías, spec B R1).
 */
@Service
public class PayPalWebhookService {

    private static final Logger log = LoggerFactory.getLogger(PayPalWebhookService.class);
    /** Tope del cuerpo en bytes (spec §7); el controlador lee a lo sumo uno más para saber si se pasó. */
    public static final int MAX_BODY = 64 * 1024;
    static final String UNKNOWN_SUBSCRIPTION = "unknown subscription";
    /** Nota de un segundo reembolso (o reversión) parcial del mismo pago: el libro mayor admite un asiento por tipo (R10). */
    static final String EXTRA_PARTIAL_REFUND = "reembolso parcial adicional no registrado: ajustar a mano";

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

    PayPalWebhookService(PayPalClient paypal, PayPalConfigProvider config, PayPalEventStore events, SubscriptionStore subs, SubscriptionService subscriptions,
                         PaymentStore payments, BillingNotifier notifier, ObjectMapper mapper, ObjectProvider<PayPalSubscriptionHandler> handlers,
                         PlatformTransactionManager txManager, PackService packs) {
        this.packs = packs;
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

    /** @param rawBody el cuerpo tal cual llegó, o {@code null} si superó {@link #MAX_BODY} */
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

    /** @return nota para guardar junto al evento ya procesado ({@code null} = sin nota) */
    private String process(String eventId, String type, JsonNode resource) {
        return switch (type) {
            case "BILLING.SUBSCRIPTION.ACTIVATED", "BILLING.SUBSCRIPTION.UPDATED", "BILLING.SUBSCRIPTION.RE-ACTIVATED",
                 "BILLING.SUBSCRIPTION.CANCELLED", "BILLING.SUBSCRIPTION.EXPIRED" -> {
                String paypalId = resource.path("id").asString(null);
                yield withSub(paypalId, s -> { subscriptions.reconcile(s); return null; }, new PayPalSubscriptionHandler.Event(type, paypalId, null));
            }
            case "BILLING.SUBSCRIPTION.PAYMENT.FAILED", "BILLING.SUBSCRIPTION.SUSPENDED" -> {
                String paypalId = resource.path("id").asString(null);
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

    /** Suscripción de plataforma por su id de PayPal; si no lo es, la primera SPI que la reclame; si nadie, «unknown subscription». */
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
     * Venta con id e importe válidos (centavos que caben en int), o {@code null}. Sin fecha válida, ahora. La tarifa
     * ({@code transaction_fee.value}) se analiza igual que el importe y queda nula ante cualquier fallo.
     */
    static PayPalSubscriptionHandler.Sale parseSale(JsonNode resource) {
        String saleId = resource.path("id").asString("");
        Integer amount = cents(resource.path("amount").path("total").asString(""));
        if (amount == null || saleId.isBlank()) return null;
        Instant paidAt;
        try {
            paidAt = Instant.parse(resource.path("create_time").asString(""));
        } catch (DateTimeParseException e) {
            paidAt = Instant.now();
        }
        return new PayPalSubscriptionHandler.Sale(saleId, amount, paidAt, cents(resource.path("transaction_fee").path("value").asString("")));
    }

    /** Centavos (int) de un importe decimal no negativo, o {@code null} si falta o no es válido. */
    private static Integer cents(String value) {
        try {
            BigDecimal v = new BigDecimal(value);
            return v.signum() < 0 ? null : v.movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    /**
     * Registra el pago (el sale id es único: un reintento no lo duplica), concilia (extiende el periodo; un PAST_DUE vuelve a ACTIVE) y
     * avisa solo la primera vez. Si PayPal no responde en la conciliación, el pago y el aviso ya están y se relanza el fallo: PayPal
     * reintenta y la conciliación se completa.
     */
    private String saleCompleted(Sub s, PayPalSubscriptionHandler.Sale sale) {
        if (sale == null) {
            log.warn("Venta de PayPal sin id o con importe no válido para la suscripción {}", s.id());
            subscriptions.reconcile(s);
            return "invalid sale";
        }
        boolean inserted = payments.insertIfAbsent(new PaymentStore.Payment(UUID.randomUUID(), s.tenantId(), s.id(), "PLATFORM_PLAN", sale.amountCents(),
                sale.saleId(), "COMPLETED", sale.paidAt(), null));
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
     * Reembolso o reversión: el pago pasa a REFUNDED; el derecho no se toca (decisión humana). Un pago de membresía además se ofrece a
     * los manejadores dentro de la MISMA transacción (asiento negativo del libro mayor, R10): o entran los dos o ninguno, y un
     * reintento de PayPal vuelve a ofrecerlo (los manejadores son idempotentes). Si el libro ya tiene el asiento de ese tipo, es un
     * segundo reembolso parcial (no se puede registrar y queda la nota en el evento, P2) o el reenvío de un reembolso ya procesado con
     * otro id de evento (sin nota). La comprobación va DENTRO de la transacción y tras bloquear la fila del pago (P3): dos reembolsos
     * parciales simultáneos no pasan los dos y el segundo deja su nota. Un manejador que rehúsa (p. ej. instituciones que no casan)
     * devuelve la nota que se guarda.
     */
    private String saleReversed(String eventId, String type, JsonNode resource) {
        String saleId = resource.path("sale_id").asString(resource.path("id").asString(null));
        if (saleId == null || saleId.isBlank()) return "unknown payment";
        Optional<PaymentStore.Payment> found = payments.bySaleId(saleId);
        if (found.isEmpty()) return "unknown payment";
        PaymentStore.Payment p = found.get();
        if (!"MEMBERSHIP".equals(p.kind())) {
            payments.markRefunded(p.id());
            return null;
        }
        String kind = type.endsWith("REVERSED") ? "REVERSAL" : "REFUND";
        long amount = refundedCents(resource, p.amountCents());
        String resourceId = resource.path("id").asString(null);
        return tx.execute(st -> {
            payments.lockForUpdate(p.id());
            if (payments.hasLedgerEntry(p.id(), kind)) return events.processedElsewhere(eventId, type, resourceId) ? null : EXTRA_PARTIAL_REFUND;
            payments.markRefunded(p.id());
            String note = null;
            for (PayPalSubscriptionHandler h : handlers.orderedStream().toList()) {
                String n = h.onPaymentReversed(new PayPalSubscriptionHandler.Reversal(p.id(), p.tenantId(), kind, amount));
                if (note == null) note = n;
            }
            return note;
        });
    }

    /** Importe reembolsado ({@code amount.total} del reembolso) limitado al del pago; si falta o no es válido, el pago entero. */
    static long refundedCents(JsonNode resource, int paymentCents) {
        try {
            long cents = new BigDecimal(resource.path("amount").path("total").asString("")).abs().movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
            return cents > 0 && cents <= paymentCents ? cents : paymentCents;
        } catch (NumberFormatException | ArithmeticException e) {
            return paymentCents;
        }
    }
}
