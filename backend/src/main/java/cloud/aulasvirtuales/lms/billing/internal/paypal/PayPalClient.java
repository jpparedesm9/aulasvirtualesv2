package cloud.aulasvirtuales.lms.billing.internal.paypal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * PayPal REST (Subscriptions v1, Notifications v1) con {@link HttpClient}, como los demás proveedores. Token OAuth cacheado hasta
 * 60 s antes de caducar y ligado a las credenciales (cambiarlas lo invalida). Nunca se registran credenciales, tokens ni cuerpos.
 */
@Component
public class PayPalClient {

    private static final Logger log = LoggerFactory.getLogger(PayPalClient.class);
    public static final List<String> WEBHOOK_EVENTS = List.of("BILLING.SUBSCRIPTION.ACTIVATED", "BILLING.SUBSCRIPTION.UPDATED",
            "BILLING.SUBSCRIPTION.RE-ACTIVATED", "BILLING.SUBSCRIPTION.CANCELLED", "BILLING.SUBSCRIPTION.SUSPENDED", "BILLING.SUBSCRIPTION.EXPIRED",
            "BILLING.SUBSCRIPTION.PAYMENT.FAILED", "PAYMENT.SALE.COMPLETED", "PAYMENT.SALE.REFUNDED", "PAYMENT.SALE.REVERSED");

    public record Subscription(String id, String status, String approveUrl, Instant startTime, Instant nextBillingTime, String planId) { }
    public record Webhook(String id, String url) { }
    private record Token(String value, Instant expiresAt, int credentialsHash) { }

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper mapper;
    private final PayPalConfigProvider config;
    private final BillingProperties props;
    private final AtomicReference<Token> token = new AtomicReference<>();

    public PayPalClient(ObjectMapper mapper, PayPalConfigProvider config, BillingProperties props) {
        this.mapper = mapper;
        this.config = config;
        this.props = props;
    }

