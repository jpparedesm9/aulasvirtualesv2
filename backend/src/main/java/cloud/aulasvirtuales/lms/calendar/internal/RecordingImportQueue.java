package cloud.aulasvirtuales.lms.calendar.internal;

import jakarta.annotation.PreDestroy;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * Cola de importaciones de grabaciones: el hilo que publica {@link RecordingImportRequested} (la petición del webhook, ya confirmada) o
 * el del sondeo solo encola; la importación corre en uno de 2 hilos demonio {@code calendar-import-*} con una cola acotada. El evento se
 * publica tras el commit, sin transacción activa, por eso el oyente es un {@code @EventListener} corriente y no uno transaccional (que
 * nunca se dispararía). Con la cola llena se registra y la fila sigue {@code IMPORTING}: el sondeo la retoma.
 *
 * <p>El ejecutor es un campo y no un bean {@code Executor}: declarar uno desactivaría el {@code applicationTaskExecutor} de Spring Boot,
 * que usa el resto de la aplicación.
 */
@Component
class RecordingImportQueue {
    private static final Logger log = LoggerFactory.getLogger(RecordingImportQueue.class);
    static final String THREAD_PREFIX = "calendar-import-";
    private static final int THREADS = 2, QUEUE = 50;

    private final RecordingImportJob job; private final ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();

    RecordingImportQueue(RecordingImportJob job) {
        this.job = job;
        executor.setCorePoolSize(THREADS);
        executor.setMaxPoolSize(THREADS);
        executor.setQueueCapacity(QUEUE);
        executor.setThreadNamePrefix(THREAD_PREFIX);
        executor.setDaemon(true);
        executor.initialize();
    }

    @EventListener
    void on(RecordingImportRequested e) { submit(e.tenantId(), e.recordingId()); }

    /** {@code false} si la cola está llena (la fila se queda para el sondeo). */
    boolean submit(UUID tenantId, UUID recordingId) {
        try {
            executor.execute(() -> job.run(tenantId, recordingId));
            return true;
        } catch (TaskRejectedException e) {
            log.warn("Cola de importaciones llena: la grabación {} espera al sondeo", recordingId);
            return false;
        }
    }

    @PreDestroy
    void close() { executor.shutdown(); }
}
