package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Freno de la clave de acceso de un cuestionario, por persona y cuestionario (no por IP: un colegio entero comparte una). Solo cuentan
 * los fallos ({@code QUIZ_PASSWORD}); con {@link #MAX_FAILURES} en la última {@link #WINDOW}, los siguientes intentos de empezar —también
 * con la clave buena— reciben 429 {@code RATE_LIMITED} con {@code retryAfterSeconds} (y la cabecera {@code Retry-After}) hasta que el
 * fallo más antiguo sale de la ventana. Un acierto no gasta cupo. En memoria y por réplica (como el contador por IP de
 * {@code RateLimitFilter}): con N réplicas el tope efectivo es N × 10 por minuto; sin escrituras en la base.
 */
@Component
class QuizPasswordThrottle {

    static final int MAX_FAILURES = 10;
    static final Duration WINDOW = Duration.ofMinutes(1);

    private record Key(UUID tenantId, UUID userId, UUID itemId) { }

    private final Cache<Key, Deque<Instant>> failures = Caffeine.newBuilder()
            .expireAfterAccess(WINDOW.multipliedBy(2)).maximumSize(100_000).build();
    private final InstantSource clock;

    @Autowired
    QuizPasswordThrottle() { this(InstantSource.system()); }

    QuizPasswordThrottle(InstantSource clock) { this.clock = clock; }

    /** Antes de mirar la clave: si esa persona agotó los fallos de ese cuestionario en la última ventana, 429. */
    void check(UUID tenantId, UUID userId, UUID itemId) {
        Deque<Instant> recent = failures.getIfPresent(new Key(tenantId, userId, itemId));
        if (recent == null) return;
        Instant now = clock.instant();
        synchronized (recent) {
            prune(recent, now);
            if (recent.size() < MAX_FAILURES) return;
            long wait = Duration.between(now, recent.peekFirst().plus(WINDOW)).toMillis();
            long seconds = Math.max(1, (wait + 999) / 1000);
            throw new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", seconds);
        }
    }

    /** Una clave equivocada. */
    void failed(UUID tenantId, UUID userId, UUID itemId) {
        Deque<Instant> recent = failures.get(new Key(tenantId, userId, itemId), k -> new ArrayDeque<>());
        Instant now = clock.instant();
        synchronized (recent) {
            prune(recent, now);
            recent.addLast(now);
            while (recent.size() > MAX_FAILURES) recent.removeFirst();
        }
    }

    private static void prune(Deque<Instant> recent, Instant now) {
        Instant from = now.minus(WINDOW);
        while (!recent.isEmpty() && !recent.peekFirst().isAfter(from)) recent.removeFirst();
    }
}
