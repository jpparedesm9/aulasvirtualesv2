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
 * Cupo en dos niveles: semáforo local justo (acota los hilos que tocan la BD a ≤ cap por réplica, sin conexión mientras esperan)
 * y lease global en Postgres. Sin cupo global, el hilo se aparca hasta un NOTIFY o 1 s (sondeo de seguridad) y reintenta hasta
 * agotar maxWait.
 */
@Component
public class AiCapacity {

    private static final Logger log = LoggerFactory.getLogger(AiCapacity.class);
    static final long SAFETY_POLL_MS = 1000;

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
         * Nunca lanza: la llamada al proveedor ya se hizo (y se pagó). Si la BD falla al liberar, el lease caduca por su TTL; el
         * permiso local se devuelve siempre.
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

    private final AiLeases leases;
    private final AiLeaseListener listener;
    private final int cap;
    private final Duration leaseTtl;
    private final Map<String, Local> locals = new ConcurrentHashMap<>();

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
     * No llamar dentro de una transacción abierta: el lease usa su propia conexión y el llamador retendría dos del pool.
     * Lease con el TTL por defecto (65 s); el gateway usa la variante con {@code ttl} derivado del plazo del proveedor.
     *
     * @return permiso, o null si no hubo cupo dentro de {@code maxWait} (ZERO = un intento inmediato).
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
            while (true) {
                long seen = listener.generation(modelKey);   // antes del intento: un aviso posterior no se pierde
                UUID lease = leases.tryAcquire(modelKey, n, ttl);
                if (lease != null) {
                    ok = true;
                    return new Permit(modelKey, lease, local.sem(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
                }
                long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remainingMs <= 0) return null;
                listener.await(modelKey, seen, Math.min(remainingMs, SAFETY_POLL_MS));
            }
        } finally {
            if (!ok) local.sem().release();
        }
    }

    /** Olvida el semáforo local (el catálogo cambió el cupo). Los permisos en vuelo liberan sobre el semáforo viejo, el suyo. */
    public void reset(String modelKey) { locals.remove(modelKey); }

    public int inFlightLocal(String modelKey) {
        Local l = locals.get(modelKey);
        return l == null ? 0 : Math.max(0, l.size() - l.sem().availablePermits());
    }
}
