package cloud.aulasvirtuales.lms.billing.internal;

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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Webhook de PayPal (spec §7): verifica, deduplica por id y despacha. Devuelve el código HTTP a responder. No es transaccional: el
 * procesamiento es leer, llamar a PayPal ({@code reconcile}) y escribir en transacciones cortas, y nunca sostiene una conexión
 * mientras espera a PayPal. Nunca registra el cuerpo ni las cabeceras.
 */
@Service
public class PayPalWebhookService {

    private static final Logger log = LoggerFactory.getLogger(PayPalWebhookService.class);
    /** Tope del cuerpo en bytes (spec §7); el controlador lee a lo sumo uno más para saber si se pasó. */
    public static final int MAX_BODY = 64 * 1024;
    static final String UNKNOWN_SUBSCRIPTION = "unknown subscription";

    private final PayPalClient paypal;
    private final PayPalConfigProvider config;
    private final PayPalEventStore events;
    private final SubscriptionStore subs;
    private final SubscriptionService subscriptions;
    private final PaymentStore payments;
    private final BillingNotifier notifier;
    private final ObjectMapper mapper;

    PayPalWebhookService(PayPalClient paypal, PayPalConfigProvider config, PayPalEventStore events, SubscriptionStore subs, SubscriptionService subscriptions,
                         PaymentStore payments, BillingNotifier notifier, ObjectMapper mapper) {
        this.paypal = paypal;
        this.config = config;
        this.events = events;
        this.subs = subs;
        this.subscriptions = subscriptions;
        this.payments = payments;
        this.notifier = notifier;
        this.mapper = mapper;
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
            events.markDone(id, process(type, resource));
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
    private String process(String type, JsonNode resource) {
        return switch (type) {
            case "BILLING.SUBSCRIPTION.ACTIVATED", "BILLING.SUBSCRIPTION.UPDATED", "BILLING.SUBSCRIPTION.RE-ACTIVATED",
                 "BILLING.SUBSCRIPTION.CANCELLED", "BILLING.SUBSCRIPTION.EXPIRED" ->
                    withSub(resource.path("id").asString(null), s -> { subscriptions.reconcile(s); return null; });
            case "BILLING.SUBSCRIPTION.PAYMENT.FAILED", "BILLING.SUBSCRIPTION.SUSPENDED" ->
                    withSub(resource.path("id").asString(null), s -> { subscriptions.markPastDue(s); return null; });
            case "PAYMENT.SALE.COMPLETED" -> withSub(resource.path("billing_agreement_id").asString(null), s -> saleCompleted(s, resource));
            case "PAYMENT.SALE.REFUNDED", "PAYMENT.SALE.REVERSED" -> saleReversed(resource);
            default -> null;   // otros tipos: se guardan y se marcan procesados sin acción
        };
    }

    private String withSub(String paypalId, java.util.function.Function<Sub, String> action) {
        Optional<Sub> s = paypalId == null || paypalId.isBlank() ? Optional.empty() : subs.byPayPalId(paypalId);
        if (s.isEmpty()) return UNKNOWN_SUBSCRIPTION;
        return action.apply(s.get());
    }

    /**
     * Registra el pago (el sale id es único: un reintento no lo duplica), concilia (extiende el periodo; un PAST_DUE vuelve a ACTIVE) y
     * avisa solo la primera vez. Si PayPal no responde en la conciliación, el pago y el aviso ya están y se relanza el fallo: PayPal
     * reintenta y la conciliación se completa.
     */
    private String saleCompleted(Sub s, JsonNode resource) {
        String saleId = resource.path("id").asString("");
        BigDecimal total;
        try {
            total = new BigDecimal(resource.path("amount").path("total").asString(""));
        } catch (NumberFormatException e) {
            total = null;
        }
        if (saleId.isBlank() || total == null || total.signum() < 0) {
            log.warn("Venta de PayPal sin id o con importe no válido para la suscripción {}", s.id());
            subscriptions.reconcile(s);
            return "invalid sale";
        }
        int cents = total.movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
        Instant paidAt;
        try {
            paidAt = Instant.parse(resource.path("create_time").asString(""));
        } catch (DateTimeParseException e) {
            paidAt = Instant.now();
        }
        boolean inserted = payments.insertIfAbsent(new PaymentStore.Payment(UUID.randomUUID(), s.tenantId(), s.id(), "PLATFORM_PLAN", cents,
                saleId, "COMPLETED", paidAt, null));
        RuntimeException failure = null;
        try {
            subscriptions.reconcile(s);
        } catch (RuntimeException e) {
            failure = e;
        }
        if (inserted) notifier.paymentReceived(s, cents);
        if (failure != null) throw failure;
        return null;
    }

    /** Reembolso o reversión: el pago pasa a REFUNDED; el derecho no se toca (decisión humana en el portal). */
    private String saleReversed(JsonNode resource) {
        String saleId = resource.path("sale_id").asString(resource.path("id").asString(null));
        if (saleId == null || saleId.isBlank()) return "unknown payment";
        Optional<PaymentStore.Payment> p = payments.bySaleId(saleId);
        if (p.isEmpty()) return "unknown payment";
        payments.markRefunded(p.get().id());
        return null;
    }
}
