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
 * Límite de peticiones por minuto y por IP para las rutas caras o abusables (login, refresh, registro, recuperación de contraseña, SSO,
 * pruebas de ajustes de plataforma, checkout, webhooks, subidas de vídeo, búsqueda en vídeos, feed de calendario, verificación pública de
 * certificados, lecturas públicas de la portada y el inicio de intentos de cuestionario). Responde 429 {@code RATE_LIMITED} con
 * {@code Retry-After: 60}. La IP viene de {@link TrustedProxyResolver}, el path se normaliza antes de buscar la ruta (para que no se eluda
 * con codificaciones) y las rutas con identificador cuentan por plantilla, no por path. Tres rutas (login y los webhooks de PayPal y
 * PagoPlux) gastan cupo solo con respuestas 4xx. Los contadores viven en memoria de cada instancia (ventana de 1 minuto): con varias
 * réplicas el tope efectivo es por réplica.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class RateLimitFilter extends OncePerRequestFilter {

    /** path exacto → peticiones por minuto y por IP (por instancia; con clúster pasar a Redis). */
    private final Map<String, Integer> limits;
    private final int videoUploadsPerMinute;
    private final int publicSitePerMinute;
    private final int calendarFeedPerMinute;
    private final int certificateVerifyPerMinute;
    private final int quizAttemptStartPerMinute;
    /**
     * Rutas con identificador: la clave de contador es la plantilla (no el path), de modo que cambiar de curso no reinicia
     * el límite. Cada llamada a video-uploads crea un objeto en Bunny (por defecto 30 por minuto e IP).
     */
    private static final Pattern VIDEO_UPLOADS = Pattern.compile("^/api/tenant/courses/[^/]+/material/video-uploads$");
    private static final String VIDEO_UPLOADS_KEY = "/api/tenant/courses/{courseId}/material/video-uploads";
    /** Pedir la transcripción de un vídeo: cada una puede costar un análisis; mismo tope por minuto e IP que video-uploads, contador propio. */
    private static final Pattern KNOWLEDGE_REQUEST = Pattern.compile("^/api/tenant/items/[^/]+/knowledge/request$");
    private static final String KNOWLEDGE_REQUEST_KEY = "/api/tenant/items/{itemId}/knowledge/request";
    /** Búsqueda por significado en los vídeos del curso (GET y HEAD): cada una puede costar un embedding; 30 por minuto e IP en todos los cursos. */
    private static final Pattern VIDEO_SEARCH = Pattern.compile("^/api/tenant/courses/[^/]+/videos/search$");
    private static final String VIDEO_SEARCH_KEY = "GET /api/tenant/courses/{courseId}/videos/search";
    static final int VIDEO_SEARCH_PER_MINUTE = 30;
    /**
     * Empezar un intento de cuestionario (POST): un contador por IP para todos los cursos y cuestionarios (la clave es la plantilla). Solo
     * un techo contra inundaciones (2000 por defecto): detrás de la IP de un colegio empiezan aulas enteras a la vez, y las claves de
     * acceso equivocadas se frenan por persona y cuestionario (QuizPasswordThrottle).
     */
    private static final Pattern QUIZ_ATTEMPT_START = Pattern.compile("^/api/tenant/courses/[^/]+/quizzes/[^/]+/attempts$");
    private static final String QUIZ_ATTEMPT_START_KEY = "POST /api/tenant/courses/{courseId}/quizzes/{itemId}/attempts";
    /** Lecturas públicas de la portada y del mantenimiento: un solo contador por IP para todo el prefijo (solo GET). */
    private static final String PUBLIC_SITE_PREFIX = "/api/public/site/";
    private static final String PUBLIC_SITE_KEY = PUBLIC_SITE_PREFIX + "*";
    /** Oferta pública de la membresía (GET): consulta la oferta, el plan y los cursos visibles; mismo cupo que la portada, contador propio. */
    private static final String PUBLIC_MEMBERSHIP = "/api/public/membership";
    private static final String PUBLIC_MEMBERSHIP_KEY = "GET " + PUBLIC_MEMBERSHIP;
    /**
     * Feed de suscripción al calendario (GET, y HEAD, que Spring sirve con el mismo handler y la misma consulta): un contador por IP para
     * todo el prefijo; la clave es la plantilla, nunca el path (lleva el token).
     */
    private static final String CALENDAR_FEED_PREFIX = "/api/public/calendar/feed/";
    private static final String CALENDAR_FEED_KEY = "GET " + CALENDAR_FEED_PREFIX + "*";
    /**
     * Verificación pública de certificados (GET y HEAD, ficha y PDF): un contador por IP para todo el prefijo, para que nadie recorra
     * códigos; la clave es la plantilla, nunca el path (lleva el código).
     */
    private static final String CERTIFICATE_VERIFY_PREFIX = "/api/public/certificates/";
    private static final String CERTIFICATE_VERIFY_KEY = "GET " + CERTIFICATE_VERIFY_PREFIX + "*";
    /**
     * Rutas cuyo tope cuenta solo las peticiones rechazadas (ver {@link #withFailureBudget}): el ingreso con contraseña
     * ({@code login-per-minute}) y los webhooks de PayPal y de PagoPlux (60 por IP y minuto cada uno).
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
        this.limits = Map.ofEntries(
                Map.entry("/api/auth/login", props.loginPerMinute()),
                Map.entry("/api/auth/refresh", props.refreshPerMinute()),
                Map.entry("/api/public/registrations", props.registrationsPerMinute()),
                Map.entry("/api/auth/password-reset/request", props.passwordResetPerMinute()),
                // Ingreso con Google y Microsoft: holgado (un aula entera tras una sola IP pulsa a la vez); el flujo ya es de un solo uso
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
                // Checkout de PayPal: crea una suscripción en PayPal por llamada
                Map.entry("/api/tenant/billing/checkout", props.checkoutPerMinute()),
                // Alta pública de miembros: crea una cuenta y una suscripción de PayPal por llamada (cobros B)
                Map.entry("/api/public/membership/join", props.membershipJoinPerMinute()),
                Map.entry("/api/public/membership/return", props.membershipPublicPerMinute()),
                Map.entry("/api/public/membership/confirm", props.membershipPublicPerMinute()),
                // Alta con sesión: crea una suscripción de PayPal, como el checkout
                Map.entry("/api/tenant/membership/join", props.checkoutPerMinute()),
                // «Renovar» con PagoPlux: puede crear una suscripción PENDING por llamada (sin llamada remota)
                Map.entry("/api/tenant/membership/me/renew", 20),
                // Pedidos de PagoPlux (con sesión y público): cada llamada cotiza con el consumidor del propósito y guarda un pedido
                Map.entry("/api/tenant/pagoplux/intents", 20),
                Map.entry("/api/public/pagoplux/intents", 20),
                // Reclamo del id_transaccion (ruta exacta, sin variable de ruta, para poder limitarla aquí)
                Map.entry("/api/public/pagoplux/claim", 30),
                // Solicitud de retiro: además del límite por institución y día (WithdrawalService), un tope por IP.
                // Solo cuenta el POST de la ruta exacta: el historial (GET) y /{id}/cancel no se limitan aquí.
                Map.entry("/api/tenant/withdrawals", props.withdrawalRequestPerMinute()),
                // Webhook de Bunny: holgado frente a las ráfagas legítimas (varios avisos por vídeo), pero acota el abuso por IP
                Map.entry("/api/webhooks/bunny-stream", 300),
                // Webhook del servicio de vídeo: mismo criterio que el de Bunny
                Map.entry("/api/webhooks/video-service", 300),
                // Webhook de RealtimeKit: mismo criterio (varios avisos por reunión y grabación)
                Map.entry("/api/webhooks/realtimekit", 300),
                // Webhook de PayPal: cada llamada cuesta una verificación contra PayPal; el tráfico legítimo es de unas pocas por minuto
                Map.entry("/api/webhooks/paypal", 60),
                // Webhook de PagoPlux: lo legítimo (200, también la cuarentena de un aviso autenticado e ilegible) no gasta cupo; los rechazos
                // de credencial (401) se frenan a 60 por IP y minuto
                Map.entry("/api/webhooks/pagoplux", 60));
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return routeKey(request.getMethod(), path(request)) == null;
    }

    /**
     * Function: routeKey
     *
     * Clave de límite de la ruta (el path exacto o la plantilla de una ruta con id), o nulo si no está limitada.
     */
    private String routeKey(String method, String path) {
        if (("GET".equals(method) || "HEAD".equals(method)) && path.startsWith(CALENDAR_FEED_PREFIX)) return CALENDAR_FEED_KEY;
        if (("GET".equals(method) || "HEAD".equals(method)) && path.startsWith(CERTIFICATE_VERIFY_PREFIX)) return CERTIFICATE_VERIFY_KEY;
        // HEAD entra por el mismo @GetMapping (búsqueda y embed completos): cuenta en el mismo contador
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
     * Solo gasta cupo lo rechazado (respuesta 4xx); los éxitos y los errores del servidor no.
     *
     * - Ingreso con contraseña (clave equivocada, cuenta bloqueada o suspendida, cuerpo inválido): detrás de la IP de un colegio entra
     *   un aula entera a la vez y casi todos aciertan; con un tope sobre todos los intentos, los primeros 20 dejaban fuera al resto. El
     *   reparto de claves en masa sigue frenado (solo produce fallos) y cada cuenta tiene además su propio bloqueo.
     * - Webhook de PayPal (firma inválida, cuerpo ilegible): PayPal cobra las renovaciones a la vez (por fecha, a las 10:00 UTC) y
     *   entrega ráfagas desde pocas IP; un tope sobre todo devolvía 429 a avisos legítimos (PayPal reintenta, pero se retrasan). Cada aviso
     *   falso cuesta una verificación contra PayPal: ese abuso sigue acotado.
     * - Webhook de PagoPlux (credencial inválida): avisa cada pago al instante y varios a la vez desde pocas IP; los avisos aceptados
     *   (200, también los autenticados con cuerpo ilegible, que van a cuarentena) y los fallos del servidor (500, que PagoPlux reintenta)
     *   no gastan cupo, solo los rechazos 4xx.
     *
     * Con peticiones simultáneas el tope puede pasarse en las que ya estaban en curso: es un freno, no un contador exacto.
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
     * Path decodificado y normalizado dentro de la aplicación: evita eludir el límite con %6Cogin, ;jsessionid, etc.
     */
    private static String path(HttpServletRequest req) {
        return UrlPathHelper.defaultInstance.getPathWithinApplication(req);
    }

    /**
     * Function: clientIp
     *
     * IP del cliente tras {@code trustedHops} proxies de confianza. Cada proxy añade (a la derecha) la IP de quien le
     * habló, así que solo las últimas {@code trustedHops} entradas de X-Forwarded-For son fiables: se toma la de índice
     * {@code size - trustedHops}. Con 0 saltos, o si la cabecera es más corta de lo esperado, se usa la IP del socket.
     * Delega en {@link TrustedProxyResolver#clientIpByHops(HttpServletRequest, int)}.
     *
     * Parameters:
     *
     *    req         - Petición entrante.
     *    trustedHops - Número de proxies de confianza.
     *
     * Returns:
     *
     *    La IP del cliente.
     */
    public static String clientIp(HttpServletRequest req, int trustedHops) {
        return TrustedProxyResolver.clientIpByHops(req, trustedHops);
    }
}
