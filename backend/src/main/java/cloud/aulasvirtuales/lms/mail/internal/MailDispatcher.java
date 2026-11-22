package cloud.aulasvirtuales.lms.mail.internal;

import static java.util.concurrent.TimeUnit.NANOSECONDS;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Component;

/**
 * Class: MailDispatcher
 *
 * Sends emails outside the caller's thread: bounded in-memory queues served by {@code app.mail.send.workers}
 * fixed workers on virtual threads. There are two lanes that share workers:
 *
 * - *Transactional* ({@link #submit}: password reset, tenant sign-up, tests): FIFO with its own capacity of
 *   {@code app.mail.send.queue-capacity}. It is always served before the other lane and bulk email never occupies it.
 * - *Bulk* ({@link #submitBulk}: notices): another {@code queue-capacity} emails in total, in one FIFO sub-queue per
 *   tenant; tenants with email waiting are served in turns, one email at a time.
 *
 * Admission in the bulk lane, always on the INCOMING email (one already accepted is never evicted):
 *
 * - Lane full ({@code queue-capacity} waiting): it is dropped.
 * - The tenant has fewer queued than its guaranteed quota, {@code max(1, queue-capacity / 4)}: it is accepted.
 * - Above the quota: with no other tenant waiting it is accepted until the lane fills (a lone tenant enqueues a burst
 *   of {@code queue-capacity} without loss); with others waiting only while the lane has fewer than
 *   {@code queue-capacity - quota} emails, so the last stretch is left for whoever has not yet reached their quota.
 *
 * An email that a free worker picks up immediately does not count as waiting. With the lane full, or on shutdown, the email is
 * dropped with a warning. Bounded memory: at most {@code 2 · queue-capacity} emails waiting plus one per worker.
 * A rate rejection (429) or a provider failure (5xx) is retried on the same worker with exponential
 * wait up to {@code app.mail.send.max-attempts} attempts: while it waits it does not take another email, so a burst that the
 * provider throttles slows its own pace. With no response (timeout, network) it is not retried: the email may have gone out.
 * Each final failure is logged once (failure type and masked recipient, never the body).
 * No durability: on shutdown only the sends that finish within {@code app.mail.send.shutdown-wait} complete.
 * {@code @DependsOn} fixes the shutdown order: this bean is destroyed before the HTTP providers, which in-flight sends still use.
 */
@Component
@DependsOn({"brevoEmailProvider", "cloudflareEmailProvider"})
public class MailDispatcher {

    private static final Logger log = LoggerFactory.getLogger(MailDispatcher.class);

    /**
     * Class: Delivery
     *
     * A pending send: the provider and the configuration are fixed when it is enqueued.
     */
    public record Delivery(EmailProvider provider, MailConfig config, EmailMessage message) {
        public Delivery {
            Objects.requireNonNull(provider, "provider");
            Objects.requireNonNull(config, "config");
            Objects.requireNonNull(message, "message");
        }
    }

    private final int workers;
    private final int capacity;
    private final int tenantShare;
    private final Duration shutdownWait;
    private final int maxAttempts;
    private final Duration retryBackoff;
    private final Duration maxRetryBackoff;

    // The queues' state is touched only with the lock held; delivery to the provider always happens outside it.
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition work = lock.newCondition();
    private final ArrayDeque<Delivery> transactional = new ArrayDeque<>();
    /** Non-empty sub-queues in turn order: the first is the next to be served. */
    private final LinkedHashMap<UUID, ArrayDeque<Delivery>> bulk = new LinkedHashMap<>();
    private int bulkSize;
    /** Workers with an email in hand. */
    private int active;
    private boolean shutdown;
    private final List<Thread> threads = new ArrayList<>();
    private final CountDownLatch terminated;

    public MailDispatcher(MailProperties props) {
        MailProperties.Send send = props.send();
        this.workers = send.workers();
        this.capacity = send.queueCapacity();
        this.tenantShare = Math.max(1, capacity / 4);
        this.shutdownWait = send.shutdownWait();
        this.maxAttempts = send.maxAttempts();
        this.retryBackoff = send.retryBackoff();
        this.maxRetryBackoff = send.maxRetryBackoff();
        this.terminated = new CountDownLatch(workers);
        ThreadFactory factory = Thread.ofVirtual().name("mail-", 0).factory();
        for (int i = 0; i < workers; i++) threads.add(factory.newThread(this::work));
        threads.forEach(Thread::start);
    }

    /**
     * Function: submit
     *
     * Enqueues a transactional email and returns immediately. It never throws: if it does not fit or the dispatcher is shutting down, it drops it with a
     * warning. Bulk email does not occupy this lane.
     */
    public void submit(Delivery delivery) {
        String refused;
        lock.lock();
        try {
            // the first ones in this lane already have a free worker that picks them up: they do not count as waiting
            if (shutdown) refused = "el despachador se está apagando";
            else if (transactional.size() - idle() >= capacity) refused = "cola llena";
            else {
                transactional.add(delivery);
                work.signal();
                return;
            }
        } finally {
            lock.unlock();
        }
        log.warn("Correo a {} descartado: {}", MaskedAddress.of(delivery.message().to()), refused);
    }

