package cloud.aulasvirtuales.lms.auth.internal.security;

import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import cloud.aulasvirtuales.lms.shared.web.TrustedProxyResolver;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

/**
 * Class: RateLimitFilter
 *
 * Per-minute, per-IP request limit for expensive or abusable routes (login, refresh, sign-up, password recovery, SSO,
 * platform settings tests, checkout, webhooks, video uploads, video search, calendar feed, public certificate verification, public
 * landing-page reads and quiz attempt start). Answers 429 {@code RATE_LIMITED} with
 * {@code Retry-After: 60}. The IP comes from {@link TrustedProxyResolver}, the path is normalized before looking up the route (so that it
 * cannot be evaded with encodings) and routes with an identifier count by template, not by path. Three routes (login and the PayPal and
 * PagoPlux webhooks) spend quota only on 4xx responses. The counters live in each instance's memory (1-minute window): with several
 * replicas the effective cap is per replica.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class RateLimitFilter extends OncePerRequestFilter {

    /** exact path -> requests per minute and per IP (per instance; with a cluster, move to Redis). */
    private final Map<String, Integer> limits;
    private final int videoUploadsPerMinute;
    private final int publicSitePerMinute;
    private final int calendarFeedPerMinute;
    private final int certificateVerifyPerMinute;
    private final int quizAttemptStartPerMinute;
    private final int publicFilesPerMinute;
    /**
     * Routes with an identifier: the counter key is the template (not the path), so that switching course does not reset
     * the limit. Each call to video-uploads creates an object in Bunny (by default 30 per minute and IP).
     */
    private static final Pattern VIDEO_UPLOADS = Pattern.compile("^/api/tenant/courses/[^/]+/material/video-uploads$");
    private static final String VIDEO_UPLOADS_KEY = "/api/tenant/courses/{courseId}/material/video-uploads";
    /** Requesting a video's transcript: each one can cost an analysis; same per-minute and IP cap as video-uploads, own counter. */
    private static final Pattern KNOWLEDGE_REQUEST = Pattern.compile("^/api/tenant/items/[^/]+/knowledge/request$");
    private static final String KNOWLEDGE_REQUEST_KEY = "/api/tenant/items/{itemId}/knowledge/request";
    /** Search by meaning in the course's videos (GET and HEAD): each one can cost an embedding; 30 per minute and IP across all courses. */
    private static final Pattern VIDEO_SEARCH = Pattern.compile("^/api/tenant/courses/[^/]+/videos/search$");
    private static final String VIDEO_SEARCH_KEY = "GET /api/tenant/courses/{courseId}/videos/search";
    static final int VIDEO_SEARCH_PER_MINUTE = 30;
    /**
     * Starting a quiz attempt (POST): one counter per IP for all courses and quizzes (the key is the template). Only a ceiling against
     * floods (2000 by default): behind a school's IP whole classrooms start at once, and wrong access passwords are throttled per
     * person and quiz (QuizPasswordThrottle).
     */
    private static final Pattern QUIZ_ATTEMPT_START = Pattern.compile("^/api/tenant/courses/[^/]+/quizzes/[^/]+/attempts$");
    private static final String QUIZ_ATTEMPT_START_KEY = "POST /api/tenant/courses/{courseId}/quizzes/{itemId}/attempts";
    /** Public reads of the landing page and maintenance: a single counter per IP for the whole prefix (GET only). */
    private static final String PUBLIC_SITE_PREFIX = "/api/public/site/";
    private static final String PUBLIC_SITE_KEY = PUBLIC_SITE_PREFIX + "*";
    /** Public membership offer (GET): queries the offer, the plan and the visible courses; same quota as the landing page, own counter. */
    private static final String PUBLIC_MEMBERSHIP = "/api/public/membership";
    private static final String PUBLIC_MEMBERSHIP_KEY = "GET " + PUBLIC_MEMBERSHIP;
    /**
     * Calendar subscription feed (GET, and HEAD, which Spring serves with the same handler and the same query): one counter per IP for
     * the whole prefix; the key is the template, never the path (it carries the token).
     */
    private static final String CALENDAR_FEED_PREFIX = "/api/public/calendar/feed/";
    private static final String CALENDAR_FEED_KEY = "GET " + CALENDAR_FEED_PREFIX + "*";
    /**
     * Public certificate verification (GET and HEAD, record and PDF): one counter per IP for the whole prefix, so that nobody walks
     * through codes; the key is the template, never the path (it carries the code).
     */
    private static final String CERTIFICATE_VERIFY_PREFIX = "/api/public/certificates/";
    private static final String CERTIFICATE_VERIFY_KEY = "GET " + CERTIFICATE_VERIFY_PREFIX + "*";
    /**
     * Public files served by the backend (GET and HEAD, logos and covers when there is no public Worker): one generous counter per
     * IP for the whole prefix; the key is the template, never the path.
     */
    private static final String PUBLIC_FILES_PREFIX = "/api/public/files/";
    private static final String PUBLIC_FILES_KEY = "GET " + PUBLIC_FILES_PREFIX + "*";
    /**
     * Routes whose cap counts only rejected requests (see {@link #withFailureBudget}): password sign-in
     * ({@code login-per-minute}) and the PayPal and PagoPlux webhooks (60 per IP and minute each).
     */
    private static final String LOGIN = "/api/auth/login";
    private static final String PAYPAL_WEBHOOK = "/api/webhooks/paypal";
    private static final String PAGOPLUX_WEBHOOK = "/api/webhooks/pagoplux";

    private final Cache<String, AtomicInteger> counters = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(1)).maximumSize(200_000).build();
    private final ProblemAdvice problems;
    private final TrustedProxyResolver proxy;

    public RateLimitFilter(ProblemAdvice problems, RateLimitProperties props, TrustedProxyResolver proxy) {
        this.problems = problems;
        this.proxy = proxy;
        this.videoUploadsPerMinute = props.videoUploadsPerMinute();
        this.publicSitePerMinute = props.publicSitePerMinute() > 0 ? props.publicSitePerMinute() : 300;
        this.calendarFeedPerMinute = props.calendarFeedPerMinute() > 0 ? props.calendarFeedPerMinute() : 60;
        this.certificateVerifyPerMinute = props.certificateVerifyPerMinute() > 0 ? props.certificateVerifyPerMinute() : 30;
        this.quizAttemptStartPerMinute = props.quizAttemptStartPerMinute() > 0 ? props.quizAttemptStartPerMinute() : 2000;
        this.publicFilesPerMinute = props.publicFilesPerMinute() > 0 ? props.publicFilesPerMinute() : 600;
        this.limits = Map.ofEntries(
                Map.entry("/api/auth/login", props.loginPerMinute()),
                Map.entry("/api/auth/refresh", props.refreshPerMinute()),
                Map.entry("/api/public/registrations", props.registrationsPerMinute()),
                Map.entry("/api/auth/password-reset/request", props.passwordResetPerMinute()),
                // Sign-in with Google and Microsoft: generous (a whole classroom behind one IP clicks at once); the flow is already single-use
                Map.entry("/api/auth/sso/start", props.ssoStartPerMinute()),
                Map.entry("/api/public/sso/callback", props.ssoCallbackPerMinute()),
                Map.entry("/api/auth/sso/exchange", props.ssoExchangePerMinute()),
                Map.entry("/api/platform/settings/storage/test", 10),
                Map.entry("/api/platform/settings/storage/prepare", 10),
                Map.entry("/api/platform/settings/bunny/test", 10),
                Map.entry("/api/platform/settings/video-service/test", 10),
                Map.entry("/api/platform/settings/video-service/sync-origins", 10),
                Map.entry("/api/platform/settings/paypal/test", 10),
                Map.entry("/api/platform/settings/pagoplux/test", 10),
                Map.entry("/api/platform/settings/sso/test", 10),
                // PayPal checkout: creates a PayPal subscription per call
                Map.entry("/api/tenant/billing/checkout", props.checkoutPerMinute()),
                // Public member sign-up: creates an account and a PayPal subscription per call (payments B)
                Map.entry("/api/public/membership/join", props.membershipJoinPerMinute()),
                Map.entry("/api/public/membership/return", props.membershipPublicPerMinute()),
                Map.entry("/api/public/membership/confirm", props.membershipPublicPerMinute()),
                // Sign-up with a session: creates a PayPal subscription, like checkout
                Map.entry("/api/tenant/membership/join", props.checkoutPerMinute()),
                // «Renew» with PagoPlux: may create a PENDING subscription per call (no remote call)
                Map.entry("/api/tenant/membership/me/renew", 20),
                // PagoPlux orders (with session and public): each call quotes with the purpose's consumer and stores an order
                Map.entry("/api/tenant/pagoplux/intents", 20),
                Map.entry("/api/public/pagoplux/intents", 20),
                // Claim of the id_transaccion (exact route, no path variable, so that it can be limited here)
                Map.entry("/api/public/pagoplux/claim", 30),
                // Withdrawal request: besides the per-institution and per-day limit (WithdrawalService), a per-IP cap.
                // Only the POST of the exact route counts: the history (GET) and /{id}/cancel are not limited here.
                Map.entry("/api/tenant/withdrawals", props.withdrawalRequestPerMinute()),
                // Bunny webhook: generous against legitimate bursts (several notices per video), but bounds abuse per IP
                Map.entry("/api/webhooks/bunny-stream", 300),
                // Video service webhook: same criterion as Bunny's
                Map.entry("/api/webhooks/video-service", 300),
                // RealtimeKit webhook: same criterion (several notices per meeting and recording)
                Map.entry("/api/webhooks/realtimekit", 300),
                // Nexora webhook: same criterion (a few notices per meeting and session, retried on failure)
                Map.entry("/api/webhooks/nexora", 300),
                // PayPal webhook: each call costs a verification against PayPal; legitimate traffic is a few per minute
                Map.entry("/api/webhooks/paypal", 60),
                // PagoPlux webhook: legitimate traffic (200, also the quarantine of an authenticated but unreadable notice) spends no quota; credential
                // rejections (401) are throttled to 60 per IP and minute
                Map.entry("/api/webhooks/pagoplux", 60));
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return routeKey(request.getMethod(), path(request)) == null;
    }

    /**
     * Function: routeKey
     *
     * Limit key of the route (the exact path or the template of a route with an id), or null if it is not limited.
     */
    private String routeKey(String method, String path) {
        if (("GET".equals(method) || "HEAD".equals(method)) && path.startsWith(CALENDAR_FEED_PREFIX)) return CALENDAR_FEED_KEY;
        if (("GET".equals(method) || "HEAD".equals(method)) && path.startsWith(CERTIFICATE_VERIFY_PREFIX)) return CERTIFICATE_VERIFY_KEY;
        if (("GET".equals(method) || "HEAD".equals(method)) && path.startsWith(PUBLIC_FILES_PREFIX)) return PUBLIC_FILES_KEY;
        // HEAD enters through the same @GetMapping (full search and embed): it counts on the same counter
        if (("GET".equals(method) || "HEAD".equals(method)) && VIDEO_SEARCH.matcher(path).matches()) return VIDEO_SEARCH_KEY;
        if ("GET".equals(method)) {
            if (PUBLIC_MEMBERSHIP.equals(path)) return PUBLIC_MEMBERSHIP_KEY;
            return path.startsWith(PUBLIC_SITE_PREFIX) ? PUBLIC_SITE_KEY : null;
        }
        if (!"POST".equals(method)) return null;
        if (limits.containsKey(path)) return path;
        if (KNOWLEDGE_REQUEST.matcher(path).matches()) return KNOWLEDGE_REQUEST_KEY;
        if (QUIZ_ATTEMPT_START.matcher(path).matches()) return QUIZ_ATTEMPT_START_KEY;
        return VIDEO_UPLOADS.matcher(path).matches() ? VIDEO_UPLOADS_KEY : null;
    }

    private int limitOf(String key) {
        if (PUBLIC_SITE_KEY.equals(key) || PUBLIC_MEMBERSHIP_KEY.equals(key)) return publicSitePerMinute;
        if (CALENDAR_FEED_KEY.equals(key)) return calendarFeedPerMinute;
        if (CERTIFICATE_VERIFY_KEY.equals(key)) return certificateVerifyPerMinute;
        if (PUBLIC_FILES_KEY.equals(key)) return publicFilesPerMinute;
        if (VIDEO_SEARCH_KEY.equals(key)) return VIDEO_SEARCH_PER_MINUTE;
        if (KNOWLEDGE_REQUEST_KEY.equals(key)) return videoUploadsPerMinute;
        if (QUIZ_ATTEMPT_START_KEY.equals(key)) return quizAttemptStartPerMinute;
        return VIDEO_UPLOADS_KEY.equals(key) ? videoUploadsPerMinute : limits.get(key);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String route = routeKey(req.getMethod(), path(req));
        String key = route + "|" + proxy.clientIp(req);
        if (LOGIN.equals(route) || PAYPAL_WEBHOOK.equals(route) || PAGOPLUX_WEBHOOK.equals(route)) {
            withFailureBudget(req, res, chain, counters.get(key, k -> new AtomicInteger()), limitOf(route));
            return;
        }
        int count = counters.get(key, k -> new AtomicInteger()).incrementAndGet();
        if (count > limitOf(route)) {
            ProblemDetail pd = problems.problem(ErrorCode.RATE_LIMITED);
            res.setHeader("Retry-After", "60");
            problems.write(res, pd);
            return;
        }
        chain.doFilter(req, res);
    }

    /**
     * Function: withFailureBudget
     *
     * Only what is rejected (4xx response) spends quota; successes and server errors do not.
     *
     * - Password sign-in (wrong password, locked or suspended account, invalid body): behind a school's IP a whole classroom signs in at
     *   once and almost all succeed; with a cap over all attempts, the first 20 left the rest out. Mass password guessing
     *   is still throttled (it only produces failures) and each account also has its own lockout.
     * - PayPal webhook (invalid signature, unreadable body): PayPal charges renewals all at once (by date, at 10:00 UTC) and
     *   delivers bursts from few IPs; a cap over everything returned 429 to legitimate notices (PayPal retries, but they get delayed). Each
     *   fake notice costs a verification against PayPal: that abuse remains bounded.
     * - PagoPlux webhook (invalid credential): notifies each payment instantly and several at once from few IPs; accepted notices
     *   (200, also the authenticated ones with an unreadable body, which go to quarantine) and server failures (500, which PagoPlux retries)
     *   spend no quota, only 4xx rejections do.
     *
     * With simultaneous requests the cap can be exceeded by those already in flight: it is a brake, not an exact counter.
     */
    private void withFailureBudget(HttpServletRequest req, HttpServletResponse res, FilterChain chain, AtomicInteger failures, int limit)
            throws ServletException, IOException {
        if (failures.get() >= limit) {
            ProblemDetail pd = problems.problem(ErrorCode.RATE_LIMITED);
            res.setHeader("Retry-After", "60");
            problems.write(res, pd);
            return;
        }
        chain.doFilter(req, res);
        int status = res.getStatus();
        if (status >= 400 && status < 500) failures.incrementAndGet();
    }

    /**
     * Function: path
     *
     * Decoded and normalized path within the application: prevents evading the limit with %6Cogin, ;jsessionid, etc.
     */
    private static String path(HttpServletRequest req) {
        return UrlPathHelper.defaultInstance.getPathWithinApplication(req);
    }

    /**
     * Function: clientIp
     *
     * Client IP after {@code trustedHops} trusted proxies. Each proxy appends (on the right) the IP of whoever
     * talked to it, so only the last {@code trustedHops} entries of X-Forwarded-For are reliable: the one at index
     * {@code size - trustedHops} is taken. With 0 hops, or if the header is shorter than expected, the socket IP is used.
     * Delegates to {@link TrustedProxyResolver#clientIpByHops(HttpServletRequest, int)}.
     *
     * Parameters:
     *
     *    req         - Incoming request.
     *    trustedHops - Number of trusted proxies.
     *
     * Returns:
     *
     *    The client IP.
     */
    public static String clientIp(HttpServletRequest req, int trustedHops) {
        return TrustedProxyResolver.clientIpByHops(req, trustedHops);
    }
}
