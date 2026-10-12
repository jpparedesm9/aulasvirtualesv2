package cloud.aulasvirtuales.lms.gamification.internal;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Component;

/**
 * Ejecuta los otorgamientos fuera de la hebra de la petición, como {@code MailDispatcher}: cola en memoria acotada
 * ({@value #QUEUE_CAPACITY}) atendida por {@value #WORKERS} trabajadores fijos sobre hilos virtuales.
 *
 * <p>Motivo (revisión I1, regla R2): dentro de {@code afterCommit} la conexión de la transacción del foro sigue tomada, y el
 * otorgamiento ({@code REQUIRES_NEW}) pedía una segunda. Con el pool de producción (8) una ráfaga de mensajes simultáneos podía
 * dejar todas las conexiones en manos de hebras que esperan otra y parar la instancia ~30 s. Aquí la petición solo encola y
 * suelta su conexión; como mucho {@value #WORKERS} conexiones atienden la cola. El bloqueo asesor por usuario sigue serializando
 * los otorgamientos de un mismo estudiante.
 *
 * <p>Con la cola llena, o al apagar, el otorgamiento se descarta con un aviso (tipo de evento e id del mensaje, sin datos
 * personales); igual que un evento perdido por reinicio, no se recupera (spec §12). Nunca lanza.
 *
 * <p>{@code @DependsOn("dataSource")} fija el orden de apagado, como en {@code MailDispatcher}: este bean se destruye antes que el
 * pool Hikari, que los otorgamientos en vuelo aún usan.
 */
@Component
@DependsOn("dataSource")
class BadgeDispatcher {

    private static final Logger log = LoggerFactory.getLogger(BadgeDispatcher.class);

    static final int WORKERS = 2;
    static final int QUEUE_CAPACITY = 1000;
    static final Duration SHUTDOWN_WAIT = Duration.ofSeconds(5);

    private final ThreadPoolExecutor executor;
    private final Duration shutdownWait;
    /** Tareas aceptadas y aún no terminadas (en cola o en curso); permite a las pruebas esperar sin dormir. */
    private final Object idle = new Object();
    private int pending;

    BadgeDispatcher() { this(WORKERS, QUEUE_CAPACITY, SHUTDOWN_WAIT); }

    BadgeDispatcher(int workers, int queueCapacity, Duration shutdownWait) {
        // AbortPolicy (por defecto): cola llena o apagado → RejectedExecutionException, que submit convierte en descarte
        this.executor = new ThreadPoolExecutor(workers, workers, 0L, MILLISECONDS, new ArrayBlockingQueue<>(queueCapacity),
                Thread.ofVirtual().name("badge-", 0).factory());
        this.shutdownWait = shutdownWait;
    }

    /** Encola el otorgamiento y vuelve de inmediato. {@code kind} y {@code eventId} solo sirven para el registro. */
    void submit(String kind, UUID eventId, Runnable work) {
        synchronized (idle) { pending++; }
        try {
            executor.execute(() -> run(kind, eventId, work));
        } catch (RejectedExecutionException e) {
            done();
            log.warn("Insignia descartada ({} del mensaje {}): {}", kind, eventId,
                    executor.isShutdown() ? "el despachador se está apagando" : "cola llena");
        }
    }

    private void run(String kind, UUID eventId, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            // quien encola ya captura sus fallos; esto es la red de seguridad: solo la clase, nunca el mensaje
            log.warn("Insignia no concedida ({} del mensaje {}): {}", kind, eventId, e.getClass().getSimpleName());
        } finally {
            done();
        }
    }

    private void done() {
        synchronized (idle) {
            pending--;
            if (pending == 0) idle.notifyAll();
        }
    }

    /** Solo pruebas: espera a que no quede nada en cola ni en curso; {@code false} si vence el plazo. */
    boolean awaitIdle(Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (idle) {
            while (pending > 0) {
                long left = deadline - System.nanoTime();
                if (left <= 0) return false;
                NANOSECONDS.timedWait(idle, left);
            }
            return true;
        }
    }

    /** Solo pruebas: tareas aceptadas y aún no terminadas. */
    int pending() {
        synchronized (idle) { return pending; }
    }

    /** Deja de aceptar, espera a los pendientes hasta {@code shutdownWait} y después interrumpe y descarta el resto. */
    @PreDestroy
    void close() {
        executor.shutdown();
        try {
            if (executor.awaitTermination(shutdownWait.toNanos(), NANOSECONDS)) return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        int dropped = executor.shutdownNow().size();
        log.warn("Apagado de las insignias: {} otorgamiento(s) en cola descartado(s) y los que estaban en curso interrumpidos", dropped);
    }
}
