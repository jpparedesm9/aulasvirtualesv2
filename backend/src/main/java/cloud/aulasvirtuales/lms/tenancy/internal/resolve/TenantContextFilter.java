package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.shared.web.PathTricks;
import cloud.aulasvirtuales.lms.shared.web.TrustedProxyResolver;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Class: TenantContextFilter
 *
 * First step of each request: resolves the institution by host (the real one, via {@link TrustedProxyResolver}) and sets it in
 * {@code TenantContext} and in the log MDC; it always clears them at the end. A platform host sets the platform
 * context; an unknown host (or one of an inactive institution) answers 404 {@code TENANT_NOT_FOUND} without reaching the controller. It does not
 * act on {@code /actuator}, {@code /internal/} or {@code /api/webhooks/}: webhooks arrive at the API host and resolve the
 * institution themselves. Nor on public files ({@code /api/public/files/}) and backend-delivered SCORM ({@code /api/dev/scorm/}),
 * which the browser requests on the API host and on the content host: the key or the signed token carries the institution (see
 * {@link #isTenantless}). Reads of the public certificate verification also resolve suspended institutions.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class TenantContextFilter extends OncePerRequestFilter {

    /**
     * Constant: VERIFICATION_PREFIX
     *
     * Public certificate verification: the only route that also resolves a suspended institution (front C spec §10).
     */
    static final String VERIFICATION_PREFIX = "/api/public/certificates/";

    /** Public files served by the backend: the key ({@code t/<tenant>/pub/...}) carries the institution. */
    static final String PUBLIC_FILES_PREFIX = "/api/public/files/";

    /** SCORM content delivered by the backend: the signed token carries the institution, and the controller checks the host. */
    static final String DEV_SCORM_PREFIX = "/api/dev/scorm/";

    private final TenantLookup lookup;
    private final ProblemAdvice problems;
    private final TrustedProxyResolver proxy;

    public TenantContextFilter(TenantLookup lookup, ProblemAdvice problems, TrustedProxyResolver proxy) {
        this.lookup = lookup;
        this.problems = problems;
        this.proxy = proxy;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String p = request.getRequestURI();
        // Webhooks arrive at the API host (api.<domain>), which is neither a platform host nor an institution one: they resolve the
        // institution themselves (video service: media_video_tenant_by_provider) instead of by host.
        return p.startsWith("/actuator") || p.startsWith("/internal/") || p.startsWith("/api/webhooks/") || isTenantless(p);
    }

    /**
     * Function: isTenantless
     *
     * Is it a route that resolves its institution without the host? The path is examined as it arrived (undecoded) and a tricked
     * path never is: public file keys have no percent sign at all ({@link PathTricks}); SCORM file paths may carry percent-encoded
     * names, so there only dot segments, {@code ;}, {@code \}, {@code //} and an encoded dot, slash or backslash count as tricks.
     */
    static boolean isTenantless(String rawUri) {
        if (rawUri == null) return false;
        if (rawUri.startsWith(PUBLIC_FILES_PREFIX)) return !PathTricks.isTrick(rawUri);
        if (!rawUri.startsWith(DEV_SCORM_PREFIX)) return false;
        String lower = rawUri.toLowerCase(Locale.ROOT);
        if (lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")) return false;
        return !PathTricks.isTrick(rawUri.replace('%', '_'));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String host = HostNormalizer.normalize(proxy.host(request));
        try {
            if (lookup.isPlatformHost(host)) {
                TenantContext.set(TenantContext.PLATFORM);
                MDC.put("tenant", "platform");
            } else {
                Optional<UUID> tenantId = isVerification(request) ? lookup.resolveHostForVerification(host) : lookup.resolveHost(host);
                if (tenantId.isEmpty()) {
                    problems.write(response, problems.problem(ErrorCode.TENANT_NOT_FOUND, host));
                    return;
                }
                TenantContext.set(tenantId.get());
                MDC.put("tenant", tenantId.get().toString());
            }
            chain.doFilter(request, response);
        } finally {
            TenantContext.clear();
            MDC.remove("tenant");
        }
    }

    /**
     * Function: isVerification
     *
     * Is it a read (GET or HEAD) of the public verification? The path is examined as it arrived (undecoded): with path tricks
     * ({@link PathTricks}) it never is, so that it does not open another route of a suspended institution.
     */
    static boolean isVerification(HttpServletRequest request) {
        String method = request.getMethod();
        if (!"GET".equals(method) && !"HEAD".equals(method)) return false;
        String p = request.getRequestURI();
        return p != null && p.startsWith(VERIFICATION_PREFIX) && !PathTricks.isTrick(p);
    }
}
