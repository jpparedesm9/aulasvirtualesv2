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
 * Primer paso de cada petición: resuelve la institución por el host (el real, vía {@link TrustedProxyResolver}) y la fija en
 * {@code TenantContext} y en el MDC de los registros; siempre las limpia al terminar. Un host de plataforma fija el contexto de
 * plataforma; un host desconocido (o de una institución no activa) responde 404 {@code TENANT_NOT_FOUND} sin llegar al controlador. No
 * actúa sobre {@code /actuator}, {@code /internal/} ni {@code /api/webhooks/}: los webhooks llegan al host de la API y resuelven la
 * institución por sí mismos. Las lecturas de la verificación pública de certificados también resuelven instituciones suspendidas.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class TenantContextFilter extends OncePerRequestFilter {

    /**
     * Constant: VERIFICATION_PREFIX
     *
     * Verificación pública de certificados: la única ruta que también resuelve una institución suspendida (spec frente C §10).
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
        // Los webhooks llegan al host de la API (api.<dominio>), que no es de plataforma ni de institución: resuelven la
        // institución por sí mismos (Bunny: media_video_tenant) en lugar de por el host.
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
     * ¿Es una lectura (GET o HEAD) de la verificación pública? Se mira la ruta tal como llegó (sin decodificar): con trucos de ruta
     * ({@link PathTricks}) nunca lo es, para que no abra otra ruta de una institución suspendida.
     */
    static boolean isVerification(HttpServletRequest request) {
        String method = request.getMethod();
        if (!"GET".equals(method) && !"HEAD".equals(method)) return false;
        String p = request.getRequestURI();
        return p != null && p.startsWith(VERIFICATION_PREFIX) && !PathTricks.isTrick(p);
    }
}
