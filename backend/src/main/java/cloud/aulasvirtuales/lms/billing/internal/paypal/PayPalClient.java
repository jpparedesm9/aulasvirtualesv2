package cloud.aulasvirtuales.lms.billing.internal.paypal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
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
            "BILLING.SUBSCRIPTION.PAYMENT.FAILED", "PAYMENT.SALE.COMPLETED", "PAYMENT.SALE.REFUNDED", "PAYMENT.SALE.REVERSED",
            "CHECKOUT.ORDER.APPROVED", "PAYMENT.CAPTURE.COMPLETED");

    public record Subscription(String id, String status, String approveUrl, Instant startTime, Instant nextBillingTime, String planId) { }
    /** Pedido de pago único (Orders v2): {@code captureId} solo tras capturar; {@code customId} es lo que se envió al crearlo. */
    public record Order(String id, String status, String approveUrl, String captureId, String customId, Integer amountCents) { }
    /** Reembolso de una venta: id del reembolso, estado de PayPal ({@code completed}, {@code pending}...) e importe en centavos USD. */
    public record Refund(String id, String state, int amountCents) { }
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
        String accessToken = n.path("access_token").asString("");
        if (accessToken.isBlank()) {
            log.warn("PayPal token: respuesta sin access_token");
            throw new DomainException(ErrorCode.PAYPAL_ERROR);
        }
        long ttl = Math.max(60, n.path("expires_in").asLong(300) - 60);
        Token fresh = new Token(accessToken, Instant.now().plusSeconds(ttl), hash);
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

    /** Pedido de pago único (paquetes, ADR-0101): {@code intent=CAPTURE}, un solo importe en USD, aprobación en PayPal y captura al volver. */
    public Order createOrder(PayPalConfig c, int amountCents, String description, String customId, String returnUrl, String cancelUrl) {
        String amount = String.format(java.util.Locale.ROOT, "%d.%02d", amountCents / 100, amountCents % 100);
        ObjectNode body = mapper.createObjectNode().put("intent", "CAPTURE");
        ObjectNode unit = body.putArray("purchase_units").addObject().put("description", description).put("custom_id", customId);
        unit.putObject("amount").put("currency_code", "USD").put("value", amount);
        body.putObject("application_context").put("brand_name", "Aulas Virtuales").put("user_action", "PAY_NOW").put("shipping_preference", "NO_SHIPPING")
                .put("return_url", returnUrl).put("cancel_url", cancelUrl);
        return order(call(c, "POST", "/v2/checkout/orders", body, "createOrder"));
    }

    public Order getOrder(PayPalConfig c, String id) { return order(call(c, "GET", "/v2/checkout/orders/" + id, null, "getOrder")); }

    /** Captura un pedido aprobado. PayPal responde 422 {@code ORDER_ALREADY_CAPTURED} si ya se capturó: el llamador relee el pedido. */
    public Order captureOrder(PayPalConfig c, String id) {
        return order(call(c, "POST", "/v2/checkout/orders/" + id + "/capture", mapper.createObjectNode(), "captureOrder"));
    }

    private Order order(JsonNode n) {
        String approve = null;
        for (JsonNode l : n.path("links")) if ("approve".equals(l.path("rel").asString()) || "payer-action".equals(l.path("rel").asString())) approve = l.path("href").asString();
        JsonNode unit = n.path("purchase_units").path(0);
        String captureId = null;
        JsonNode capture = unit.path("payments").path("captures").path(0);
        if (!capture.isMissingNode() && "COMPLETED".equals(capture.path("status").asString(""))) captureId = capture.path("id").asString(null);
        Integer cents = null;
        String value = unit.path("amount").path("value").asString(null);
        if (value != null) {
            try { cents = new java.math.BigDecimal(value).movePointRight(2).intValueExact(); } catch (NumberFormatException | ArithmeticException ignored) { /* sin importe legible */ }
        }
        return new Order(n.path("id").asString(), n.path("status").asString(), approve, captureId, unit.path("custom_id").asString(null), cents);
    }

    public Subscription getSubscription(PayPalConfig c, String id) {
        return subscription(call(c, "GET", "/v1/billing/subscriptions/" + id, null, "getSubscription"));
    }

    /**
     * Transacción de una suscripción ({@code GET /v1/billing/subscriptions/{id}/transactions}). {@code id} es el id de la venta v1 (el
     * mismo que {@code resource.id} de {@code PAYMENT.SALE.COMPLETED}; pendiente de comprobar en sandbox). Importes en centavos USD, nulos
     * si faltan o no son legibles; {@code currency} es la de {@code gross_amount} (vacía si falta); {@code time} nulo si no es legible
     * (se acepta con o sin fracción de segundo y con desfase {@code Z}, {@code +00:00} o {@code +0000}).
     */
    public record Transaction(String id, String status, Integer grossCents, Integer feeCents, String currency, Instant time) { }

    private static final java.time.format.DateTimeFormatter PAYPAL_TIME = new java.time.format.DateTimeFormatterBuilder()
            .append(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME)
            .optionalStart().appendOffset("+HH:MM", "Z").optionalEnd()
            .optionalStart().appendOffset("+HHMM", "Z").optionalEnd()
            .toFormatter(java.util.Locale.ROOT);

    /** Transacciones de la suscripción con hora en {@code [from, to]} (PayPal exige las dos fechas). */
    public List<Transaction> listTransactions(PayPalConfig c, String subscriptionId, Instant from, Instant to) {
        String path = "/v1/billing/subscriptions/" + subscriptionId + "/transactions?start_time="
                + java.net.URLEncoder.encode(from.toString(), StandardCharsets.UTF_8) + "&end_time=" + java.net.URLEncoder.encode(to.toString(), StandardCharsets.UTF_8);
        List<Transaction> out = new ArrayList<>();
        for (JsonNode t : call(c, "GET", path, null, "listTransactions").path("transactions")) {
            JsonNode amounts = t.path("amount_with_breakdown");
            out.add(new Transaction(t.path("id").asString(""), t.path("status").asString(""), cents(amounts.path("gross_amount").path("value")),
                    cents(amounts.path("fee_amount").path("value")), amounts.path("gross_amount").path("currency_code").asString(""), paypalTime(t.path("time"))));
        }
        return out;
    }

    /** Hora de PayPal con o sin fracción y con cualquiera de sus formas de desfase; {@code null} si falta o no es legible. */
    public static Instant paypalTime(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) return null;
        try {
            return java.time.OffsetDateTime.parse(n.asString(), PAYPAL_TIME).toInstant();
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    /** Centavos de un importe decimal no negativo, o {@code null} si falta o no es válido. */
    private static Integer cents(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()) return null;
        try {
            java.math.BigDecimal v = new java.math.BigDecimal(value.asString());
            return v.signum() < 0 ? null : v.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).intValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    /**
     * Estado de una venta v1 ({@code GET /v1/payments/sale/{sale_id}}): {@code completed}, {@code partially_refunded}, {@code refunded},
     * {@code pending} o {@code denied}, en minúsculas (vacío si falta). No dice cuánto se reembolsó. La misma familia de rutas que
     * {@link #refundSale}: <a href="https://developer.paypal.com/api/deprecated/payments/v1/sale-get">Show sale details</a>.
     */
    public String saleState(PayPalConfig c, String saleId) {
        return call(c, "GET", "/v1/payments/sale/" + saleId, null, "saleState").path("state").asString("").toLowerCase(java.util.Locale.ROOT);
    }

    public void cancelSubscription(PayPalConfig c, String id, String reason) {
        call(c, "POST", "/v1/billing/subscriptions/" + id + "/cancel", mapper.createObjectNode().put("reason", reason), "cancelSubscription");
    }

    /**
     * Reembolso TOTAL de una venta de suscripción (el id que llega en {@code PAYMENT.SALE.COMPLETED} es una venta v1, no una captura
     * v2). {@code POST /v1/payments/sale/{sale_id}/refund} sin objeto {@code amount} (cuerpo {@code {}}) reembolsa todo; la cabecera
     * {@code PayPal-Request-Id} (hasta 78 caracteres, PayPal guarda la clave 30 días) hace idempotente el reintento: la misma clave
     * devuelve el mismo reembolso. Respuesta: {@code id}, {@code state} y {@code amount.total} en dólares. Un 4xx/5xx lanza
     * {@code PAYPAL_ERROR} con {@code status}. Verificado contra la referencia vigente (la ruta {@code /v1/payments} figura como
     * obsoleta, pero es la que corresponde a las ventas de Subscriptions v1):
     * <a href="https://developer.paypal.com/api/deprecated/payments/v1/sale-refund">Refund sale</a>.
     */
    public Refund refundSale(PayPalConfig c, String saleId, String requestId) {
        JsonNode n = call(c, "POST", "/v1/payments/sale/" + saleId + "/refund", mapper.createObjectNode(), "refundSale",
                Map.of("PayPal-Request-Id", requestId));
        String total = n.path("amount").path("total").asString(null);
        int cents;
        try {
            cents = new java.math.BigDecimal(total).movePointRight(2).intValueExact();
        } catch (NumberFormatException | ArithmeticException | NullPointerException e) {
            log.warn("PayPal refundSale: respuesta sin importe legible");
            throw new DomainException(ErrorCode.PAYPAL_ERROR);
        }
        return new Refund(n.path("id").asString(), n.path("state").asString(), cents);
    }

    /**
     * Verificación por la API de PayPal. El cuerpo se valida de forma estricta (un único objeto JSON, sin tokens sobrantes ni claves
     * duplicadas) y, una vez validado, se inserta en el sobre con su texto ORIGINAL: PayPal calcula un CRC sobre el cuerpo tal cual lo
     * envió, y reserializar el árbol cambia números ({@code 1.10} → {@code 1.1}, {@code 1E2} → {@code 100.0}). Insertar ese texto es
     * seguro porque lo validado es exactamente un objeto JSON completo: no puede cerrar el objeto ni añadir o pisar campos del sobre
     * (p. ej. {@code webhook_id}). Los demás campos del sobre se serializan con el escritor JSON. Cualquier fallo ⇒ false.
     */
    public boolean verifyWebhookSignature(PayPalConfig c, Map<String, String> headers, byte[] rawBody) {
        try {
            if (!c.configured() || !c.webhookConfigured()) return false;
            String[] required = {"PAYPAL-AUTH-ALGO", "PAYPAL-CERT-URL", "PAYPAL-TRANSMISSION-ID", "PAYPAL-TRANSMISSION-SIG", "PAYPAL-TRANSMISSION-TIME"};
            for (String h : required) if (headers.get(h) == null || headers.get(h).isBlank()) return false;
            if (strictObject(rawBody) == null) return false;
            String text = new String(rawBody, StandardCharsets.UTF_8);
            String event = text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1);   // sin espacios ni BOM alrededor; es el objeto entero
            ObjectNode envelope = mapper.createObjectNode();
            envelope.put("auth_algo", headers.get("PAYPAL-AUTH-ALGO"));
            envelope.put("cert_url", headers.get("PAYPAL-CERT-URL"));
            envelope.put("transmission_id", headers.get("PAYPAL-TRANSMISSION-ID"));
            envelope.put("transmission_sig", headers.get("PAYPAL-TRANSMISSION-SIG"));
            envelope.put("transmission_time", headers.get("PAYPAL-TRANSMISSION-TIME"));
            envelope.put("webhook_id", c.webhookId());
            String head = mapper.writeValueAsString(envelope);   // {"auth_algo":"...",...,"webhook_id":"..."}
            String json = head.substring(0, head.length() - 1) + ",\"webhook_event\":" + event + "}";
            HttpRequest req = HttpRequest.newBuilder(URI.create(config.apiBaseUrl(c) + "/v1/notifications/verify-webhook-signature")).timeout(props.paypal().timeout())
                    .header("Authorization", "Bearer " + token(c)).header("Content-Type", "application/json").header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
            return "SUCCESS".equals(send(req, "verifyWebhookSignature").path("verification_status").asString());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** El cuerpo debe ser exactamente un objeto JSON: sin tokens detrás, sin claves repetidas y sin ser vacío, array ni escalar. */
    private JsonNode strictObject(byte[] raw) {
        if (raw == null || raw.length == 0) return null;
        JsonNode n = mapper.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION).readTree(raw);
        return n != null && n.isObject() ? n : null;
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
        return call(c, method, path, body, op, Map.of());
    }

    private JsonNode call(PayPalConfig c, String method, String path, JsonNode body, String op, Map<String, String> headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(config.apiBaseUrl(c) + path)).timeout(props.paypal().timeout())
                .header("Authorization", "Bearer " + token(c)).header("Accept", "application/json");
        headers.forEach(b::header);
        if (body == null) b.method(method, HttpRequest.BodyPublishers.noBody());
        else b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8));
        return send(b.build(), op);
    }

    /**
     * El {@code timeout} de {@link HttpRequest} solo cubre hasta las cabeceras: un cuerpo que no termina colgaría la hebra (y el candado
     * del repaso). Por eso la llamada entera tiene el mismo plazo y, si se pasa, se cancela el intercambio.
     */
    private JsonNode send(HttpRequest req, String op) {
        HttpResponse<byte[]> r;
        CompletableFuture<HttpResponse<byte[]>> call = http.sendAsync(req, HttpResponse.BodyHandlers.ofByteArray());
        try {
            r = call.get(props.paypal().timeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            call.cancel(true);
            log.warn("PayPal {}: sin respuesta completa en {}", op, props.paypal().timeout());
            throw new DomainException(ErrorCode.PAYPAL_ERROR);
        } catch (ExecutionException e) {
            log.warn("PayPal {}: sin respuesta ({})", op, (e.getCause() == null ? e : e.getCause()).getClass().getSimpleName());
            throw new DomainException(ErrorCode.PAYPAL_ERROR);
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            throw new DomainException(ErrorCode.PAYPAL_ERROR);
        }
        if (r.statusCode() / 100 != 2) {
            log.warn("PayPal {}: HTTP {}", op, r.statusCode());   // sin cuerpo: puede llevar datos del comprador
            throw new DomainException(ErrorCode.PAYPAL_ERROR).withProperty("op", op).withProperty("status", r.statusCode());
        }
        if (r.body().length == 0) return mapper.createObjectNode();
        try {
            return mapper.readTree(r.body());
        } catch (JacksonException e) {
            log.warn("PayPal {}: respuesta 2xx que no es JSON", op);   // p. ej. HTML de un proxy o cuerpo truncado
            throw new DomainException(ErrorCode.PAYPAL_ERROR);
        }
    }
}
