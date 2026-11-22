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
 * institution themselves. Reads of the public certificate verification also resolve suspended institutions.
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
        // institution themselves (Bunny: media_video_tenant) instead of by host.
        return p.startsWith("/actuator") || p.startsWith("/internal/") || p.startsWith("/api/webhooks/");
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
