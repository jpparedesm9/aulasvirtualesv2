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
 * Two-level capacity: a fair local semaphore (bounds the threads that touch the DB to ≤ cap per replica, with no connection while they wait)
 * and a global lease in Postgres. Without global capacity, the thread parks until a NOTIFY or 1 s (safety poll) and retries until
 * maxWait runs out.
 *
 * Saturation hint (only from this process, never authoritative): when Postgres says «no capacity» the listener
 * generation of that model is remembered; while it does not change (nobody released, here or on another replica via NOTIFY) and for
 * at most {@link #SATURATION_HINT_MS}, {@link #looksSaturated} is true and an attempt without waiting ({@code maxWait = ZERO}) does not
 * open a transaction to rediscover it. Separately, {@link #markCooling} cools down a model that answered 429 with
 * Retry-After (the provider's tokens/minute limit, which the concurrency capacity does not model): that cooling is not cleared by a
 * release and expires on its own, capped at {@link #MAX_COOLING}.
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
     * Capacity permit obtained with {@link #acquire}: it wraps the local semaphore permit and the global lease. Used with
     * try-with-resources; closing it more than once is harmless.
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
         * Releases the lease and the local permit, and wakes whoever is waiting for that model. It never throws: the provider call was already made
         * (and paid for). If the DB fails on release, the lease expires by its TTL; the local permit is always returned.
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

    /** «Postgres said full» with the generation seen before asking; valid until {@code untilNanos} or until the generation changes. */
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
     * Requests capacity for a model. Do not call inside an open transaction: the lease uses its own connection and the caller
     * would hold two from the pool. Lease with the default TTL (65 s); the gateway uses the variant with a {@code ttl} derived from the provider's
     * timeout.
     *
     * Returns:
     *
     *    Permit, or null if there was no capacity within {@code maxWait} (ZERO = one immediate attempt, which does not touch the DB if
     *    {@link #looksSaturated} already says there is no capacity).
     */
    public Permit acquire(String modelKey, int modelCap, Duration maxWait) throws InterruptedException {
        return acquire(modelKey, modelCap, maxWait, leaseTtl);
    }

    public Permit acquire(String modelKey, int modelCap, Duration maxWait, Duration ttl) throws InterruptedException {
        int n = Math.max(1, Math.min(modelCap, cap));
        // It is rebuilt if the capacity changed: in the public app nobody calls reset() (the portal does, another process). Permits
        // taken from the old semaphore keep being released on it.
        Local local = locals.compute(modelKey, (k, l) -> l == null || l.size() != n ? new Local(new Semaphore(n, true), n) : l);
        long t0 = System.nanoTime();
        long deadline = t0 + maxWait.toNanos();
        if (!local.sem().tryAcquire(Math.max(0, maxWait.toMillis()), TimeUnit.MILLISECONDS)) return null;
        boolean ok = false;
        try {
            // Checked while holding the local permit: whoever got it before the hint existed already left it written when releasing it.
            if (maxWait.isZero() && looksSaturated(modelKey)) return null;
            while (true) {
                long seen = listener.generation(modelKey);   // before the attempt: a later notice is not lost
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
     * Local hint, without touching the DB: true if less than {@link #SATURATION_HINT_MS} ago Postgres said there was no capacity and since
     * then nobody released that model (same listener generation), or if the model is cooling down after a 429. It never blocks:
     * it only serves to skip the model in the overflow pass.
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
     * The provider asked to wait (429 + Retry-After): nothing is sent to it from this replica for {@code d}, capped at 30 s.
     */
    public void markCooling(String modelKey, Duration d) {
        if (d == null || d.isNegative() || d.isZero()) return;
        long until = System.nanoTime() + Math.min(d.toNanos(), MAX_COOLING.toNanos());
        coolingUntil.merge(modelKey, until, (a, b) -> b - a > 0 ? b : a);
    }

    /**
     * Function: isCooling
     *
     * true while a {@link #markCooling} lasts: the provider asked to wait (someone releasing capacity is not enough).
     */
    public boolean isCooling(String modelKey) { return coolingRemaining(modelKey).isPositive(); }

    /** How much cooling time the model has left (ZERO if it is not cooling down). */
    Duration coolingRemaining(String modelKey) {
        Long until = coolingUntil.get(modelKey);
        long left = until == null ? 0 : until - System.nanoTime();
        return left > 0 ? Duration.ofNanos(left) : Duration.ZERO;
    }

    /** Listener generation for that model; take it BEFORE attempting and pass it to {@link #awaitRelease}. */
    public long generation(String modelKey) { return listener.generation(modelKey); }

    /**
     * Function: awaitRelease
     *
     * Parks the thread until capacity is released on any of those models (since the seen generation) or {@code millis} expires;
     * without a DB connection while it waits.
     *
     * Returns:
     *
     *    true if there was a release.
     */
    public boolean awaitRelease(Map<String, Long> seenGenerations, long millis) throws InterruptedException {
        return listener.awaitAny(seenGenerations, millis);
    }

    /**
     * Function: reset
     *
     * Forgets the local semaphore (the catalog changed the capacity) and the model's saturation and cooling hints.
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
