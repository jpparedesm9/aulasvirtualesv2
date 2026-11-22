package cloud.aulasvirtuales.lms.ai.internal.capacity;

import cloud.aulasvirtuales.lms.ai.internal.provider.AiProperties;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Class: AiCapacity
 *
 * Cupo en dos niveles: semáforo local justo (acota los hilos que tocan la BD a ≤ cap por réplica, sin conexión mientras esperan)
 * y lease global en Postgres. Sin cupo global, el hilo se aparca hasta un NOTIFY o 1 s (sondeo de seguridad) y reintenta hasta
 * agotar maxWait.
 *
 * Pista de saturación (solo de este proceso, nunca autoritativa): cuando Postgres dice «no hay cupo» se recuerda la
 * generación del oyente de ese modelo; mientras no cambie (nadie liberó, aquí ni en otra réplica vía NOTIFY) y durante
 * {@link #SATURATION_HINT_MS} como mucho, {@link #looksSaturated} es true y un intento sin espera ({@code maxWait = ZERO}) no
 * abre una transacción para volver a descubrirlo. Aparte, {@link #markCooling} enfría un modelo que respondió 429 con
 * Retry-After (límite de tokens/minuto del proveedor, que el cupo de concurrencia no modela): ese enfriamiento no lo borra una
 * liberación y caduca solo, con tope {@link #MAX_COOLING}.
 */
@Component
public class AiCapacity {

    private static final Logger log = LoggerFactory.getLogger(AiCapacity.class);
    public static final long SAFETY_POLL_MS = 1000;
    static final long SATURATION_HINT_MS = 500;
    public static final Duration MAX_COOLING = Duration.ofSeconds(30);

    /**
     * Class: Permit
     *
     * Permiso de cupo obtenido con {@link #acquire}: encierra el permiso del semáforo local y el lease global. Se usa con
     * try-with-resources; cerrarlo más de una vez es inofensivo.
     */
    public final class Permit implements AutoCloseable {
        private final String modelKey;
        private final UUID leaseId;
        private final Semaphore local;
        private final long waitedMs;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private Permit(String modelKey, UUID leaseId, Semaphore local, long waitedMs) {
            this.modelKey = modelKey;
            this.leaseId = leaseId;
            this.local = local;
            this.waitedMs = waitedMs;
        }

        public long waitedMs() { return waitedMs; }

        /**
         * Function: close
         *
         * Libera el lease y el permiso local, y despierta a quien espera ese modelo. Nunca lanza: la llamada al proveedor ya se hizo
         * (y se pagó). Si la BD falla al liberar, el lease caduca por su TTL; el permiso local se devuelve siempre.
         */
        @Override
        public void close() {
            if (!released.compareAndSet(false, true)) return;
            try {
                leases.release(leaseId, modelKey);
            } catch (RuntimeException e) {
                log.warn("IA no se pudo liberar el lease de {} ({}); caducará por TTL", modelKey, e.getClass().getSimpleName());
            } finally {
                local.release();
                listener.wake(modelKey);
            }
        }
    }

    private record Local(Semaphore sem, int size) { }

    /** «Postgres dijo lleno» con la generación vista antes de preguntar; vale hasta {@code untilNanos} o hasta que la generación cambie. */
    private record Saturation(long generation, long untilNanos) { }

    private final AiLeases leases;
    private final AiLeaseListener listener;
    private final int cap;
    private final Duration leaseTtl;
    private final Map<String, Local> locals = new ConcurrentHashMap<>();
    private final Map<String, Saturation> saturated = new ConcurrentHashMap<>();
    private final Map<String, Long> coolingUntil = new ConcurrentHashMap<>();

    @Autowired
    public AiCapacity(AiLeases leases, AiLeaseListener listener, AiProperties props) {
        this(leases, listener, props, Duration.ofSeconds(65));
    }

    AiCapacity(AiLeases leases, AiLeaseListener listener, AiProperties props, Duration leaseTtl) {
        this.leases = leases;
        this.listener = listener;
        this.cap = props.maxPermitsCap();
        this.leaseTtl = leaseTtl;
    }

    /**
     * Function: acquire
     *
     * Pide cupo para un modelo. No llamar dentro de una transacción abierta: el lease usa su propia conexión y el llamador
     * retendría dos del pool. Lease con el TTL por defecto (65 s); el gateway usa la variante con {@code ttl} derivado del plazo
     * del proveedor.
     *
     * Returns:
     *
     *    Permiso, o null si no hubo cupo dentro de {@code maxWait} (ZERO = un intento inmediato, que no toca la BD si
     *    {@link #looksSaturated} ya dice que no hay cupo).
     */
    public Permit acquire(String modelKey, int modelCap, Duration maxWait) throws InterruptedException {
        return acquire(modelKey, modelCap, maxWait, leaseTtl);
    }

    public Permit acquire(String modelKey, int modelCap, Duration maxWait, Duration ttl) throws InterruptedException {
        int n = Math.max(1, Math.min(modelCap, cap));
        // Se rehace si el cupo cambió: en la app pública nadie llama a reset() (lo hace el portal, otro proceso). Los permisos
        // tomados del semáforo viejo siguen liberándose sobre él.
        Local local = locals.compute(modelKey, (k, l) -> l == null || l.size() != n ? new Local(new Semaphore(n, true), n) : l);
        long t0 = System.nanoTime();
        long deadline = t0 + maxWait.toNanos();
        if (!local.sem().tryAcquire(Math.max(0, maxWait.toMillis()), TimeUnit.MILLISECONDS)) return null;
        boolean ok = false;
        try {
            // Se mira con el permiso local en la mano: quien lo consiguió antes que la pista existiera ya la dejó escrita al soltarlo.
            if (maxWait.isZero() && looksSaturated(modelKey)) return null;
            while (true) {
                long seen = listener.generation(modelKey);   // antes del intento: un aviso posterior no se pierde
                UUID lease = leases.tryAcquire(modelKey, n, ttl);
                if (lease != null) {
                    saturated.remove(modelKey);
                    ok = true;
                    return new Permit(modelKey, lease, local.sem(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
                }
                saturated.put(modelKey, new Saturation(seen, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SATURATION_HINT_MS)));
                long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remainingMs <= 0) return null;
                listener.await(modelKey, seen, Math.min(remainingMs, SAFETY_POLL_MS));
            }
        } finally {
            if (!ok) local.sem().release();
        }
    }

    /**
     * Function: looksSaturated
     *
     * Pista local, sin tocar la BD: true si hace menos de {@link #SATURATION_HINT_MS} Postgres dijo que no había cupo y desde
     * entonces nadie liberó ese modelo (misma generación del oyente), o si el modelo está enfriándose tras un 429. Nunca bloquea:
     * solo sirve para saltar el modelo en la pasada de desborde.
     */
    public boolean looksSaturated(String modelKey) {
        long now = System.nanoTime();
        Long cool = coolingUntil.get(modelKey);
        if (cool != null) {
            if (now - cool < 0) return true;
            coolingUntil.remove(modelKey, cool);
        }
        Saturation s = saturated.get(modelKey);
        if (s == null) return false;
        if (now - s.untilNanos() < 0 && s.generation() == listener.generation(modelKey)) return true;
        saturated.remove(modelKey, s);
        return false;
    }

    /**
     * Function: markCooling
     *
     * El proveedor pidió esperar (429 + Retry-After): no se le envía nada desde esta réplica durante {@code d}, con tope de 30 s.
     */
    public void markCooling(String modelKey, Duration d) {
        if (d == null || d.isNegative() || d.isZero()) return;
        long until = System.nanoTime() + Math.min(d.toNanos(), MAX_COOLING.toNanos());
        coolingUntil.merge(modelKey, until, (a, b) -> b - a > 0 ? b : a);
    }

    /**
     * Function: isCooling
     *
     * true mientras dura un {@link #markCooling}: el proveedor pidió esperar (no basta con que alguien libere cupo).
     */
    public boolean isCooling(String modelKey) { return coolingRemaining(modelKey).isPositive(); }

    /** Lo que le queda de enfriamiento al modelo (ZERO si no está enfriándose). */
    Duration coolingRemaining(String modelKey) {
        Long until = coolingUntil.get(modelKey);
        long left = until == null ? 0 : until - System.nanoTime();
        return left > 0 ? Duration.ofNanos(left) : Duration.ZERO;
    }

    /** Generación del oyente para ese modelo; tomarla ANTES de intentar y pasarla a {@link #awaitRelease}. */
    public long generation(String modelKey) { return listener.generation(modelKey); }

    /**
     * Function: awaitRelease
     *
     * Aparca el hilo hasta que se libere cupo en cualquiera de esos modelos (desde la generación vista) o venza {@code millis};
     * sin conexión a la BD mientras espera.
     *
     * Returns:
     *
     *    true si hubo una liberación.
     */
    public boolean awaitRelease(Map<String, Long> seenGenerations, long millis) throws InterruptedException {
        return listener.awaitAny(seenGenerations, millis);
    }

    /**
     * Function: reset
     *
     * Olvida el semáforo local (el catálogo cambió el cupo) y las pistas de saturación y enfriamiento del modelo.
     */
    public void reset(String modelKey) {
        locals.remove(modelKey);
        saturated.remove(modelKey);
        coolingUntil.remove(modelKey);
    }

    public int inFlightLocal(String modelKey) {
        Local l = locals.get(modelKey);
        return l == null ? 0 : Math.max(0, l.size() - l.sem().availablePermits());
    }
}
