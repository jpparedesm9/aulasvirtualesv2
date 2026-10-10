package cloud.aulasvirtuales.lms.ai.internal.usage;

import jakarta.annotation.PreDestroy;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Cola en memoria (10 000) vaciada por lotes cada segundo. Si se llena, descarta: es métrica, no historia. */
@Component
public class AiCallRecorder {

    private static final Logger log = LoggerFactory.getLogger(AiCallRecorder.class);
    static final int QUEUE_SIZE = 10_000;
    static final int BATCH = 500;
    private static final long WARN_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(60);

    private final BlockingQueue<AiCallRecord> queue = new ArrayBlockingQueue<>(QUEUE_SIZE);
    private final AtomicLong dropped = new AtomicLong();
    private final JdbcTemplate jdbc;
    private long lastWarnNanos; // 0 = aún no se avisó; solo se toca dentro de flush() (synchronized)
    private long suppressedLost;
    private final ScheduledExecutorService flusher = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ai-call-recorder");
        t.setDaemon(true);
        return t;
    });

    public AiCallRecorder(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
        flusher.scheduleWithFixedDelay(this::flushQuietly, 1, 1, TimeUnit.SECONDS);
    }

    /** Nunca lanza: un registro nulo se ignora y, si la cola está llena, se descarta contándolo. */
    public void record(AiCallRecord r) {
        if (r == null) return;
        if (!queue.offer(r)) dropped.incrementAndGet();
    }

    /** Filas que nunca llegaron a la base de datos (cola llena o inserción fallida). */
    public long dropped() { return dropped.get(); }

    /**
     * Vacía la cola ahora (síncrono). Nunca lanza: si una inserción falla, las filas de ese lote se descartan (se cuentan en
     * {@link #dropped()}; no se reencolan para que una fila envenenada no se repita sin fin) y el resto de la cola espera al siguiente ciclo.
     */
    public synchronized void flush() {
        List<AiCallRecord> batch = new ArrayList<>(BATCH);
        while (queue.drainTo(batch, BATCH) > 0) {
            try {
                insert(batch);
            } catch (RuntimeException e) {
                dropped.addAndGet(batch.size());
                warnLost(batch.size(), e);
                return;
            }
            batch.clear();
        }
    }

    private void flushQuietly() {
        try {
            flush();
        } catch (RuntimeException e) {
            log.warn("Fallo inesperado al vaciar la cola de uso de IA ({})", e.getClass().getSimpleName());
        }
    }

    /** Como mucho un aviso por minuto; las pérdidas intermedias se acumulan y se informan en el siguiente. Sin mensaje de la excepción. */
    private void warnLost(int lost, RuntimeException e) {
        suppressedLost += lost;
        long now = System.nanoTime();
        if (lastWarnNanos != 0 && now - lastWarnNanos < WARN_INTERVAL_NANOS) return;
        lastWarnNanos = now;
        log.warn("Se descartaron {} filas de uso de IA ({}); la cola sigue", suppressedLost, e.getClass().getSimpleName());
        suppressedLost = 0;
    }

    private void insert(List<AiCallRecord> batch) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.batchUpdate("""
                INSERT INTO ai_call (id, at, tenant_id, slot, provider, model_id, was_fallback, from_cache, prompt_tokens, completion_tokens,
                                     cached_tokens, latency_ms, queue_wait_ms, outcome, cost_usd)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", batch, batch.size(), (ps, r) -> {
            ps.setObject(1, UUID.randomUUID());
            ps.setTimestamp(2, now);
            ps.setObject(3, r.tenantId());
            ps.setString(4, r.slot().name());
            ps.setString(5, r.provider().name());
            ps.setString(6, r.modelId());
            ps.setBoolean(7, r.wasFallback());
            ps.setBoolean(8, r.fromCache());
            ps.setInt(9, r.promptTokens());
            ps.setInt(10, r.completionTokens());
            ps.setInt(11, r.cachedTokens());
            ps.setInt(12, (int) Math.min(Integer.MAX_VALUE, r.latencyMs()));
            ps.setInt(13, (int) Math.min(Integer.MAX_VALUE, r.queueWaitMs()));
            ps.setString(14, r.outcome().name());
            ps.setBigDecimal(15, r.costUsd());
        });
    }

    @PreDestroy
    void shutdown() {
        flusher.shutdownNow();
        flushQuietly();
    }
}