    /**
     * Function: submitBulk
     *
     * Enqueues a tenant's bulk email (notices) and returns immediately. It does not throw for lack of room: if the bulk lane is
     * full, the tenant used up its quota (see the class) or the dispatcher is shutting down, it drops THIS email with a warning.
     *
     * Returns:
     *
     *    {@code true} if it admitted it; {@code false} if it dropped it (the caller decides whether to retry).
     */
    public boolean submitBulk(UUID tenantId, Delivery delivery) {
        Objects.requireNonNull(tenantId, "tenantId");
        String refused;
        lock.lock();
        try {
            ArrayDeque<Delivery> queue = bulk.get(tenantId);
            int own = queue == null ? 0 : queue.size();
            boolean others = bulk.size() > (queue == null ? 0 : 1);
            // free workers serve the transactional lane first; any left over pick up bulk email right away
            int waiting = bulkSize - Math.max(0, idle() - transactional.size());
            if (shutdown) refused = "el despachador se está apagando";
            else if (waiting >= capacity) refused = "cola de avisos llena";
            else if (own >= tenantShare && others && waiting >= capacity - tenantShare) refused = "cupo del tenant en la cola de avisos agotado";
            else {
                if (queue == null) bulk.put(tenantId, queue = new ArrayDeque<>());
                queue.add(delivery);
                bulkSize++;
                work.signal();
                return true;
            }
        } finally {
            lock.unlock();
        }
        log.warn("Correo de aviso a {} (tenant {}) descartado: {}", MaskedAddress.of(delivery.message().to()), tenantId, refused);
        return false;
    }

    private int idle() { return workers - active; }

    /**
     * Function: work
     *
     * A worker's loop: takes the next email with the lock and delivers it without it; ends on shutdown with the queues empty. */
    private void work() {
        boolean busy = false;
        try {
            for (;;) {
                Delivery next;
                lock.lock();
                try {
                    if (busy) active--;
                    busy = false;
                    while ((next = poll()) == null) {
                        if (shutdown) return;
                        work.awaitUninterruptibly();
                    }
                    active++;
                    busy = true;
                } finally {
                    lock.unlock();
                }
                try {
                    deliver(next);
                } catch (Error e) {
                    // a provider Error must not leave the dispatcher without workers
                    log.error("Fallo grave al enviar un correo: {}", e.getClass().getName());
                }
            }
        } finally {
            terminated.countDown();
        }
    }

    /**
     * Function: poll
     *
     * Next email: transactional lane first; if empty, one from the tenant whose turn it is, which goes to the end of the turn order. */
    private Delivery poll() {
        Delivery next = transactional.poll();
        if (next != null || bulk.isEmpty()) return next;
        Iterator<Map.Entry<UUID, ArrayDeque<Delivery>>> turn = bulk.entrySet().iterator();
        Map.Entry<UUID, ArrayDeque<Delivery>> head = turn.next();
        turn.remove();
        next = head.getValue().poll();
        if (!head.getValue().isEmpty()) bulk.put(head.getKey(), head.getValue());
        bulkSize--;
        return next;
    }

    private void deliver(Delivery d) {
        for (int attempt = 1; ; attempt++) {
            try {
                d.provider().send(d.config(), d.message());
                return;
            } catch (MailException e) {
                if (e.retryable() && attempt < maxAttempts && pause(backoff(attempt, e.retryAfter()))) continue;
                // only the failure type: the provider's text (e.g. the reason for a 400) may repeat the full
                // address or carry line breaks; that text is shown to the administrator when testing from the portal
                log.warn("No se pudo enviar el correo a {} con {} ({}, {}, {} intento(s))", MaskedAddress.of(d.message().to()),
                        d.provider().id(), e.status() == 0 ? "sin respuesta del proveedor" : "HTTP " + e.status(),
                        e.transientFailure() ? "transitorio" : "permanente", attempt);
                return;
            } catch (RuntimeException e) {
                // the message of an unexpected failure could carry email data: only the type
                log.warn("No se pudo enviar el correo a {} con {}: fallo inesperado {}", MaskedAddress.of(d.message().to()),
                        d.provider().id(), e.getClass().getName());
                return;
            }
        }
    }

    /**
     * Wait before attempt {@code attempt + 1}: the one the provider asked for or {@code retryBackoff · 2^(attempt-1)} ±20 %,
     * never exceeding {@code maxRetryBackoff}.
     */
    Duration backoff(int attempt, Duration retryAfter) {
        if (retryAfter != null) return retryAfter.compareTo(maxRetryBackoff) > 0 ? maxRetryBackoff : retryAfter;
        long base = retryBackoff.toMillis() << Math.min(attempt - 1, 20);
        long jittered = Math.round(base * (0.8 + 0.4 * ThreadLocalRandom.current().nextDouble()));
        return Duration.ofMillis(Math.min(jittered, maxRetryBackoff.toMillis()));
    }

    /** Sleeps {@code d}; false if the dispatcher is shutting down (interrupt), in which case it is not retried. */
    private static boolean pause(Duration d) {
        try {
            Thread.sleep(d);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Stops accepting sends, waits for pending ones up to {@code shutdownWait} and then interrupts and discards the rest. */
    @PreDestroy
    public void close() {
        lock.lock();
        try {
            shutdown = true;
            work.signalAll();
        } finally {
            lock.unlock();
        }
        try {
            if (terminated.await(shutdownWait.toNanos(), NANOSECONDS)) return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        int pending;
        lock.lock();
        try {
            pending = transactional.size() + bulkSize;
            transactional.clear();
            bulk.clear();
            bulkSize = 0;
        } finally {
            lock.unlock();
        }
        threads.forEach(Thread::interrupt);
        log.warn("Apagado del correo: {} correo(s) en cola descartado(s) y los envíos en curso interrumpidos", pending);
    }
}
