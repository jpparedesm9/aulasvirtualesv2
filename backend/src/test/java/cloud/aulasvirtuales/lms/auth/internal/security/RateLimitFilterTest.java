package cloud.aulasvirtuales.lms.auth.internal.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.web.ProxyProperties;
import cloud.aulasvirtuales.lms.shared.web.TrustedProxyResolver;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitFilterTest {

    private final Messages messages = mock(Messages.class);
    private final RateLimitFilter filter = new RateLimitFilter(new ProblemAdvice(messages), new RateLimitProperties(1, 1, 1, 1, 30, 300, 10, 1, 1, 10, 60, 30, 60, 60, 60, 2000), new TrustedProxyResolver(new ProxyProperties(1, "")));

    private int post(String requestUri, String servletPath) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", requestUri);
        req.setServletPath(servletPath);
        req.addHeader("X-Forwarded-For", "198.51.100.7");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = (rq, rs) -> { };
        filter.doFilter(req, res, chain);
        return res.getStatus();
    }

    /** Como {@link #post}, pero la aplicación responde {@code status} (un ingreso fallido, 401; un error del servidor, 500…). */
    private int postAnswering(int status, String requestUri, String servletPath) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", requestUri);
        req.setServletPath(servletPath);
        req.addHeader("X-Forwarded-For", "198.51.100.7");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = (rq, rs) -> ((MockHttpServletResponse) rs).setStatus(status);
        filter.doFilter(req, res, chain);
        return res.getStatus();
    }

    @Test
    void successfulLoginsBehindOneIpAreNotLimited() throws Exception {
        // un aula entera entra a la vez detrás de la IP del colegio: los ingresos correctos no gastan cupo (tope 1 en esta prueba)
        for (int i = 0; i < 40; i++) assertThat(post("/api/auth/login", "/api/auth/login")).isEqualTo(200);
    }

    @Test
    void failedLoginsAreLimitedPerIp() throws Exception {
        assertThat(postAnswering(401, "/api/auth/login", "/api/auth/login")).isEqualTo(401);
        assertThat(postAnswering(401, "/api/auth/login", "/api/auth/login")).isEqualTo(429);
        // agotado el cupo de fallos, tampoco pasa un ingreso que habría acertado (no se sabe hasta procesarlo)
        assertThat(post("/api/auth/login", "/api/auth/login")).isEqualTo(429);
    }

    @Test
    void lockedSuspendedAndMalformedLoginsCountAsFailures() throws Exception {
        assertThat(postAnswering(423, "/api/auth/login", "/api/auth/login")).isEqualTo(423);
        assertThat(postAnswering(400, "/api/auth/login", "/api/auth/login")).isEqualTo(429);
    }

    @Test
    void serverErrorsDoNotSpendTheLoginBudget() throws Exception {
        assertThat(postAnswering(500, "/api/auth/login", "/api/auth/login")).isEqualTo(500);
        assertThat(postAnswering(503, "/api/auth/login", "/api/auth/login")).isEqualTo(503);
        assertThat(postAnswering(401, "/api/auth/login", "/api/auth/login")).isEqualTo(401);
        assertThat(postAnswering(401, "/api/auth/login", "/api/auth/login")).isEqualTo(429);
    }

    @Test
    void percentEncodedPathCountsAgainstTheSameLimit() throws Exception {
        assertThat(postAnswering(401, "/api/auth/login", "/api/auth/login")).isEqualTo(401);
        // /api/auth/%6Cogin se decodifica a /api/auth/login: no debe eludir el contador
        assertThat(postAnswering(401, "/api/auth/%6Cogin", "/api/auth/login")).isEqualTo(429);
    }

    @Test
    void percentEncodedPathAloneIsLimitedToo() throws Exception {
        assertThat(postAnswering(401, "/api/auth/%6Cogin", "/api/auth/login")).isEqualTo(401);
        assertThat(postAnswering(401, "/api/auth/%6Cogin", "/api/auth/login")).isEqualTo(429);
    }

    private static MockHttpServletRequest withXff(String remote, String... xffValues) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/login");
        req.setRemoteAddr(remote);
        for (String v : xffValues) req.addHeader("X-Forwarded-For", v);
        return req;
    }

    @Test
    void zeroHopsIgnoresForwardedHeaderAndUsesSocketAddress() {
        assertThat(RateLimitFilter.clientIp(withXff("10.0.0.1", "spoofed"), 0)).isEqualTo("10.0.0.1");
    }

    @Test
    void oneHopTakesTheRightmostEntry() {
        assertThat(RateLimitFilter.clientIp(withXff("10.0.0.1", "a, b"), 1)).isEqualTo("b");
    }

    @Test
    void twoHopsSkipTheClientSuppliedPrefix() {
        assertThat(RateLimitFilter.clientIp(withXff("10.0.0.1", "spoof, client, lb"), 2)).isEqualTo("client");
    }

    @Test
    void shortOrMissingChainFallsBackToSocketAddress() {
        assertThat(RateLimitFilter.clientIp(withXff("10.0.0.1", "only"), 2)).isEqualTo("10.0.0.1");
        assertThat(RateLimitFilter.clientIp(withXff("10.0.0.1"), 1)).isEqualTo("10.0.0.1");
    }

    @Test
    void repeatedHeaderLinesAreTreatedAsOneChain() {
        assertThat(RateLimitFilter.clientIp(withXff("10.0.0.1", "spoof", "client"), 1)).isEqualTo("client");
    }

    @Test
    void platformStorageActionsAreLimitedToTenPerMinute() throws Exception {
        String path = "/api/platform/settings/storage/test";
        for (int i = 0; i < 10; i++) assertThat(post(path, path)).isEqualTo(200);
        assertThat(post(path, path)).isEqualTo(429);
    }

    private int request(String method, String path, String ip) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.setServletPath(path);
        req.addHeader("X-Forwarded-For", ip);
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, (rq, rs) -> { });
        return res.getStatus();
    }

    /** Como {@link #request}, pero la aplicación responde {@code status} (p. ej. 401 a un webhook con firma inválida). */
    private int requestAnswering(int status, String method, String path, String ip) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.setServletPath(path);
        req.addHeader("X-Forwarded-For", ip);
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, (rq, rs) -> ((MockHttpServletResponse) rs).setStatus(status));
        return res.getStatus();
    }

    @Test
    void bunnyWebhookIsLimitedToThreeHundredPerMinutePerIp() throws Exception {
        String path = "/api/webhooks/bunny-stream";
        for (int i = 0; i < 300; i++) assertThat(request("POST", path, "203.0.113.9")).isEqualTo(200);
        assertThat(request("POST", path, "203.0.113.9")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.10")).isEqualTo(200);          // por IP
        assertThat(request("GET", path, "203.0.113.9")).isEqualTo(200);            // solo POST
        assertThat(request("POST", "/api/webhooks/otra", "203.0.113.9")).isEqualTo(200);
    }

    @Test
    void videoServiceWebhookIsLimitedToThreeHundredPerMinutePerIp() throws Exception {
        String path = "/api/webhooks/video-service";
        for (int i = 0; i < 300; i++) assertThat(request("POST", path, "203.0.113.30")).isEqualTo(200);
        assertThat(request("POST", path, "203.0.113.30")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.31")).isEqualTo(200);          // por IP
        assertThat(request("GET", path, "203.0.113.30")).isEqualTo(200);           // solo POST
    }

    @Test
    void realtimeKitWebhookIsLimitedToThreeHundredPerMinutePerIp() throws Exception {
        String path = "/api/webhooks/realtimekit";
        for (int i = 0; i < 300; i++) assertThat(request("POST", path, "203.0.113.40")).isEqualTo(200);
        assertThat(request("POST", path, "203.0.113.40")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.41")).isEqualTo(200);          // por IP
        assertThat(request("GET", path, "203.0.113.40")).isEqualTo(200);           // solo POST
    }

    @Test
    void nexoraWebhookIsLimitedToThreeHundredPerMinutePerIp() throws Exception {
        String path = "/api/webhooks/nexora";
        for (int i = 0; i < 300; i++) assertThat(request("POST", path, "203.0.113.50")).isEqualTo(200);
        assertThat(request("POST", path, "203.0.113.50")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.51")).isEqualTo(200);          // per IP
        assertThat(request("GET", path, "203.0.113.50")).isEqualTo(200);           // only POST
    }

    @Test
    void paypalWebhookBurstsOfVerifiedEventsAreNotLimited() throws Exception {
        // las renovaciones se cobran a la vez: una ráfaga legítima (200) no gasta cupo
        for (int i = 0; i < 200; i++) assertThat(request("POST", "/api/webhooks/paypal", "203.0.113.20")).isEqualTo(200);
    }

    @Test
    void paypalWebhookRejectionsAreLimitedToSixtyPerMinutePerIp() throws Exception {
        String path = "/api/webhooks/paypal";
        for (int i = 0; i < 60; i++) assertThat(requestAnswering(401, "POST", path, "203.0.113.20")).isEqualTo(401);
        assertThat(requestAnswering(401, "POST", path, "203.0.113.20")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.20")).isEqualTo(429);           // agotado, tampoco pasa uno válido
        assertThat(requestAnswering(401, "POST", path, "203.0.113.21")).isEqualTo(401);   // por IP
        assertThat(request("GET", path, "203.0.113.20")).isEqualTo(200);            // solo POST
    }

    @Test
    void pagoPluxWebhookBurstsAreNotLimited() throws Exception {
        // PagoPlux avisa cada pago al instante y varios a la vez: los avisos aceptados (200) no gastan cupo
        for (int i = 0; i < 200; i++) assertThat(request("POST", "/api/webhooks/pagoplux", "203.0.113.50")).isEqualTo(200);
    }

    @Test
    void pagoPluxWebhookRejectionsAreLimitedPerIp() throws Exception {
        String path = "/api/webhooks/pagoplux";
        for (int i = 0; i < 60; i++) assertThat(requestAnswering(401, "POST", path, "203.0.113.50")).isEqualTo(401);
        assertThat(requestAnswering(401, "POST", path, "203.0.113.50")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.50")).isEqualTo(429);           // agotado, tampoco pasa uno válido
        assertThat(requestAnswering(401, "POST", path, "203.0.113.51")).isEqualTo(401);   // por IP
        assertThat(request("GET", path, "203.0.113.50")).isEqualTo(200);            // solo POST
    }

    @Test
    void pagoPluxWebhookServerErrorsDoNotSpendTheBudget() throws Exception {
        // un PAGADO ilegible responde 500 para que PagoPlux reintente (Ruling 6 de la ola 1): esos 5xx no gastan el cupo de rechazos
        String path = "/api/webhooks/pagoplux";
        for (int i = 0; i < 70; i++) assertThat(requestAnswering(500, "POST", path, "203.0.113.52")).isEqualTo(500);
        assertThat(request("POST", path, "203.0.113.52")).isEqualTo(200);
    }

    @Test
    void platformBunnyTestIsLimitedToTenPerMinute() throws Exception {
        String path = "/api/platform/settings/bunny/test";
        for (int i = 0; i < 10; i++) assertThat(post(path, path)).isEqualTo(200);
        assertThat(post(path, path)).isEqualTo(429);
    }

    @Test
    void platformPagoPluxTestIsLimitedToTenPerMinute() throws Exception {
        String path = "/api/platform/settings/pagoplux/test";
        for (int i = 0; i < 10; i++) assertThat(post(path, path)).isEqualTo(200);
        assertThat(post(path, path)).isEqualTo(429);
    }

    @Test
    void pagoPluxIntentCreationIsLimitedToTwentyPerMinutePerIpWithOneCounterPerRoute() throws Exception {
        for (String path : new String[] {"/api/tenant/pagoplux/intents", "/api/public/pagoplux/intents"}) {
            for (int i = 0; i < 20; i++) assertThat(request("POST", path, "203.0.113.90")).isEqualTo(200);
            assertThat(request("POST", path, "203.0.113.90")).isEqualTo(429);
            assertThat(request("POST", path, "203.0.113.91")).isEqualTo(200);   // por IP
        }
        // la consulta del estado (GET con id del pedido) no gasta el cupo de la creación
        assertThat(request("GET", "/api/public/pagoplux/intents/" + java.util.UUID.randomUUID(), "203.0.113.90")).isEqualTo(200);
    }

    @Test
    void pagoPluxClaimIsLimitedToThirtyPerMinutePerIpOnTheExactPost() throws Exception {
        String path = "/api/public/pagoplux/claim";
        for (int i = 0; i < 30; i++) assertThat(request("POST", path, "203.0.113.92")).isEqualTo(200);
        assertThat(request("POST", path, "203.0.113.92")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.93")).isEqualTo(200);      // por IP
        assertThat(request("POST", path + "/" + java.util.UUID.randomUUID(), "203.0.113.92")).isEqualTo(200);   // solo la ruta exacta
    }

    @Test
    void renewIsRateLimited() throws Exception {
        String path = "/api/tenant/membership/me/renew";
        for (int i = 0; i < 20; i++) assertThat(request("POST", path, "203.0.113.94")).isEqualTo(200);
        assertThat(request("POST", path, "203.0.113.94")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.95")).isEqualTo(200);   // por IP
        assertThat(request("GET", "/api/tenant/membership/me", "203.0.113.94")).isEqualTo(200);   // «Mi membresía» no gasta el cupo
    }

    @Test
    void billingCheckoutIsLimitedToTenPerMinutePerIp() throws Exception {
        String path = "/api/tenant/billing/checkout";
        for (int i = 0; i < 10; i++) assertThat(request("POST", path, "203.0.113.50")).isEqualTo(200);
        assertThat(request("POST", path, "203.0.113.50")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.51")).isEqualTo(200);   // por IP
        assertThat(request("GET", path, "203.0.113.50")).isEqualTo(200);    // solo POST
        assertThat(request("POST", "/api/tenant/billing/return", "203.0.113.50")).isEqualTo(200);   // otras rutas de cobros, sin este límite
    }

    @Test
    void videoUploadTicketsAreLimitedToThirtyPerMinutePerIpAcrossCourses() throws Exception {
        String ip = "203.0.113.20";
        for (int i = 0; i < 30; i++) {
            assertThat(request("POST", "/api/tenant/courses/" + java.util.UUID.randomUUID() + "/material/video-uploads", ip)).isEqualTo(200);
        }
        // otro curso no reinicia el contador: la ruta con id se normaliza a una sola clave
        assertThat(request("POST", "/api/tenant/courses/" + java.util.UUID.randomUUID() + "/material/video-uploads", ip)).isEqualTo(429);
        assertThat(request("POST", "/api/tenant/courses/c1/material/video-uploads", "203.0.113.21")).isEqualTo(200);   // por IP
        assertThat(request("GET", "/api/tenant/courses/c1/material/video-uploads", ip)).isEqualTo(200);                // solo POST
        assertThat(request("POST", "/api/tenant/courses/c1/material/video-upload/renew", ip)).isEqualTo(200);         // otras rutas, sin límite
        assertThat(request("POST", "/api/tenant/courses/c1/x/material/video-uploads", ip)).isEqualTo(200);            // el id es un solo segmento
    }

    @Test
    void transcriptionRequestsAreLimitedToThirtyPerMinutePerIpAcrossItems() throws Exception {
        String ip = "203.0.113.70";
        for (int i = 0; i < 30; i++) {
            assertThat(request("POST", "/api/tenant/items/" + java.util.UUID.randomUUID() + "/knowledge/request", ip)).isEqualTo(200);
        }
        assertThat(request("POST", "/api/tenant/items/" + java.util.UUID.randomUUID() + "/knowledge/request", ip)).isEqualTo(429);   // otro ítem, mismo contador
        assertThat(request("POST", "/api/tenant/items/i1/knowledge/request", "203.0.113.71")).isEqualTo(200);                        // por IP
        assertThat(request("GET", "/api/tenant/items/i1/knowledge", ip)).isEqualTo(200);                                              // lecturas, sin límite
        assertThat(request("POST", "/api/tenant/courses/c1/material/video-uploads", ip)).isEqualTo(200);                              // contador propio
    }

    @Test
    void startingQuizAttemptsIsLimitedPerIpAcrossQuizzes() throws Exception {
        String ip = "203.0.113.80";
        for (int i = 0; i < 2000; i++) {
            assertThat(request("POST", "/api/tenant/courses/c" + (i % 3) + "/quizzes/" + java.util.UUID.randomUUID() + "/attempts", ip)).isEqualTo(200);
        }
        // otro curso u otro cuestionario no reinicia el contador (techo contra inundaciones; las claves se frenan por persona en quiz)
        assertThat(request("POST", "/api/tenant/courses/c9/quizzes/z9/attempts", ip)).isEqualTo(429);
        assertThat(request("POST", "/api/tenant/courses/c1/quizzes/z1/attempts", "203.0.113.81")).isEqualTo(200);        // por IP
        assertThat(request("GET", "/api/tenant/courses/c1/quizzes/z1/attempts", ip)).isEqualTo(200);                      // lecturas, sin límite
        assertThat(request("POST", "/api/tenant/courses/c1/quizzes/z1/attempts/a1/submit", ip)).isEqualTo(200);           // otras rutas, sin límite
        assertThat(request("POST", "/api/tenant/courses/c1/quizzes/z1/preview", ip)).isEqualTo(200);
    }

    @Test
    void videoSearchIsLimitedToThirtyPerMinutePerIpAcrossCourses() throws Exception {
        String ip = "203.0.113.60";
        for (int i = 0; i < 29; i++) {
            assertThat(request("GET", "/api/tenant/courses/" + java.util.UUID.randomUUID() + "/videos/search", ip)).isEqualTo(200);
        }
        assertThat(request("HEAD", "/api/tenant/courses/c2/videos/search", ip)).isEqualTo(200);               // HEAD cuenta en el mismo contador
        assertThat(request("GET", "/api/tenant/courses/c1/videos/search", ip)).isEqualTo(429);                // otro curso, mismo contador
        assertThat(request("HEAD", "/api/tenant/courses/c1/videos/search", ip)).isEqualTo(429);               // HEAD también se limita
        assertThat(request("GET", "/api/tenant/courses/c1/videos/search", "203.0.113.61")).isEqualTo(200);   // por IP
        assertThat(request("GET", "/api/tenant/courses/c1/material", ip)).isEqualTo(200);                     // otras rutas, sin límite
        assertThat(request("GET", "/api/tenant/courses/c1/x/videos/search", ip)).isEqualTo(200);              // el id es un solo segmento
    }

    @Test
    void publicSiteReadsAreLimitedToThreeHundredPerMinutePerIpAcrossItsEndpoints() throws Exception {
        String ip = "203.0.113.30";
        for (int i = 0; i < 150; i++) {
            assertThat(request("GET", "/api/public/site/home", ip)).isEqualTo(200);
            assertThat(request("GET", "/api/public/site/maintenance", ip)).isEqualTo(200);
        }
        // el cupo es por IP y compartido entre los dos endpoints públicos de la portada
        assertThat(request("GET", "/api/public/site/home", ip)).isEqualTo(429);
        assertThat(request("GET", "/api/public/site/maintenance", ip)).isEqualTo(429);
        assertThat(request("GET", "/api/public/site/home", "203.0.113.31")).isEqualTo(200);   // otra IP
        assertThat(request("GET", "/api/public/tenant", ip)).isEqualTo(200);                  // otras rutas públicas, sin este límite
        assertThat(request("GET", "/api/public/siteX/home", ip)).isEqualTo(200);              // el prefijo termina en barra
    }

    @Test
    void thePublicMembershipOfferIsLimitedLikeTheSiteWithItsOwnCounter() throws Exception {
        String ip = "203.0.113.60";
        for (int i = 0; i < 300; i++) assertThat(request("GET", "/api/public/membership", ip)).isEqualTo(200);
        assertThat(request("GET", "/api/public/membership", ip)).isEqualTo(429);
        assertThat(request("GET", "/api/public/membership", "203.0.113.61")).isEqualTo(200);   // por IP
        assertThat(request("GET", "/api/public/site/home", ip)).isEqualTo(200);               // contador propio, no el de la portada
    }

    @Test
    void publicSiteLimitAnswers429WithRetryAfter() throws Exception {
        RateLimitFilter tight = new RateLimitFilter(new ProblemAdvice(messages), new RateLimitProperties(1, 1, 1, 1, 30, 2, 10, 5, 30, 10, 60, 30, 60, 60, 60, 2000),
                new TrustedProxyResolver(new ProxyProperties(1, "")));
        MockHttpServletResponse last = null;
        for (int i = 0; i < 3; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/public/site/home");
            req.setServletPath("/api/public/site/home");
            req.addHeader("X-Forwarded-For", "203.0.113.40");
            last = new MockHttpServletResponse();
            tight.doFilter(req, last, (rq, rs) -> { });
        }
        assertThat(last.getStatus()).isEqualTo(429);
        assertThat(last.getHeader("Retry-After")).isEqualTo("60");
    }

    @Test
    void withdrawalRequestIsLimitedToTenPerMinutePerIpAndOnlyOnTheExactPost() throws Exception {
        String path = "/api/tenant/withdrawals";
        for (int i = 0; i < 10; i++) assertThat(request("POST", path, "203.0.113.70")).isEqualTo(200);
        assertThat(request("POST", path, "203.0.113.70")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.71")).isEqualTo(200);                         // por IP
        assertThat(request("GET", path, "203.0.113.70")).isEqualTo(200);                          // el historial no cuenta
        assertThat(request("POST", path + "/summary", "203.0.113.70")).isEqualTo(200);            // otras rutas, sin este límite
        assertThat(request("POST", path + "/" + java.util.UUID.randomUUID() + "/cancel", "203.0.113.70")).isEqualTo(200);
    }

    @Test
    void publicMembershipEndpointsAreRateLimitedPerIp() throws Exception {
        assertThat(post("/api/public/membership/join", "/api/public/membership/join")).isEqualTo(200);
        assertThat(post("/api/public/membership/join", "/api/public/membership/join")).isEqualTo(429);
        assertThat(post("/api/public/membership/confirm", "/api/public/membership/confirm")).isEqualTo(200);
        assertThat(post("/api/public/membership/confirm", "/api/public/membership/confirm")).isEqualTo(429);
        assertThat(post("/api/public/membership/return", "/api/public/membership/return")).isEqualTo(200);
        assertThat(post("/api/public/membership/return", "/api/public/membership/return")).isEqualTo(429);
        assertThat(post("/api/tenant/membership/join", "/api/tenant/membership/join")).isEqualTo(200);   // usa el cupo del checkout (10)
        assertThat(post("/api/tenant/membership/join", "/api/tenant/membership/join")).isEqualTo(200);
    }

    @Test
    void calendarFeedTokensFromTheSameIpShareOneCounterAndHeadCountsLikeGet() throws Exception {
        String ip = "203.0.113.80";
        String a = "/api/public/calendar/feed/" + "A".repeat(43) + ".ics";
        String b = "/api/public/calendar/feed/" + "B".repeat(43) + ".ics";
        for (int i = 0; i < 30; i++) {
            assertThat(request("GET", a, ip)).isEqualTo(200);
            assertThat(request("GET", b, ip)).isEqualTo(200);
        }
        // 60 entre dos tokens distintos: el 61 es 429, sea cual sea el token o el método
        assertThat(request("GET", a, ip)).isEqualTo(429);
        assertThat(request("GET", b, ip)).isEqualTo(429);
        assertThat(request("HEAD", a, ip)).isEqualTo(429);
        assertThat(request("GET", a, "203.0.113.81")).isEqualTo(200);   // por IP
        assertThat(request("POST", a, ip)).isEqualTo(200);              // solo GET y HEAD
    }

    @Test
    void calendarFeedHeadSharesTheCounterWithGet() throws Exception {
        String ip = "203.0.113.82";
        String path = "/api/public/calendar/feed/" + "C".repeat(43) + ".ics";
        for (int i = 0; i < 30; i++) {
            assertThat(request("GET", path, ip)).isEqualTo(200);
            assertThat(request("HEAD", path, ip)).isEqualTo(200);
        }
        assertThat(request("GET", path, ip)).isEqualTo(429);
    }

    @Test
    void certificateVerificationCodesAndPdfsFromTheSameIpShareOneCounter() throws Exception {
        String ip = "203.0.113.90";
        for (int i = 0; i < 10; i++) {
            assertThat(request("GET", "/api/public/certificates/AAAA-BBBB-CCC" + i, ip)).isEqualTo(200);
            assertThat(request("GET", "/api/public/certificates/AAAA-BBBB-CCC" + i + "/pdf", ip)).isEqualTo(200);
            assertThat(request("HEAD", "/api/public/certificates/ZZZZ-ZZZZ-ZZZ" + i, ip)).isEqualTo(200);
        }
        // 30 entre códigos, PDF y HEAD: el 31 es 429, sea cual sea el código
        assertThat(request("GET", "/api/public/certificates/K7P3-9QX2-M4TD", ip)).isEqualTo(429);
        assertThat(request("HEAD", "/api/public/certificates/K7P3-9QX2-M4TD/pdf", ip)).isEqualTo(429);
        assertThat(request("GET", "/api/public/certificates/K7P3-9QX2-M4TD", "203.0.113.91")).isEqualTo(200);   // por IP
        assertThat(request("POST", "/api/public/certificates/K7P3-9QX2-M4TD", ip)).isEqualTo(200);              // solo GET y HEAD
        assertThat(request("GET", "/api/public/calendar/feed/" + "D".repeat(43) + ".ics", ip)).isEqualTo(200);   // contador propio
    }
}