    public String token(PayPalConfig c) {
        if (!c.configured()) throw new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED);
        int hash = Objects.hash(c.clientId(), c.clientSecret(), c.mode(), config.apiBaseUrl(c));
        Token t = token.get();
        if (t != null && t.credentialsHash() == hash && Instant.now().isBefore(t.expiresAt())) return t.value();
        String basic = Base64.getEncoder().encodeToString((c.clientId() + ":" + c.clientSecret()).getBytes(StandardCharsets.UTF_8));
        HttpRequest req = HttpRequest.newBuilder(URI.create(config.apiBaseUrl(c) + "/v1/oauth2/token")).timeout(props.paypal().timeout())
                .header("Authorization", "Basic " + basic).header("Content-Type", "application/x-www-form-urlencoded").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials")).build();
        JsonNode n = send(req, "token");
        long ttl = Math.max(60, n.path("expires_in").asLong(300) - 60);
        Token fresh = new Token(n.path("access_token").asString(), Instant.now().plusSeconds(ttl), hash);
        token.set(fresh);
        return fresh.value();
    }

    public String createProduct(PayPalConfig c, String name) {
        ObjectNode body = mapper.createObjectNode().put("name", name).put("type", "SERVICE").put("category", "EDUCATIONAL_AND_TEXTBOOKS");
        return call(c, "POST", "/v1/catalogs/products", body, "createProduct").path("id").asString();
    }

    /** interval: MONTH o YEAR. Precio en centavos USD. Reintento de cobro: PayPal suspende tras 2 fallos. */
    public String createPlan(PayPalConfig c, String productId, String name, int priceCents, String interval) {
        String price = String.format(java.util.Locale.ROOT, "%d.%02d", priceCents / 100, priceCents % 100);
        ObjectNode body = mapper.createObjectNode().put("product_id", productId).put("name", name).put("status", "ACTIVE");
        ObjectNode cycle = body.putArray("billing_cycles").addObject();
        cycle.putObject("frequency").put("interval_unit", interval).put("interval_count", 1);
        cycle.put("tenure_type", "REGULAR").put("sequence", 1).put("total_cycles", 0);
        cycle.putObject("pricing_scheme").putObject("fixed_price").put("value", price).put("currency_code", "USD");
        body.putObject("payment_preferences").put("auto_bill_outstanding", true).put("setup_fee_failure_action", "CONTINUE").put("payment_failure_threshold", 2);
        return call(c, "POST", "/v1/billing/plans", body, "createPlan").path("id").asString();
    }

    public Subscription createSubscription(PayPalConfig c, String planId, String customId, Instant startTime, String returnUrl, String cancelUrl) {
        ObjectNode body = mapper.createObjectNode().put("plan_id", planId).put("custom_id", customId);
        if (startTime != null && startTime.isAfter(Instant.now().plusSeconds(60))) body.put("start_time", startTime.toString());
        body.putObject("application_context").put("brand_name", "Aulas Virtuales").put("user_action", "SUBSCRIBE_NOW")
                .put("return_url", returnUrl).put("cancel_url", cancelUrl);
        return subscription(call(c, "POST", "/v1/billing/subscriptions", body, "createSubscription"));
    }

    public Subscription getSubscription(PayPalConfig c, String id) {
        return subscription(call(c, "GET", "/v1/billing/subscriptions/" + id, null, "getSubscription"));
    }

    public void cancelSubscription(PayPalConfig c, String id, String reason) {
        call(c, "POST", "/v1/billing/subscriptions/" + id + "/cancel", mapper.createObjectNode().put("reason", reason), "cancelSubscription");
    }

    /** Verificación por la API de PayPal con el cuerpo tal cual llegó (bytes, sin reserializar). Cualquier fallo ⇒ false. */
    public boolean verifyWebhookSignature(PayPalConfig c, Map<String, String> headers, byte[] rawBody) {
        if (!c.configured() || !c.webhookConfigured()) return false;
        String[] required = {"PAYPAL-AUTH-ALGO", "PAYPAL-CERT-URL", "PAYPAL-TRANSMISSION-ID", "PAYPAL-TRANSMISSION-SIG", "PAYPAL-TRANSMISSION-TIME"};
        for (String h : required) if (headers.get(h) == null || headers.get(h).isBlank()) return false;
        String json = "{\"auth_algo\":" + q(headers.get("PAYPAL-AUTH-ALGO")) + ",\"cert_url\":" + q(headers.get("PAYPAL-CERT-URL"))
                + ",\"transmission_id\":" + q(headers.get("PAYPAL-TRANSMISSION-ID")) + ",\"transmission_sig\":" + q(headers.get("PAYPAL-TRANSMISSION-SIG"))
                + ",\"transmission_time\":" + q(headers.get("PAYPAL-TRANSMISSION-TIME")) + ",\"webhook_id\":" + q(c.webhookId())
                + ",\"webhook_event\":" + new String(rawBody, StandardCharsets.UTF_8) + "}";
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(config.apiBaseUrl(c) + "/v1/notifications/verify-webhook-signature")).timeout(props.paypal().timeout())
                    .header("Authorization", "Bearer " + token(c)).header("Content-Type", "application/json").header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
            return "SUCCESS".equals(send(req, "verifyWebhookSignature").path("verification_status").asString());
        } catch (DomainException e) {
            return false;
        }
    }

    public String createWebhook(PayPalConfig c, String url, List<String> eventTypes) {
        ObjectNode body = mapper.createObjectNode().put("url", url);
        var types = body.putArray("event_types");
        eventTypes.forEach(t -> types.addObject().put("name", t));
        return call(c, "POST", "/v1/notifications/webhooks", body, "createWebhook").path("id").asString();
    }

    public List<Webhook> listWebhooks(PayPalConfig c) {
        List<Webhook> out = new ArrayList<>();
        for (JsonNode w : call(c, "GET", "/v1/notifications/webhooks", null, "listWebhooks").path("webhooks")) {
            out.add(new Webhook(w.path("id").asString(), w.path("url").asString()));
        }
        return out;
    }

    private Subscription subscription(JsonNode n) {
        String approve = null;
        for (JsonNode l : n.path("links")) if ("approve".equals(l.path("rel").asString())) approve = l.path("href").asString();
        return new Subscription(n.path("id").asString(), n.path("status").asString(), approve, instant(n.path("start_time")),
                instant(n.path("billing_info").path("next_billing_time")), n.path("plan_id").asString(null));
    }

    private static Instant instant(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) return null;
        try {
            return Instant.parse(n.asString());
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    private JsonNode call(PayPalConfig c, String method, String path, JsonNode body, String op) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(config.apiBaseUrl(c) + path)).timeout(props.paypal().timeout())
                .header("Authorization", "Bearer " + token(c)).header("Accept", "application/json");
        if (body == null) b.method(method, HttpRequest.BodyPublishers.noBody());
        else b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8));
        return send(b.build(), op);
    }

    private JsonNode send(HttpRequest req, String op) {
        HttpResponse<byte[]> r;
        try {
            r = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            log.warn("PayPal {}: sin respuesta ({})", op, e.getClass().getSimpleName());
            throw new DomainException(ErrorCode.PAYPAL_ERROR);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DomainException(ErrorCode.PAYPAL_ERROR);
        }
        if (r.statusCode() / 100 != 2) {
            log.warn("PayPal {}: HTTP {}", op, r.statusCode());   // sin cuerpo: puede llevar datos del comprador
            throw new DomainException(ErrorCode.PAYPAL_ERROR).withProperty("op", op).withProperty("status", r.statusCode());
        }
        if (r.body().length == 0) return mapper.createObjectNode();
        return mapper.readTree(r.body());
    }

    private static String q(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                default -> {
                    if (ch < 0x20) sb.append(String.format("\\u%04x", (int) ch));
                    else sb.append(ch);
                }
            }
        }
        return sb.append('"').toString();
    }
}
