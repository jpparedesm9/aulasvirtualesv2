package cloud.aulasvirtuales.lms.ai.internal.resilience;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Breaker por réplica y modelo: ventana deslizante de 20 llamadas, abre al 50 % de fallos, 30 s abierto, una prueba al cerrar.
 * La prueba concedida caduca a los 30 s: si nunca se registra su resultado (excepción, interrupción), se concede una nueva
 * en lugar de dejar el modelo bloqueado para siempre.
 */
@Component
public class AiCircuitBreaker {

    static final int WINDOW = 20;
    static final int MIN_SAMPLES = 5;
    static final int FAILURE_PCT = 50;
    static final Duration OPEN = Duration.ofSeconds(30);

    private static final class State {
        final boolean[] ring = new boolean[WINDOW];   // true = fallo
        int next;
        int count;
        Instant openUntil;
        Instant probeUntil;   // no null mientras hay una prueba concedida sin resultado

        synchronized boolean allows(Instant now) {
            if (openUntil == null) return true;
            if (now.isBefore(openUntil)) return false;
            if (probeUntil != null && now.isBefore(probeUntil)) return false;
            probeUntil = now.plus(OPEN);
            return true;
        }

        synchronized void record(boolean ok, Instant now) {
            if (probeUntil != null) {
                probeUntil = null;
                if (ok) { openUntil = null; count = 0; next = 0; return; }
                openUntil = now.plus(OPEN);
                return;
            }
            ring[next] = !ok;
            next = (next + 1) % WINDOW;
            count = Math.min(WINDOW, count + 1);
            if (count < MIN_SAMPLES) return;
            int failures = 0;
            for (int i = 0; i < count; i++) if (ring[i]) failures++;
            if (failures * 100 >= FAILURE_PCT * count) {
                openUntil = now.plus(OPEN);
                count = 0;
                next = 0;
                java.util.Arrays.fill(ring, false);
            }
        }

        synchronized boolean isOpen(Instant now) { return openUntil != null && now.isBefore(openUntil); }
    }

    private final Clock clock;
    private final Map<String, State> states = new ConcurrentHashMap<>();

    @Autowired
    public AiCircuitBreaker() { this(Clock.systemUTC()); }

    public AiCircuitBreaker(Clock clock) { this.clock = clock; }

    public boolean allows(String modelKey) { return state(modelKey).allows(clock.instant()); }

    public void record(String modelKey, boolean ok) { state(modelKey).record(ok, clock.instant()); }

    public boolean isOpen(String modelKey) { return state(modelKey).isOpen(clock.instant()); }

    public void reset(String modelKey) { states.remove(modelKey); }

    private State state(String key) { return states.computeIfAbsent(key, k -> new State()); }
}
