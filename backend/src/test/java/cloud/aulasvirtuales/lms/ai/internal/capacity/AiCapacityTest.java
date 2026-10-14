package cloud.aulasvirtuales.lms.ai.internal.capacity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.ai.internal.provider.AiProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class AiCapacityTest extends AbstractIntegrationTest {

    @Autowired AiCapacity capacity;
    @Autowired AiLeases leases;
    @Autowired AiLeaseListener listener;
    @Autowired JdbcTemplate jdbc;
    @Autowired AiProperties props;
    @Autowired PlatformTransactionManager txManager;
    @Autowired DataSource dataSource;

    String key;

    @BeforeEach
    void fresh() {
        key = "TEST:" + UUID.randomUUID();
        jdbc.update("DELETE FROM ai_lease");
    }

    @Test
    void neverExceedsCapUnderContention() throws Exception {
        int cap = 5;
        int workers = 50;
        // Tres "réplicas" (semáforos locales independientes) sobre la misma BD: hasta 15 permisos locales compiten por 5 leases
        // globales, así que el tope lo sostiene la capa de Postgres y no solo el semáforo local.
        List<AiCapacity> replicas = List.of(
                new AiCapacity(leases, listener, props, Duration.ofSeconds(65)),
                new AiCapacity(leases, listener, props, Duration.ofSeconds(65)),
                new AiCapacity(leases, listener, props, Duration.ofSeconds(65)));
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger maxSeen = new AtomicInteger();
        AtomicInteger maxLive = new AtomicInteger();
        AtomicInteger done = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> fs = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                AiCapacity replica = replicas.get(i % replicas.size());
                fs.add(pool.submit(() -> {
                    start.await();
                    try (AiCapacity.Permit p = replica.acquire(key, cap, Duration.ofSeconds(20))) {
                        assertThat(p).isNotNull();
                        int now = inFlight.incrementAndGet();
                        maxSeen.accumulateAndGet(now, Math::max);
                        int live = leases.live(key);
                        maxLive.accumulateAndGet(live, Math::max);
                        assertThat(live).isLessThanOrEqualTo(cap);
                        Thread.sleep(30);
                        inFlight.decrementAndGet();
                        done.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : fs) f.get(60, TimeUnit.SECONDS);
        }
        assertThat(maxSeen.get()).isLessThanOrEqualTo(cap);
        assertThat(maxLive.get()).isLessThanOrEqualTo(cap);
        assertThat(done.get()).isEqualTo(workers);
        assertThat(leases.live(key)).isZero();
    }

    @Test
    void zeroWaitReturnsNullImmediatelyWhenFull() throws Exception {
        try (AiCapacity.Permit held = capacity.acquire(key, 1, Duration.ofSeconds(1))) {
            assertThat(held).isNotNull();
            long t0 = System.nanoTime();
            assertThat(capacity.acquire(key, 1, Duration.ZERO)).isNull();
            assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(500);
        }
        assertThat(capacity.acquire(key, 1, Duration.ZERO)).isNotNull();
    }

    @Test
    void expiredLeaseDoesNotCount() throws Exception {
        jdbc.update("INSERT INTO ai_lease (id, model_key, acquired_at, expires_at) VALUES (?, ?, now() - interval '2 minutes', now() - interval '1 minute')",
                UUID.randomUUID(), key);
        assertThat(leases.live(key)).isZero();
        try (AiCapacity.Permit p = capacity.acquire(key, 1, Duration.ZERO)) { assertThat(p).isNotNull(); }
        assertThat(leases.sweepExpired()).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_lease WHERE model_key = ?", Integer.class, key)).isZero();
    }

    @Test
    void notifyWakesWaiterBeforeSafetyPoll() throws Exception {
        // El lease se toma directo en la BD (como lo haría OTRA réplica): el semáforo local de esta réplica queda libre y el
        // hilo que espera lo hace en la Condition, que solo despierta por NOTIFY o por el sondeo de 1 s.
        UUID remote = leases.tryAcquire(key, 1, Duration.ofMinutes(1));
        assertThat(remote).isNotNull();
        long[] waited = new long[1];
        Thread waiter = Thread.ofVirtual().start(() -> {
            try (AiCapacity.Permit p = capacity.acquire(key, 1, Duration.ofSeconds(5))) {
                waited[0] = p == null ? -1 : p.waitedMs();
            } catch (InterruptedException e) { waited[0] = -2; }
        });
        Thread.sleep(300);
        long t0 = System.nanoTime();
        leases.release(remote, key);
        waiter.join(5_000);
        long elapsed = (System.nanoTime() - t0) / 1_000_000;
        assertThat(waited[0]).isGreaterThanOrEqualTo(0);
        assertThat(elapsed).as("despertado por NOTIFY, no por el sondeo de 1 s").isLessThan(900);
    }

    @Test
    void shrinkingCapAppliesToNewAcquirers() throws Exception {
        AiCapacity.Permit a = capacity.acquire(key, 2, Duration.ZERO);
        AiCapacity.Permit b = capacity.acquire(key, 2, Duration.ZERO);
        assertThat(a).isNotNull();
        assertThat(b).isNotNull();
        capacity.reset(key);
        assertThat(capacity.acquire(key, 1, Duration.ZERO)).isNull();   // dos en vuelo > cupo nuevo 1
        a.close();
        b.close();
        try (AiCapacity.Permit c = capacity.acquire(key, 1, Duration.ZERO)) { assertThat(c).isNotNull(); }
        assertThat(capacity.inFlightLocal(key)).isZero();
    }

    @Test
    void raisedCapReachesTheLocalSemaphoreWithoutReset() throws Exception {
        // En la app pública nadie llama a reset(): el semáforo local debe rehacerse solo cuando el cupo cambia.
        try (AiCapacity.Permit p = capacity.acquire(key, 1, Duration.ZERO)) { assertThat(p).isNotNull(); }
        AiCapacity.Permit a = capacity.acquire(key, 2, Duration.ZERO);
        AiCapacity.Permit b = capacity.acquire(key, 2, Duration.ZERO);
        try {
            assertThat(a).isNotNull();
            assertThat(b).as("el cupo subió a 2 sin reset()").isNotNull();
        } finally {
            if (a != null) a.close();
            if (b != null) b.close();
        }
    }

    @Test
    void releaseFailureDoesNotEscapeCloseAndFreesTheLocalPermit() throws Exception {
        AiLeases failingRelease = new AiLeases(dataSource) {
            @Override
            public void release(UUID id, String modelKey) { throw new DataAccessResourceFailureException("BD caída"); }
        };
        AiCapacity replica = new AiCapacity(failingRelease, listener, props, Duration.ofSeconds(65));
        AiCapacity.Permit p = replica.acquire(key, 1, Duration.ZERO);
        assertThat(p).isNotNull();
        assertThatCode(p::close).as("una llamada pagada ya hecha no se convierte en 500").doesNotThrowAnyException();
        assertThat(replica.inFlightLocal(key)).isZero();
    }

    @Test
    void closingTwiceReleasesOnce() throws Exception {
        AiCapacity.Permit p = capacity.acquire(key, 1, Duration.ZERO);
        p.close();
        p.close();
        assertThat(leases.live(key)).isZero();
        assertThat(capacity.inFlightLocal(key)).isZero();
    }

    @Test
    void listenerReceivesNotifyFromAnotherConnection() throws Exception {
        // Aísla el oyente: sin sondeo de por medio, solo un NOTIFY de otra conexión puede despertar este await.
        UUID remote = leases.tryAcquire(key, 1, Duration.ofMinutes(1));
        long seen = listener.generation(key);
        long[] elapsed = new long[1];
        boolean[] woken = new boolean[1];
        Thread waiter = Thread.ofVirtual().start(() -> {
            long t0 = System.nanoTime();
            try {
                woken[0] = listener.await(key, seen, 5_000);
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            elapsed[0] = (System.nanoTime() - t0) / 1_000_000;
        });
        Thread.sleep(300);
        leases.release(remote, key);
        waiter.join(6_000);
        assertThat(woken[0]).isTrue();
        assertThat(elapsed[0]).as("despertado por el NOTIFY (~300 ms), no por el plazo de 5 s").isLessThan(1_500);
    }

    @Test
    void wakeBeforeAwaitIsNotLost() throws Exception {
        // Hueco entre el intento fallido de lease y el wait: el aviso llega con nadie esperando. La generación evita perderlo.
        long seen = listener.generation(key);
        listener.wake(key);
        long t0 = System.nanoTime();
        assertThat(listener.await(key, seen, 5_000)).isTrue();
        assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(500);
    }

    @Test
    void awaitWithoutWakeTimesOut() throws Exception {
        long seen = listener.generation(key);
        long t0 = System.nanoTime();
        assertThat(listener.await(key, seen, 200)).isFalse();
        assertThat((System.nanoTime() - t0) / 1_000_000).isGreaterThanOrEqualTo(190);
    }

    @Test
    void leaseOperationsNeverTouchTheCallersConnection() throws Exception {
        String markerKey = "MARKER:" + UUID.randomUUID();
        TransactionTemplate outer = new TransactionTemplate(txManager);   // la de la app (JPA): enlaza su conexión al hilo
        outer.executeWithoutResult(status -> {
            Integer callerPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
            Long callerTx = jdbc.queryForObject("SELECT txid_current()", Long.class);
            // Trabajo del llamador aún sin confirmar: no debe confirmarse como efecto lateral de las operaciones de lease.
            jdbc.update("INSERT INTO ai_lease (id, model_key, expires_at) VALUES (?, ?, now() + interval '1 minute')",
                    UUID.randomUUID(), markerKey);

            assertThat(leases.backendPidForTests()).as("el lease corre en otra conexión del pool").isNotEqualTo(callerPid);
            UUID id = leases.tryAcquire(key, 1, Duration.ofMinutes(1));
            assertThat(id).isNotNull();
            assertThat(jdbc.queryForObject("SELECT txid_current()", Long.class)).as("la transacción del llamador sigue siendo la misma").isEqualTo(callerTx);
            // Otra conexión ya ve el lease (confirmado) y NO ve el trabajo pendiente del llamador.
            assertThat(inOtherThread(() -> leases.live(key))).isEqualTo(1);
            assertThat(inOtherThread(() -> leases.live(markerKey))).isZero();
            leases.release(id, key);
            assertThat(inOtherThread(() -> leases.live(key))).isZero();
            assertThat(jdbc.queryForObject("SELECT txid_current()", Long.class)).isEqualTo(callerTx);
            assertThat(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class)).isEqualTo(callerPid);
            status.setRollbackOnly();
        });
        // El rollback del llamador deshace lo suyo (el marcador) y no la liberación.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_lease WHERE model_key = ?", Integer.class, markerKey)).isZero();
        assertThat(leases.live(key)).isZero();
    }

    @Test
    void expiryIsComputedWithTheDatabaseClock() throws Exception {
        UUID id = leases.tryAcquire(key, 1, Duration.ofSeconds(65));
        Long ttlMs = jdbc.queryForObject(
                "SELECT (extract(epoch FROM (expires_at - acquired_at)) * 1000)::bigint FROM ai_lease WHERE id = ?", Long.class, id);
        assertThat(ttlMs).isEqualTo(65_000L);   // ambos con now() de la misma transacción: sin deriva del reloj de la app
    }

    // ---------------------------------------------------------------- pista de saturación, enfriamiento y espera sobre varios modelos

    @Test
    void saturationHintAvoidsTheDatabaseUntilSomeoneReleases() throws Exception {
        UUID remote = leases.tryAcquire(key, 1, Duration.ofMinutes(1));   // otra réplica tiene el único lease
        try {
            assertThat(capacity.looksSaturated(key)).isFalse();
            assertThat(capacity.acquire(key, 1, Duration.ZERO)).isNull();   // Postgres: lleno → queda la pista
            assertThat(capacity.looksSaturated(key)).isTrue();
            listener.wake(key);   // una liberación en cualquier réplica cambia la generación
            assertThat(capacity.looksSaturated(key)).as("la pista no sobrevive a una liberación").isFalse();
        } finally {
            leases.release(remote, key);
        }
    }

    @Test
    void saturationHintExpiresOnItsOwn() throws Exception {
        UUID remote = leases.tryAcquire(key, 1, Duration.ofMinutes(1));
        try {
            assertThat(capacity.acquire(key, 1, Duration.ZERO)).isNull();
            assertThat(capacity.looksSaturated(key)).isTrue();
            Thread.sleep(AiCapacity.SATURATION_HINT_MS + 50);   // el tiempo es el objeto de la prueba
            assertThat(capacity.looksSaturated(key)).isFalse();
        } finally {
            leases.release(remote, key);
        }
    }

    @Test
    void coolingIsCappedAndSurvivesReleases() {
        capacity.markCooling(key, Duration.ofMinutes(5));
        assertThat(capacity.looksSaturated(key)).isTrue();
        assertThat(capacity.coolingRemaining(key)).isLessThanOrEqualTo(AiCapacity.MAX_COOLING).isGreaterThan(Duration.ofSeconds(29));
        listener.wake(key);
        assertThat(capacity.looksSaturated(key)).as("un 429 del proveedor no lo arregla que otro libere cupo").isTrue();
        capacity.markCooling(key, Duration.ofSeconds(1));   // uno más corto no acorta el vigente
        assertThat(capacity.coolingRemaining(key)).isGreaterThan(Duration.ofSeconds(29));
        capacity.reset(key);
        assertThat(capacity.looksSaturated(key)).isFalse();
        capacity.markCooling(key, Duration.ZERO);
        assertThat(capacity.looksSaturated(key)).isFalse();
    }

    @Test
    void awaitAnyReturnsOnAReleaseOfAnyOfTheModels() throws Exception {
        String other = "TEST:" + UUID.randomUUID();
        Map<String, Long> seen = Map.of(key, listener.generation(key), other, listener.generation(other));
        CountDownLatch parked = new CountDownLatch(1);
        long[] elapsed = new long[1];
        boolean[] woken = new boolean[1];
        Thread waiter = Thread.ofPlatform().start(() -> {
            long t0 = System.nanoTime();
            parked.countDown();
            try { woken[0] = listener.awaitAny(seen, 5_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            elapsed[0] = (System.nanoTime() - t0) / 1_000_000;
        });
        parked.await();
        listener.wake(other);   // el SEGUNDO modelo
        waiter.join(6_000);
        assertThat(woken[0]).isTrue();
        assertThat(elapsed[0]).isLessThan(1_500);
    }

    @Test
    void oneReleaseWakesOneWaiterEvenAcrossOverlappingChains() throws Exception {
        String other = "TEST:" + UUID.randomUUID();
        Map<String, Long> seen = Map.of(key, listener.generation(key), other, listener.generation(other));
        List<Long> returnedAfterMs = new java.util.concurrent.CopyOnWriteArrayList<>();
        List<Thread> ws = new ArrayList<>();
        long t0 = System.nanoTime();
        for (int i = 0; i < 3; i++) {
            ws.add(Thread.ofPlatform().start(() -> {
                try {
                    listener.awaitAny(seen, 2_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                returnedAfterMs.add((System.nanoTime() - t0) / 1_000_000);
            }));
        }
        // Esperar a que los tres estén apuntados en la cola del modelo antes de avisar (sin sleeps arbitrarios).
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (listener.waitersForTests(key) < 3 && System.nanoTime() < deadline) Thread.onSpinWait();
        assertThat(listener.waitersForTests(key)).isEqualTo(3);
        listener.wake(key);   // UNA liberación
        for (Thread t : ws) t.join(5_000);
        List<Long> sorted = returnedAfterMs.stream().sorted().toList();
        assertThat(sorted).hasSize(3);
        assertThat(sorted.get(0)).as("despierta uno enseguida").isLessThan(1_000);
        assertThat(sorted.subList(1, 3)).as("los demás siguen aparcados hasta su plazo: sin estampida").allSatisfy(ms -> assertThat(ms).isGreaterThanOrEqualTo(1_900));
        assertThat(listener.waitersForTests(key)).isZero();
        assertThat(listener.waitersForTests(other)).isZero();
    }

    private static <T> T inOtherThread(java.util.concurrent.Callable<T> task) {
        try (ExecutorService ex = Executors.newSingleThreadExecutor()) {
            return ex.submit(task).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
