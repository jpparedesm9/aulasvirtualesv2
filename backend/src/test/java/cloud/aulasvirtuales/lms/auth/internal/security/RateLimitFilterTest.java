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
    private final RateLimitFilter filter = new RateLimitFilter(new ProblemAdvice(messages), new RateLimitProperties(1, 1, 1, 1, 30, 300, 10, 1, 1, 10, 60, 30, 60, 60, 60, 2000, 600), new TrustedProxyResolver(new ProxyProperties(1, "")));

    private int post(String requestUri, String servletPath) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", requestUri);
        req.setServletPath(servletPath);
        req.addHeader("X-Forwarded-For", "198.51.100.7");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = (rq, rs) -> { };
        filter.doFilter(req, res, chain);
        return res.getStatus();
    }

    /** Like {@link #post}, but the application answers {@code status} (a failed sign-in, 401; a server error, 500…). */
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
        // a whole classroom signs in at once behind the school's IP: successful sign-ins do not spend budget (cap 1 in this test)
        for (int i = 0; i < 40; i++) assertThat(post("/api/auth/login", "/api/auth/login")).isEqualTo(200);
    }

    @Test
    void failedLoginsAreLimitedPerIp() throws Exception {
        assertThat(postAnswering(401, "/api/auth/login", "/api/auth/login")).isEqualTo(401);
        assertThat(postAnswering(401, "/api/auth/login", "/api/auth/login")).isEqualTo(429);
        // once the failure budget is exhausted, a sign-in that would have succeeded does not get through either (it is unknown until processed)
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
        // /api/auth/%6Cogin decodes to /api/auth/login: it must not bypass the counter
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

    /** Like {@link #request}, but the application answers {@code status} (e.g. 401 to a webhook with an invalid signature). */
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
        assertThat(request("POST", path, "203.0.113.10")).isEqualTo(200);          // per IP
        assertThat(request("GET", path, "203.0.113.9")).isEqualTo(200);            // only POST
        assertThat(request("POST", "/api/webhooks/otra", "203.0.113.9")).isEqualTo(200);
    }

    @Test
    void videoServiceWebhookIsLimitedToThreeHundredPerMinutePerIp() throws Exception {
        String path = "/api/webhooks/video-service";
        for (int i = 0; i < 300; i++) assertThat(request("POST", path, "203.0.113.30")).isEqualTo(200);
        assertThat(request("POST", path, "203.0.113.30")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.31")).isEqualTo(200);          // per IP
        assertThat(request("GET", path, "203.0.113.30")).isEqualTo(200);           // only POST
    }

    @Test
    void realtimeKitWebhookIsLimitedToThreeHundredPerMinutePerIp() throws Exception {
        String path = "/api/webhooks/realtimekit";
        for (int i = 0; i < 300; i++) assertThat(request("POST", path, "203.0.113.40")).isEqualTo(200);
        assertThat(request("POST", path, "203.0.113.40")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.41")).isEqualTo(200);          // per IP
        assertThat(request("GET", path, "203.0.113.40")).isEqualTo(200);           // only POST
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
        // renewals are charged at the same time: a legitimate burst (200) does not spend budget
        for (int i = 0; i < 200; i++) assertThat(request("POST", "/api/webhooks/paypal", "203.0.113.20")).isEqualTo(200);
    }

    @Test
    void paypalWebhookRejectionsAreLimitedToSixtyPerMinutePerIp() throws Exception {
        String path = "/api/webhooks/paypal";
        for (int i = 0; i < 60; i++) assertThat(requestAnswering(401, "POST", path, "203.0.113.20")).isEqualTo(401);
        assertThat(requestAnswering(401, "POST", path, "203.0.113.20")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.20")).isEqualTo(429);           // exhausted, a valid one does not get through either
        assertThat(requestAnswering(401, "POST", path, "203.0.113.21")).isEqualTo(401);   // per IP
        assertThat(request("GET", path, "203.0.113.20")).isEqualTo(200);            // only POST
    }

    @Test
    void pagoPluxWebhookBurstsAreNotLimited() throws Exception {
        // PagoPlux notifies each payment instantly and several at once: accepted notifications (200) do not spend budget
        for (int i = 0; i < 200; i++) assertThat(request("POST", "/api/webhooks/pagoplux", "203.0.113.50")).isEqualTo(200);
    }

    @Test
    void pagoPluxWebhookRejectionsAreLimitedPerIp() throws Exception {
        String path = "/api/webhooks/pagoplux";
        for (int i = 0; i < 60; i++) assertThat(requestAnswering(401, "POST", path, "203.0.113.50")).isEqualTo(401);
        assertThat(requestAnswering(401, "POST", path, "203.0.113.50")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.50")).isEqualTo(429);           // exhausted, a valid one does not get through either
        assertThat(requestAnswering(401, "POST", path, "203.0.113.51")).isEqualTo(401);   // per IP
        assertThat(request("GET", path, "203.0.113.50")).isEqualTo(200);            // only POST
    }

    @Test
    void pagoPluxWebhookServerErrorsDoNotSpendTheBudget() throws Exception {
        // an unreadable PAGADO answers 500 so PagoPlux retries (Ruling 6 of wave 1): those 5xx do not spend the rejection budget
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
            assertThat(request("POST", path, "203.0.113.91")).isEqualTo(200);   // per IP
        }
        // the status query (GET with the order id) does not spend the creation budget
        assertThat(request("GET", "/api/public/pagoplux/intents/" + java.util.UUID.randomUUID(), "203.0.113.90")).isEqualTo(200);
    }

    @Test
    void pagoPluxClaimIsLimitedToThirtyPerMinutePerIpOnTheExactPost() throws Exception {
        String path = "/api/public/pagoplux/claim";
        for (int i = 0; i < 30; i++) assertThat(request("POST", path, "203.0.113.92")).isEqualTo(200);
        assertThat(request("POST", path, "203.0.113.92")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.93")).isEqualTo(200);      // per IP
        assertThat(request("POST", path + "/" + java.util.UUID.randomUUID(), "203.0.113.92")).isEqualTo(200);   // only the exact route
    }

    @Test
    void renewIsRateLimited() throws Exception {
        String path = "/api/tenant/membership/me/renew";
        for (int i = 0; i < 20; i++) assertThat(request("POST", path, "203.0.113.94")).isEqualTo(200);
        assertThat(request("POST", path, "203.0.113.94")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.95")).isEqualTo(200);   // per IP
        assertThat(request("GET", "/api/tenant/membership/me", "203.0.113.94")).isEqualTo(200);   // "My membership" does not spend the budget
    }

    @Test
    void billingCheckoutIsLimitedToTenPerMinutePerIp() throws Exception {
        String path = "/api/tenant/billing/checkout";
        for (int i = 0; i < 10; i++) assertThat(request("POST", path, "203.0.113.50")).isEqualTo(200);
        assertThat(request("POST", path, "203.0.113.50")).isEqualTo(429);
        assertThat(request("POST", path, "203.0.113.51")).isEqualTo(200);   // per IP
        assertThat(request("GET", path, "203.0.113.50")).isEqualTo(200);    // only POST
        assertThat(request("POST", "/api/tenant/billing/return", "203.0.113.50")).isEqualTo(200);   // other billing routes, without this limit
    }

    @Test
    void videoUploadTicketsAreLimitedToThirtyPerMinutePerIpAcrossCourses() throws Exception {
        String ip = "203.0.113.20";
        for (int i = 0; i < 30; i++) {
            assertThat(request("POST", "/api/tenant/courses/" + java.util.UUID.randomUUID() + "/material/video-uploads", ip)).isEqualTo(200);
        }
        // another course does not reset the counter: the route with an id is normalized to a single key
        assertThat(request("POST", "/api/tenant/courses/" + java.util.UUID.randomUUID() + "/material/video-uploads", ip)).isEqualTo(429);
        assertThat(request("POST", "/api/tenant/courses/c1/material/video-uploads", "203.0.113.21")).isEqualTo(200);   // per IP
        assertThat(request("GET", "/api/tenant/courses/c1/material/video-uploads", ip)).isEqualTo(200);                // only POST
        assertThat(request("POST", "/api/tenant/courses/c1/material/video-upload/renew", ip)).isEqualTo(200);         // other routes, no limit
        assertThat(request("POST", "/api/tenant/courses/c1/x/material/video-uploads", ip)).isEqualTo(200);            // the id is a single segment
    }

    @Test
    void transcriptionRequestsAreLimitedToThirtyPerMinutePerIpAcrossItems() throws Exception {
        String ip = "203.0.113.70";
        for (int i = 0; i < 30; i++) {
            assertThat(request("POST", "/api/tenant/items/" + java.util.UUID.randomUUID() + "/knowledge/request", ip)).isEqualTo(200);
        }
        assertThat(request("POST", "/api/tenant/items/" + java.util.UUID.randomUUID() + "/knowledge/request", ip)).isEqualTo(429);   // another item, same counter
        assertThat(request("POST", "/api/tenant/items/i1/knowledge/request", "203.0.113.71")).isEqualTo(200);                        // per IP
        assertThat(request("GET", "/api/tenant/items/i1/knowledge", ip)).isEqualTo(200);                                              // reads, no limit
        assertThat(request("POST", "/api/tenant/courses/c1/material/video-uploads", ip)).isEqualTo(200);                              // its own counter
    }

    @Test
    void startingQuizAttemptsIsLimitedPerIpAcrossQuizzes() throws Exception {
        String ip = "203.0.113.80";
        for (int i = 0; i < 2000; i++) {
            assertThat(request("POST", "/api/tenant/courses/c" + (i % 3) + "/quizzes/" + java.util.UUID.randomUUID() + "/attempts", ip)).isEqualTo(200);
        }
        // another course or another quiz does not reset the counter (flood ceiling; wrong keys are throttled per person in quiz)
        assertThat(request("POST", "/api/tenant/courses/c9/quizzes/z9/attempts", ip)).isEqualTo(429);
        assertThat(request("POST", "/api/tenant/courses/c1/quizzes/z1/attempts", "203.0.113.81")).isEqualTo(200);        // per IP
        assertThat(request("GET", "/api/tenant/courses/c1/quizzes/z1/attempts", ip)).isEqualTo(200);                      // reads, no limit
        assertThat(request("POST", "/api/tenant/courses/c1/quizzes/z1/attempts/a1/submit", ip)).isEqualTo(200);           // other routes, no limit
        assertThat(request("POST", "/api/tenant/courses/c1/quizzes/z1/preview", ip)).isEqualTo(200);
    }

    @Test
    void videoSearchIsLimitedToThirtyPerMinutePerIpAcrossCourses() throws Exception {
        String ip = "203.0.113.60";
        for (int i = 0; i < 29; i++) {
            assertThat(request("GET", "/api/tenant/courses/" + java.util.UUID.randomUUID() + "/videos/search", ip)).isEqualTo(200);
        }
        assertThat(request("HEAD", "/api/tenant/courses/c2/videos/search", ip)).isEqualTo(200);               // HEAD counts on the same counter
        assertThat(request("GET", "/api/tenant/courses/c1/videos/search", ip)).isEqualTo(429);                // another course, same counter
        assertThat(request("HEAD", "/api/tenant/courses/c1/videos/search", ip)).isEqualTo(429);               // HEAD is limited too
        assertThat(request("GET", "/api/tenant/courses/c1/videos/search", "203.0.113.61")).isEqualTo(200);   // per IP
        assertThat(request("GET", "/api/tenant/courses/c1/material", ip)).isEqualTo(200);                     // other routes, no limit
        assertThat(request("GET", "/api/tenant/courses/c1/x/videos/search", ip)).isEqualTo(200);              // the id is a single segment
    }

    @Test
    void publicSiteReadsAreLimitedToThreeHundredPerMinutePerIpAcrossItsEndpoints() throws Exception {
        String ip = "203.0.113.30";
        for (int i = 0; i < 150; i++) {
            assertThat(request("GET", "/api/public/site/home", ip)).isEqualTo(200);
            assertThat(request("GET", "/api/public/site/maintenance", ip)).isEqualTo(200);
        }
        // the budget is per IP and shared between the two public landing page endpoints
        assertThat(request("GET", "/api/public/site/home", ip)).isEqualTo(429);
        assertThat(request("GET", "/api/public/site/maintenance", ip)).isEqualTo(429);
        assertThat(request("GET", "/api/public/site/home", "203.0.113.31")).isEqualTo(200);   // another IP
        assertThat(request("GET", "/api/public/tenant", ip)).isEqualTo(200);                  // other public routes, without this limit
        assertThat(request("GET", "/api/public/siteX/home", ip)).isEqualTo(200);              // the prefix ends in a slash
    }

    @Test
    void thePublicMembershipOfferIsLimitedLikeTheSiteWithItsOwnCounter() throws Exception {
        String ip = "203.0.113.60";
        for (int i = 0; i < 300; i++) assertThat(request("GET", "/api/public/membership", ip)).isEqualTo(200);
        assertThat(request("GET", "/api/public/membership", ip)).isEqualTo(429);
        assertThat(request("GET", "/api/public/membership", "203.0.113.61")).isEqualTo(200);   // per IP
        assertThat(request("GET", "/api/public/site/home", ip)).isEqualTo(200);               // its own counter, not the landing page's
    }

    @Test
    void publicSiteLimitAnswers429WithRetryAfter() throws Exception {
        RateLimitFilter tight = new RateLimitFilter(new ProblemAdvice(messages), new RateLimitProperties(1, 1, 1, 1, 30, 2, 10, 5, 30, 10, 60, 30, 60, 60, 60, 2000, 600),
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
        assertThat(request("POST", path, "203.0.113.71")).isEqualTo(200);                         // per IP
        assertThat(request("GET", path, "203.0.113.70")).isEqualTo(200);                          // the history does not count
        assertThat(request("POST", path + "/summary", "203.0.113.70")).isEqualTo(200);            // other routes, without this limit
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
        assertThat(post("/api/tenant/membership/join", "/api/tenant/membership/join")).isEqualTo(200);   // uses the checkout budget (10)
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
        // 60 across two different tokens: the 61st is 429, whatever the token or the method
        assertThat(request("GET", a, ip)).isEqualTo(429);
        assertThat(request("GET", b, ip)).isEqualTo(429);
        assertThat(request("HEAD", a, ip)).isEqualTo(429);
        assertThat(request("GET", a, "203.0.113.81")).isEqualTo(200);   // per IP
        assertThat(request("POST", a, ip)).isEqualTo(200);              // only GET and HEAD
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
        // 30 across codes, PDFs and HEAD: the 31st is 429, whatever the code
        assertThat(request("GET", "/api/public/certificates/K7P3-9QX2-M4TD", ip)).isEqualTo(429);
        assertThat(request("HEAD", "/api/public/certificates/K7P3-9QX2-M4TD/pdf", ip)).isEqualTo(429);
        assertThat(request("GET", "/api/public/certificates/K7P3-9QX2-M4TD", "203.0.113.91")).isEqualTo(200);   // per IP
        assertThat(request("POST", "/api/public/certificates/K7P3-9QX2-M4TD", ip)).isEqualTo(200);              // only GET and HEAD
        assertThat(request("GET", "/api/public/calendar/feed/" + "D".repeat(43) + ".ics", ip)).isEqualTo(200);   // its own counter
    }

    @Test
    void publicFilesFromTheSameIpShareOneCounterOfSixHundredPerMinute() throws Exception {
        String ip = "203.0.113.100";
        String key = "t/00000000-0000-0000-0000-000000000001/pub/2026/00000000-0000-0000-0000-0000000000";
        for (int i = 0; i < 300; i++) {
            String n = String.format("%02d", i % 100);
            assertThat(request("GET", "/api/public/files/" + key + n, ip)).isEqualTo(200);
            assertThat(request("HEAD", "/api/public/files/" + key + n, ip)).isEqualTo(200);
        }
        // 600 between files, GET and HEAD: request 601 is 429, whatever the file
        assertThat(request("GET", "/api/public/files/" + key + "99", ip)).isEqualTo(429);
        assertThat(request("GET", "/api/public/files/" + key + "99", "203.0.113.101")).isEqualTo(200);   // per IP
        assertThat(request("GET", "/api/public/certificates/K7P3-9QX2-M4TD", ip)).isEqualTo(200);         // its own counter
    }
}
