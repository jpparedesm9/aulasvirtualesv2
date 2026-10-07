package cloud.aulasvirtuales.lms.auth.internal.security;

import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import cloud.aulasvirtuales.lms.shared.web.ProxyProperties;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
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
    private final Cache<String, AtomicInteger> counters = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(1)).maximumSize(200_000).build();
    private final ProblemAdvice problems;
    private final int trustedHops;

    public RateLimitFilter(ProblemAdvice problems, RateLimitProperties props, ProxyProperties proxy) {
        this.problems = problems;
        this.trustedHops = proxy.trustedHops();
        this.limits = Map.of(
                "/api/auth/login", props.loginPerMinute(),
                "/api/auth/refresh", props.refreshPerMinute(),
                "/api/public/registrations", props.registrationsPerMinute(),
                "/api/auth/password-reset/request", props.passwordResetPerMinute());
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || !limits.containsKey(path(request));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String path = path(req);
        String key = path + "|" + clientIp(req, trustedHops);
        int count = counters.get(key, k -> new AtomicInteger()).incrementAndGet();
        if (count > limits.get(path)) {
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
        if (trustedHops <= 0) return req.getRemoteAddr();
        Enumeration<String> headers = req.getHeaders("X-Forwarded-For");
        List<String> chain = new ArrayList<>();
        while (headers != null && headers.hasMoreElements()) {
            for (String part : headers.nextElement().split(",")) {
                String ip = part.trim();
                if (!ip.isEmpty()) chain.add(ip);
            }
        }
        int idx = chain.size() - trustedHops;
        return idx >= 0 ? chain.get(idx) : req.getRemoteAddr();
    }
}
