package cloud.aulasvirtuales.lms.ai.internal.capacity;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class AiCapacityTest extends AbstractIntegrationTest {

    @Autowired AiCapacity capacity;
    @Autowired AiLeases leases;
    @Autowired AiLeaseListener listener;
    @Autowired JdbcTemplate jdbc;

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
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger maxSeen = new AtomicInteger();
        AtomicInteger done = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> fs = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                fs.add(pool.submit(() -> {
                    start.await();
                    try (AiCapacity.Permit p = capacity.acquire(key, cap, Duration.ofSeconds(20))) {
                        assertThat(p).isNotNull();
                        int now = inFlight.incrementAndGet();
                        maxSeen.accumulateAndGet(now, Math::max);
                        assertThat(leases.live(key)).isLessThanOrEqualTo(cap);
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
        long[] elapsed = new long[1];
        boolean[] woken = new boolean[1];
        Thread waiter = Thread.ofVirtual().start(() -> {
            long t0 = System.nanoTime();
            try {
                woken[0] = listener.await(key, 5_000);
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            elapsed[0] = (System.nanoTime() - t0) / 1_000_000;
        });
        Thread.sleep(300);
        leases.release(remote, key);
        waiter.join(6_000);
        assertThat(woken[0]).isTrue();
        assertThat(elapsed[0]).as("despertado por el NOTIFY (~300 ms), no por el plazo de 5 s").isLessThan(1_500);
    }
}
