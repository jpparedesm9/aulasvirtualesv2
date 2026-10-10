package cloud.aulasvirtuales.lms.site.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.site.SiteMaintenanceState;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.ProblemDetail;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Modo mantenimiento (spec §6): mientras la institución esté en mantenimiento, la API autenticada responde 503
 * {@code application/problem+json} con {@code code=MAINTENANCE} y {@code Retry-After}. Se registra detrás de la cadena de
 * Spring Security (ver {@link MaintenanceConfig}) para ver al principal, y dentro de {@code TenantContextFilter} para ver la
 * institución. No actúa sobre rutas públicas ni de sesión, sesiones de plataforma, usuarios con
 * {@code tenant:maintenance:bypass} ni peticiones sin institución.
 */
public class MaintenanceFilter extends OncePerRequestFilter {

    public static final String BYPASS = "tenant:maintenance:bypass";
    static final long DEFAULT_RETRY_SECONDS = 300;

    private final MaintenanceService maintenance;
    private final Permissions permissions;
    private final ProblemAdvice problems;

    public MaintenanceFilter(MaintenanceService maintenance, Permissions permissions, ProblemAdvice problems) {
        this.maintenance = maintenance;
        this.permissions = permissions;
        this.problems = problems;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String p = request.getRequestURI();
        if (p == null || isTrick(p)) return false;      // un prefijo exento nunca cubre una ruta con trucos: se evalúa el mantenimiento
        return p.startsWith("/api/public/") || p.startsWith("/api/auth/") || p.equals("/actuator") || p.startsWith("/actuator/")
                || p.startsWith("/.well-known/") || p.startsWith("/internal/") || p.startsWith("/api/webhooks/");
    }

    /** Segmentos de punto, parámetros de ruta ({@code ;}), codificación porcentual, barras dobles o invertidas: ninguna ruta exenta legítima las usa. */
    private static boolean isTrick(String p) {
        if (p.indexOf(';') >= 0 || p.indexOf('%') >= 0 || p.indexOf('\\') >= 0 || p.contains("//")) return true;
        for (String segment : p.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) return true;
        }
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<UUID> tenant = TenantContext.current();
        Optional<AuthenticatedPrincipal> principal = AuthenticatedPrincipal.find();
        if (tenant.isEmpty() || tenant.get().equals(TenantContext.PLATFORM) || principal.isEmpty()
                || principal.get().kind() == AuthenticatedPrincipal.Kind.PLATFORM) {
            chain.doFilter(request, response);
            return;
        }
        if (!maintenance.isActive(tenant.get())) {      // camino caliente: sin textos ni idiomas ni permisos
            chain.doFilter(request, response);
            return;
        }
        String language = request.getHeader("Accept-Language") == null ? null : request.getLocale().getLanguage();
        SiteMaintenanceState state = maintenance.stateCached(tenant.get(), language);
        if (!state.active() || permissions.has(principal.get().userId(), BYPASS)) {
            chain.doFilter(request, response);
            return;
        }
        ProblemDetail pd = problems.problem(ErrorCode.MAINTENANCE);
        pd.setTitle(state.title());
        pd.setDetail(state.message());
        response.setHeader("Retry-After", Long.toString(retryAfter(state.endsAt())));
        response.setHeader("Cache-Control", "no-store");
        problems.write(response, pd);
    }

    static long retryAfter(Instant endsAt) {
        if (endsAt == null) return DEFAULT_RETRY_SECONDS;
        return Math.max(1, Duration.between(Instant.now(), endsAt).toSeconds());
    }
}
