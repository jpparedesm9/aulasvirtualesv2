package cloud.aulasvirtuales.lms.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PayPal REST simulado (oauth, productos, planes, suscripciones, verificación de webhooks y registro de webhooks). El estado es
 * global a la JVM: llamar a {@link #reset()} en cada {@code @BeforeEach}. La firma de webhook es válida salvo que
 * {@code transmission_sig} sea "invalid" o {@code webhook_id} no sea {@link #WEBHOOK_ID}; un sobre incompleto, un
 * {@code webhook_event} que no sea objeto o claves repetidas ⇒ 400. {@link #respondWith} fuerza una respuesta 200 cruda. Las suscripciones nacen APPROVAL_PENDING; {@link #activate} simula la aprobación.
 * Como PayPal real, cancelar solo vale para una suscripción ACTIVE o SUSPENDED: cualquier otra (APPROVAL_PENDING, ya CANCELLED…) ⇒ 422
 * {@code SUBSCRIPTION_STATUS_INVALID}.
 */
public final class FakePayPal {
    public static final String CLIENT_ID = "test-paypal-client-id-000000";
    public static final String CLIENT_SECRET = "test-paypal-client-secret-0000";
    public static final String WEBHOOK_ID = "WHTEST00001";

    public record FakeSub(String id, String planId, String customId, String status, Instant startTime, Instant nextBillingTime) {
        FakeSub with(String status, Instant next) { return new FakeSub(id, planId, customId, status, startTime, next); }
    }
    public record Request(String method, String path) { }
    /** Pedido de Orders v2: CREATED → APPROVED (la persona aprueba) → COMPLETED (capturado). */
    public record FakeOrder(String id, String status, String customId, String amount) {
        FakeOrder with(String status) { return new FakeOrder(id, status, customId, amount); }
    }

    private static final FakePayPal INSTANCE = new FakePayPal();
    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private final Map<String, FakeSub> subs = new ConcurrentHashMap<>();
    private final Map<String, JsonNode> plans = new ConcurrentHashMap<>();
    private final Map<String, FakeOrder> orders = new ConcurrentHashMap<>();
    private final Map<String, String> webhooks = new ConcurrentHashMap<>();   // id -> url
    private final Map<String, String> sales = new ConcurrentHashMap<>();   // saleId -> total en dólares («20.00»)
    private final Map<String, String> refundsByKey = new ConcurrentHashMap<>();   // PayPal-Request-Id -> id del reembolso
    private final Map<String, List<String>> refundIds = new ConcurrentHashMap<>();   // saleId -> reembolsos creados
    private final Map<String, List<String>> refundKeys = new ConcurrentHashMap<>();   // saleId -> PayPal-Request-Id recibidos
    private final Map<String, String> refundBodies = new ConcurrentHashMap<>();   // saleId -> último cuerpo recibido
    private final Map<String, List<String>> cancelReasons = new ConcurrentHashMap<>();   // suscripción -> motivos recibidos al cancelar (aceptados o no)
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger seq = new AtomicInteger();
    private volatile boolean failCancellation;   // POST .../cancel responde 422 aunque la suscripción sea ACTIVE o SUSPENDED
    private volatile boolean failRefund;   // POST .../sale/{id}/refund responde 422
    private volatile String refundState = "completed";
    private volatile boolean refundOutage;   // POST .../sale/{id}/refund responde 503
    private final Set<String> refusedRefunds = ConcurrentHashMap.newKeySet();   // ventas cuyo reembolso responde 400 TRANSACTION_REFUSED
    private final Set<String> refusedCancellations = ConcurrentHashMap.newKeySet();   // suscripciones cuya baja responde 422   // «state» del reembolso que devuelve PayPal
    private volatile boolean failPlanCreation;   // POST /v1/billing/plans responde 422
    private volatile boolean failSubscriptionReads;   // GET .../subscriptions/{id} responde 500
    private volatile String lastWebhookEvent;   // texto crudo (bytes UTF-8) del último webhook_event verificado
    private volatile String forcedBody;   // si no es nulo, toda petición responde 200 con este cuerpo (no JSON, vacío...)
    private volatile boolean omitNextBillingTime;   // activate() deja la suscripción sin billing_info.next_billing_time
    /** {@code time} es el texto tal cual lo mandaría PayPal (nulo = sin campo); {@code at} la hora para filtrar (nula = siempre dentro). */
    private record FakeTransaction(String id, String status, String total, String fee, String currency, String time, Instant at) { }
    private final Map<String, List<FakeTransaction>> transactions = new ConcurrentHashMap<>();   // suscripción -> cobros (GET .../transactions)
    private volatile boolean failTransactionReads;   // GET .../transactions responde 500
    private final Map<String, String> saleStates = new ConcurrentHashMap<>();   // saleId -> estado de GET /v1/payments/sale/{id}
    private volatile boolean failSaleReads;   // GET /v1/payments/sale/{id} responde 503

    private FakePayPal() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakePayPal get() { return INSTANCE; }
    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
    public void reset() { subs.clear(); plans.clear(); orders.clear(); sales.clear(); refundsByKey.clear(); refundIds.clear(); refundKeys.clear(); refundBodies.clear(); cancelReasons.clear(); webhooks.clear(); requests.clear(); seq.set(0); forcedBody = null; failPlanCreation = false; failCancellation = false; failRefund = false; refundState = "completed"; refundOutage = false;
        refusedRefunds.clear(); refusedCancellations.clear(); failSubscriptionReads = false; lastWebhookEvent = null; omitNextBillingTime = false;
        transactions.clear(); failTransactionReads = false; saleStates.clear(); failSaleReads = false; }
    /** Hasta el siguiente {@link #reset()} (o hasta {@code false}), {@link #activate} no informa {@code next_billing_time}. */
    public void omitNextBillingTime(boolean omit) { omitNextBillingTime = omit; }
    /** Hasta el siguiente {@link #reset()} (o hasta {@code false}), la creación de planes de facturación falla con 422. */
    public void failPlanCreation(boolean fail) { failPlanCreation = fail; }
    /** Hasta el siguiente {@link #reset()} (o hasta {@code false}), la cancelación de suscripciones falla con 422. */
    public void failCancellation(boolean fail) { failCancellation = fail; }
    /** Hasta el siguiente {@link #reset()} (o hasta {@code false}), reembolsar una venta falla con 422. */
    public void failRefund(boolean fail) { failRefund = fail; }
    /** Hasta el siguiente {@link #reset()}, los reembolsos responden 201 con este {@code state} (p. ej. «pending», «failed»). */
    public void refundState(String state) { refundState = state; }
    /** Hasta el siguiente {@link #reset()} (o hasta {@code false}), reembolsar responde 503 (PayPal caído). */
    public void refundOutage(boolean outage) { refundOutage = outage; }
    /** Hasta el siguiente {@link #reset()}, reembolsar esta venta responde 400 {@code TRANSACTION_REFUSED} (rechazo propio de la venta). */
    public void refuseRefund(String saleId) { refusedRefunds.add(saleId); }
    /** Hasta el siguiente {@link #reset()}, cancelar esta suscripción responde 422 aunque esté ACTIVE (rechazo propio de la fila). */
    public void refuseCancellation(String subscriptionId) { refusedCancellations.add(subscriptionId); }
    /** Deshace {@link #refuseCancellation}: cancelar esta suscripción vuelve a funcionar. */
    public void acceptCancellation(String subscriptionId) { refusedCancellations.remove(subscriptionId); }
    /** Suscripción ya aprobada (ACTIVE, próximo cobro en 30 días) sin pasar por su creación: para sembrar muchas de una vez. */
    public void seedActive(String id) {
        Instant now = Instant.now();
        subs.put(id, new FakeSub(id, "P-SEEDED", null, "ACTIVE", now, now.plus(30, ChronoUnit.DAYS)));
    }
    /** Declara una venta v1 con su total en dólares («20.00»); una venta no declarada se reembolsa por 20.00. */
    public void registerSale(String saleId, String total) { sales.put(saleId, total); }
    /**
     * PayPal cobró la suscripción (sin mandar el webhook): la venta sale en {@code GET .../transactions} con estado {@code COMPLETED},
     * importe bruto {@code total} («20.00»), tarifa {@code fee} (o sin ella si es nula) y hora {@code time}. También queda declarada.
     */
    public void charged(String subscriptionId, String saleId, String total, String fee, Instant time) {
        transactionsOf(subscriptionId, saleId, "COMPLETED", total, fee, time);
        registerSale(saleId, total);
    }
    /** Transacción con un estado cualquiera ({@code DECLINED}, {@code REFUNDED}...), para ver que la recuperación la ignora. */
    public void transactionsOf(String subscriptionId, String saleId, String status, String total, String fee, Instant time) {
        transactions.computeIfAbsent(subscriptionId, k -> new CopyOnWriteArrayList<>())
                .add(new FakeTransaction(saleId, status, total, fee, "USD", time.toString(), time));
    }
    /**
     * Transacción con moneda y texto de hora libres ({@code null} = sin campo {@code time}, p. ej. «2026-11-15T10:00:00+0000»): para ver
     * cómo se leen formas raras. Siempre cae dentro del intervalo pedido.
     */
    public void rawTransaction(String subscriptionId, String saleId, String status, String total, String currency, String timeText) {
        transactions.computeIfAbsent(subscriptionId, k -> new CopyOnWriteArrayList<>())
                .add(new FakeTransaction(saleId, status, total, null, currency, timeText, null));
    }
    /** Hasta el siguiente {@link #reset()} (o hasta {@code false}), listar transacciones responde 500. */
    public void failTransactionReads(boolean fail) { failTransactionReads = fail; }

    /** Estado que devuelve {@code GET /v1/payments/sale/{id}} (por defecto «refunded» si se le pidió un reembolso; si no, «completed»). */
    public void saleState(String saleId, String state) { saleStates.put(saleId, state); }

    public void failSaleReads(boolean fail) { failSaleReads = fail; }
    /** Ids de los reembolsos creados para la venta (uno por clave de idempotencia distinta). */
    public List<String> refundIds(String saleId) { return List.copyOf(refundIds.getOrDefault(saleId, List.of())); }
    /** Valores de {@code PayPal-Request-Id} recibidos para la venta, en orden de llegada (con repeticiones). */
    public List<String> refundRequestIds(String saleId) { return List.copyOf(refundKeys.getOrDefault(saleId, List.of())); }
    /** Último cuerpo JSON recibido al reembolsar la venta. */
    public String refundBody(String saleId) { return refundBodies.get(saleId); }
    /** Motivos ({@code reason}) recibidos al cancelar la suscripción, en orden de llegada, también los de las bajas que PayPal rechazó. */
    public List<String> cancelReasons(String subscriptionId) { return List.copyOf(cancelReasons.getOrDefault(subscriptionId, List.of())); }
    /** Hasta el siguiente {@link #reset()} (o hasta {@code false}), leer una suscripción responde 500. */
    public void failSubscriptionReads(boolean fail) { failSubscriptionReads = fail; }
    /** Texto exacto del {@code webhook_event} del último sobre de verificación recibido, tal como llegó en el cuerpo. */
    public String lastWebhookEventText() { return lastWebhookEvent; }
    /** Hasta el siguiente {@link #reset()}, toda petición responde 200 con este cuerpo tal cual (p. ej. HTML de un proxy). */
    public void respondWith(String rawBody) { forcedBody = rawBody; }
    public Optional<FakeSub> subscription(String id) { return Optional.ofNullable(subs.get(id)); }
    public int planCount() { return plans.size(); }

    /** Precio («15.00») con el que se creó el plan de facturación, o vacío si no existe. */
    public Optional<String> planPrice(String planId) {
        return Optional.ofNullable(plans.get(planId))
                .map(n -> n.path("billing_cycles").path(0).path("pricing_scheme").path("fixed_price").path("value").asString(null));
    }
    public long count(String method, String pathPrefix) {
        return requests.stream().filter(r -> r.method().equals(method) && r.path().startsWith(pathPrefix)).count();
    }

    /**
     * La persona aprobó en PayPal: ACTIVE. Como PayPal, con {@code start_time} futuro el próximo cobro es el propio inicio (el primer
     * cobro aún no ocurrió); si el inicio ya pasó, un mes después del momento. Con {@link #omitNextBillingTime} no se informa.
     */
    public void activate(String id) {
        subs.computeIfPresent(id, (k, s) -> s.with("ACTIVE", omitNextBillingTime ? null
                : s.startTime().isAfter(Instant.now()) ? s.startTime() : Instant.now().plus(30, ChronoUnit.DAYS)));
    }
    /** Llegó el inicio (futuro al crearla) de una suscripción aprobada: {@code start_time} pasa a {@code start} y PayPal cobra el siguiente un mes después. */
    public void started(String id, Instant start) {
        subs.computeIfPresent(id, (k, s) -> new FakeSub(s.id(), s.planId(), s.customId(), s.status(), start, start.plus(30, ChronoUnit.DAYS)));
    }
    public void suspend(String id) { subs.computeIfPresent(id, (k, s) -> s.with("SUSPENDED", s.nextBillingTime())); }
    /** La persona aprobó el pedido en PayPal (pendiente de captura). */
    public void approveOrder(String id) { orders.computeIfPresent(id, (k, o) -> o.with("APPROVED")); }
    public Optional<FakeOrder> order(String id) { return Optional.ofNullable(orders.get(id)); }
    public int orderCount() { return orders.size(); }
    private String orderJson(FakeOrder o) {
        String captures = "COMPLETED".equals(o.status()) ? ",\"payments\":{\"captures\":[{\"id\":\"CAP-" + o.id() + "\",\"status\":\"COMPLETED\"}]}" : "";
        String links = "CREATED".equals(o.status()) ? ",\"links\":[{\"rel\":\"approve\",\"href\":\"" + baseUrl() + "/checkoutnow?token=" + o.id() + "\"}]" : "";
        return "{\"id\":\"" + o.id() + "\",\"status\":\"" + o.status() + "\",\"purchase_units\":[{\"custom_id\":\"" + o.customId() + "\","
                + "\"amount\":{\"currency_code\":\"USD\",\"value\":\"" + o.amount() + "\"}" + captures + "}]" + links + "}";
    }
    public void cancel(String id) { subs.computeIfPresent(id, (k, s) -> s.with("CANCELLED", s.nextBillingTime())); }

    /** Cuerpo de un evento de webhook como lo manda PayPal. */
    public String webhookEvent(String eventId, String type, String resourceJson) {
        return "{\"id\":\"" + eventId + "\",\"event_type\":\"" + type + "\",\"create_time\":\"" + Instant.now() + "\",\"resource\":" + resourceJson + "}";
    }

    private void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();
        requests.add(new Request(method, path));
        byte[] body = ex.getRequestBody().readAllBytes();
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (forcedBody != null) {
            reply(ex, 200, forcedBody);
            return;
        }
        if (path.equals("/v1/oauth2/token")) {
            String expected = "Basic " + java.util.Base64.getEncoder().encodeToString((CLIENT_ID + ":" + CLIENT_SECRET).getBytes(StandardCharsets.UTF_8));
            if (!expected.equals(auth)) {
                reply(ex, 401, "{\"error\":\"invalid_client\"}");
                return;
            }
            reply(ex, 200, "{\"access_token\":\"fake-token\",\"token_type\":\"Bearer\",\"expires_in\":32400}");
            return;
        }
        if (!"Bearer fake-token".equals(auth)) {
            reply(ex, 401, "{\"name\":\"UNAUTHORIZED\"}");
            return;
        }
        JsonNode n;
        try {
            n = body.length == 0 ? json.createObjectNode() : json.readTree(body);   // claves repetidas ⇒ excepción
        } catch (RuntimeException e) {
            reply(ex, 400, "{\"name\":\"INVALID_REQUEST\"}");
            return;
        }
        switch (method + " " + path) {
            case "POST /v1/catalogs/products" -> reply(ex, 201, "{\"id\":\"PROD-" + seq.incrementAndGet() + "\"}");
            case "POST /v1/billing/plans" -> {
                if (failPlanCreation) {
                    reply(ex, 422, "{\"name\":\"UNPROCESSABLE_ENTITY\"}");
                    return;
                }
                String id = "P-" + seq.incrementAndGet();
                plans.put(id, n);
                reply(ex, 201, "{\"id\":\"" + id + "\",\"status\":\"ACTIVE\"}");
            }
            case "POST /v1/billing/subscriptions" -> {
                String id = "I-" + seq.incrementAndGet();
                Instant start = n.has("start_time") ? Instant.parse(n.get("start_time").asString()) : Instant.now();
                subs.put(id, new FakeSub(id, n.path("plan_id").asString(), n.path("custom_id").asString(), "APPROVAL_PENDING", start, null));
                reply(ex, 201, "{\"id\":\"" + id + "\",\"status\":\"APPROVAL_PENDING\",\"links\":[{\"rel\":\"approve\",\"href\":\"" + baseUrl() + "/approve/" + id + "\"}]}");
            }
            case "POST /v2/checkout/orders" -> {
                String id = "O-" + seq.incrementAndGet();
                JsonNode unit = n.path("purchase_units").path(0);
                FakeOrder o = new FakeOrder(id, "CREATED", unit.path("custom_id").asString(), unit.path("amount").path("value").asString());
                orders.put(id, o);
                reply(ex, 201, orderJson(o));
            }
            case "POST /v1/notifications/verify-webhook-signature" -> {
                // como PayPal: el sobre debe estar completo, webhook_event ser un objeto y webhook_id el de este webhook
                boolean complete = List.of("auth_algo", "cert_url", "transmission_id", "transmission_sig", "transmission_time", "webhook_id")
                        .stream().allMatch(k -> n.path(k).isString() && !n.path(k).asString().isBlank());
                if (!complete || !n.path("webhook_event").isObject()) {
                    reply(ex, 400, "{\"name\":\"INVALID_REQUEST\"}");
                    return;
                }
                lastWebhookEvent = rawWebhookEvent(body);
                boolean ok = WEBHOOK_ID.equals(n.path("webhook_id").asString()) && !"invalid".equals(n.path("transmission_sig").asString());
                reply(ex, 200, "{\"verification_status\":\"" + (ok ? "SUCCESS" : "FAILURE") + "\"}");
            }
            case "POST /v1/notifications/webhooks" -> {
                webhooks.put(WEBHOOK_ID, n.path("url").asString());
                reply(ex, 201, "{\"id\":\"" + WEBHOOK_ID + "\"}");
            }
            case "GET /v1/notifications/webhooks" -> {
                StringBuilder sb = new StringBuilder("{\"webhooks\":[");
                webhooks.forEach((id, url) -> sb.append("{\"id\":\"").append(id).append("\",\"url\":\"").append(url).append("\"},"));
                if (!webhooks.isEmpty()) sb.setLength(sb.length() - 1);
                reply(ex, 200, sb.append("]}").toString());
            }
            default -> {
                if (path.startsWith("/v2/checkout/orders/")) {
                    String[] parts = path.split("/");
                    FakeOrder o = orders.get(parts[4]);
                    if (o == null) {
                        reply(ex, 404, "{\"name\":\"RESOURCE_NOT_FOUND\"}");
                    } else if (method.equals("GET") && parts.length == 5) {
                        reply(ex, 200, orderJson(o));
                    } else if (method.equals("POST") && parts.length == 6 && parts[5].equals("capture")) {
                        if (!"APPROVED".equals(o.status())) {
                            reply(ex, 422, "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"" + ("COMPLETED".equals(o.status()) ? "ORDER_ALREADY_CAPTURED" : "ORDER_NOT_APPROVED") + "\"}]}");
                        } else {
                            FakeOrder done = o.with("COMPLETED");
                            orders.put(o.id(), done);
                            reply(ex, 201, orderJson(done));
                        }
                    } else {
                        reply(ex, 404, "{\"name\":\"NOT_FOUND\"}");
                    }
                } else if (method.equals("GET") && path.matches("/v1/billing/subscriptions/[^/]+/transactions")) {
                    listTransactions(ex, path.split("/")[4]);
                } else if (method.equals("GET") && path.startsWith("/v1/billing/subscriptions/")) {
                    if (failSubscriptionReads) {
                        reply(ex, 500, "{\"name\":\"INTERNAL_SERVER_ERROR\"}");
                        return;
                    }
                    FakeSub s = subs.get(path.substring("/v1/billing/subscriptions/".length()));
                    if (s == null) {
                        reply(ex, 404, "{\"name\":\"RESOURCE_NOT_FOUND\"}");
                        return;
                    }
                    reply(ex, 200, "{\"id\":\"" + s.id() + "\",\"status\":\"" + s.status() + "\",\"plan_id\":\"" + s.planId() + "\",\"start_time\":\"" + s.startTime() + "\""
                            + (s.nextBillingTime() == null ? "" : ",\"billing_info\":{\"next_billing_time\":\"" + s.nextBillingTime() + "\"}")
                            // como PayPal: mientras espera la aprobación, la suscripción sigue ofreciendo su enlace de aprobación
                            + ("APPROVAL_PENDING".equals(s.status()) ? ",\"links\":[{\"rel\":\"approve\",\"href\":\"" + baseUrl() + "/approve/" + s.id() + "\"}]" : "") + "}");
                } else if (method.equals("GET") && path.matches("/v1/payments/sale/[^/]+")) {
                    String saleId = path.split("/")[4];
                    if (failSaleReads) {
                        reply(ex, 503, "{\"name\":\"SERVICE_UNAVAILABLE\"}");
                        return;
                    }
                    String state = saleStates.getOrDefault(saleId, refundIds.getOrDefault(saleId, List.of()).isEmpty() ? "completed" : "refunded");
                    reply(ex, 200, "{\"id\":\"" + saleId + "\",\"state\":\"" + state + "\",\"amount\":{\"total\":\"" + sales.getOrDefault(saleId, "20.00") + "\",\"currency\":\"USD\"}}");
                } else if (method.equals("POST") && path.matches("/v1/payments/sale/[^/]+/refund")) {
                    refundSale(ex, path.split("/")[4], n);
                } else if (method.equals("POST") && path.matches("/v1/billing/subscriptions/[^/]+/cancel")) {
                    String id = path.split("/")[4];
                    FakeSub s = subs.get(id);
                    cancelReasons.computeIfAbsent(id, k -> new CopyOnWriteArrayList<>()).add(n.path("reason").asString(""));
                    if (s == null) {
                        reply(ex, 404, "{\"name\":\"RESOURCE_NOT_FOUND\"}");
                    } else if (failCancellation || refusedCancellations.contains(id) || !("ACTIVE".equals(s.status()) || "SUSPENDED".equals(s.status()))) {
                        reply(ex, 422, "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"SUBSCRIPTION_STATUS_INVALID\"}]}");
                    } else {
                        cancel(id);
                        reply(ex, 204, "");
                    }
                } else {
                    reply(ex, 404, "{\"name\":\"NOT_FOUND\"}");
                }
            }
        }
    }

    /**
     * Reembolso total como PayPal: la misma {@code PayPal-Request-Id} devuelve el mismo reembolso; otra clave sobre una venta ya
     * reembolsada ⇒ 400 {@code TRANSACTION_REFUSED}.
     */
    private void refundSale(HttpExchange ex, String saleId, JsonNode body) throws IOException {
        String key = ex.getRequestHeaders().getFirst("PayPal-Request-Id");
        refundKeys.computeIfAbsent(saleId, k -> new CopyOnWriteArrayList<>()).add(String.valueOf(key));
        refundBodies.put(saleId, body.toString());
        if (failRefund) {
            reply(ex, 422, "{\"name\":\"UNPROCESSABLE_ENTITY\"}");
            return;
        }
        if (refundOutage) {
            reply(ex, 503, "{\"name\":\"SERVICE_UNAVAILABLE\"}");
            return;
        }
        if (refusedRefunds.contains(saleId)) {
            reply(ex, 400, "{\"name\":\"TRANSACTION_REFUSED\"}");
            return;
        }
        String total = sales.getOrDefault(saleId, "20.00");
        synchronized (refundIds) {
            String id = key == null ? null : refundsByKey.get(key);
            if (id == null) {
                if (!refundIds.getOrDefault(saleId, List.of()).isEmpty()) {
                    reply(ex, 400, "{\"name\":\"TRANSACTION_REFUSED\"}");
                    return;
                }
                id = "REF-" + seq.incrementAndGet();
                if (key != null) refundsByKey.put(key, id);
                refundIds.computeIfAbsent(saleId, k -> new CopyOnWriteArrayList<>()).add(id);
            }
            reply(ex, 201, "{\"id\":\"" + id + "\",\"state\":\"" + refundState + "\",\"sale_id\":\"" + saleId + "\",\"amount\":{\"total\":\"" + total + "\",\"currency\":\"USD\"}}");
        }
    }

    /**
     * Como PayPal: exige {@code start_time} y {@code end_time} (si faltan, 400) y devuelve las transacciones de la suscripción con hora
     * dentro de ese intervalo. Suscripción desconocida ⇒ 404.
     */
    private void listTransactions(HttpExchange ex, String subscriptionId) throws IOException {
        if (failTransactionReads) {
            reply(ex, 500, "{\"name\":\"INTERNAL_SERVER_ERROR\"}");
            return;
        }
        Map<String, String> q = new java.util.HashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw != null) for (String kv : raw.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0) q.put(kv.substring(0, i), java.net.URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
        }
        if (!q.containsKey("start_time") || !q.containsKey("end_time")) {
            reply(ex, 400, "{\"name\":\"INVALID_REQUEST\"}");
            return;
        }
        if (!subs.containsKey(subscriptionId)) {
            reply(ex, 404, "{\"name\":\"RESOURCE_NOT_FOUND\"}");
            return;
        }
        Instant from = Instant.parse(q.get("start_time"));
        Instant to = Instant.parse(q.get("end_time"));
        StringBuilder sb = new StringBuilder("{\"transactions\":[");
        for (FakeTransaction t : transactions.getOrDefault(subscriptionId, List.of())) {
            if (t.at() != null && (t.at().isBefore(from) || t.at().isAfter(to))) continue;
            sb.append("{\"id\":\"").append(t.id()).append("\",\"status\":\"").append(t.status()).append("\",\"amount_with_breakdown\":{\"gross_amount\":{\"currency_code\":\"").append(t.currency()).append("\",\"value\":\"")
                    .append(t.total()).append("\"}");
            if (t.fee() != null) sb.append(",\"fee_amount\":{\"currency_code\":\"USD\",\"value\":\"").append(t.fee()).append("\"}");
            sb.append("}");
            if (t.time() != null) sb.append(",\"time\":\"").append(t.time()).append("\"");
            sb.append("},");
        }
        if (sb.charAt(sb.length() - 1) == ',') sb.setLength(sb.length() - 1);
        reply(ex, 200, sb.append("],\"total_items\":0,\"total_pages\":1}").toString());
    }

    /** Subcadena de bytes del valor de {@code webhook_event} en el cuerpo, sin pasar por el árbol (que normaliza números). */
    private String rawWebhookEvent(byte[] body) {
        try (var p = json.createParser(body)) {
            p.nextToken();   // objeto raíz
            while (p.nextToken() == tools.jackson.core.JsonToken.PROPERTY_NAME) {
                String name = p.currentName();
                p.nextToken();
                if ("webhook_event".equals(name)) {
                    int from = (int) p.currentTokenLocation().getByteOffset();
                    p.skipChildren();
                    int to = (int) p.currentLocation().getByteOffset();
                    return new String(body, from, to - from, StandardCharsets.UTF_8);
                }
                p.skipChildren();
            }
        }
        return null;
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
        if (b.length > 0) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        }
        ex.close();
    }
}
