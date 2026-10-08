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

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class RateLimitFilter extends OncePerRequestFilter {

    /** path exacto → peticiones por minuto y por IP (por instancia; con clúster pasar a Redis). */
    private final Map<String, Integer> limits;
    private final int videoUploadsPerMinute;
    /**
     * Rutas con identificador: la clave de contador es la plantilla (no el path), de modo que cambiar de curso no reinicia
     * el límite. Cada llamada a video-uploads crea un objeto en Bunny (por defecto 30 por minuto e IP).
     */
    private static final Pattern VIDEO_UPLOADS = Pattern.compile("^/api/tenant/courses/[^/]+/material/video-uploads$");
    private static final String VIDEO_UPLOADS_KEY = "/api/tenant/courses/{courseId}/material/video-uploads";

    private final Cache<String, AtomicInteger> counters = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(1)).maximumSize(200_000).build();
    private final ProblemAdvice problems;
    private final TrustedProxyResolver proxy;

    public RateLimitFilter(ProblemAdvice problems, RateLimitProperties props, TrustedProxyResolver proxy) {
        this.problems = problems;
        this.proxy = proxy;
        this.videoUploadsPerMinute = props.videoUploadsPerMinute();
        this.limits = Map.of(
                "/api/auth/login", props.loginPerMinute(),
                "/api/auth/refresh", props.refreshPerMinute(),
                "/api/public/registrations", props.registrationsPerMinute(),
                "/api/auth/password-reset/request", props.passwordResetPerMinute(),
                "/api/platform/settings/storage/test", 10,
                "/api/platform/settings/storage/prepare", 10,
                "/api/platform/settings/bunny/test", 10,
                // Webhook de Bunny: holgado frente a las ráfagas legítimas (varios avisos por vídeo), pero acota el abuso por IP
                "/api/webhooks/bunny-stream", 300);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || routeKey(path(request)) == null;
    }

    /** Clave de límite de la ruta (el path exacto o la plantilla de una ruta con id), o nulo si no está limitada. */
    private String routeKey(String path) {
        if (limits.containsKey(path)) return path;
        return VIDEO_UPLOADS.matcher(path).matches() ? VIDEO_UPLOADS_KEY : null;
    }

    private int limitOf(String key) {
        return VIDEO_UPLOADS_KEY.equals(key) ? videoUploadsPerMinute : limits.get(key);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String route = routeKey(path(req));
        String key = route + "|" + proxy.clientIp(req);
        int count = counters.get(key, k -> new AtomicInteger()).incrementAndGet();
        if (count > limitOf(route)) {
            ProblemDetail pd = problems.problem(ErrorCode.RATE_LIMITED);
            res.setHeader("Retry-After", "60");
            problems.write(res, pd);
            return;
        }
        chain.doFilter(req, res);
    }

    /** Path decodificado y normalizado dentro de la aplicación: evita eludir el límite con %6Cogin, ;jsessionid, etc. */
    private static String path(HttpServletRequest req) {
        return UrlPathHelper.defaultInstance.getPathWithinApplication(req);
    }

    /**
     * IP del cliente tras {@code trustedHops} proxies de confianza. Cada proxy añade (a la derecha) la IP de quien le
     * habló, así que solo las últimas {@code trustedHops} entradas de X-Forwarded-For son fiables: se toma la de índice
     * {@code size - trustedHops}. Con 0 saltos, o si la cabecera es más corta de lo esperado, se usa la IP del socket.
     */
    public static String clientIp(HttpServletRequest req, int trustedHops) {
        return TrustedProxyResolver.clientIpByHops(req, trustedHops);
    }
}
