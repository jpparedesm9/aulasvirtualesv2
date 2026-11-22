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
 * Envía los correos fuera de la hebra del llamador: colas en memoria acotadas atendidas por {@code app.mail.send.workers}
 * trabajadores fijos sobre hilos virtuales. Hay dos carriles que comparten trabajadores:
 *
 * - *Transaccional* ({@link #submit}: restablecer contraseña, alta de tenant, pruebas): FIFO con capacidad propia de
 *   {@code app.mail.send.queue-capacity}. Se atiende siempre antes que el otro carril y el correo masivo nunca lo ocupa.
 * - *Masivo* ({@link #submitBulk}: avisos): otros {@code queue-capacity} correos en total, en una subcola FIFO por
 *   tenant; los tenants con correo en espera se atienden por turnos, un correo cada vez.
 *
 * Admisión en el carril masivo, siempre sobre el correo ENTRANTE (nunca se expulsa uno ya aceptado):
 *
 * - Carril lleno ({@code queue-capacity} en espera): se descarta.
 * - El tenant tiene en cola menos que su cuota garantizada, {@code max(1, queue-capacity / 4)}: se acepta.
 * - Por encima de la cuota: sin otro tenant en espera se acepta hasta llenar el carril (un tenant solo encola una ráfaga
 *   de {@code queue-capacity} sin pérdida); con otros en espera solo mientras el carril tenga menos de
 *   {@code queue-capacity - cuota} correos, de modo que el último tramo queda para quien aún no llegó a su cuota.
 *
 * Un correo que un trabajador libre recoge al momento no cuenta como en espera. Con el carril lleno, o al apagar, el correo se
 * descarta con un aviso. Memoria acotada: como mucho {@code 2 · queue-capacity} correos en espera más uno por trabajador.
 * Un rechazo por tasa (429) o un fallo del proveedor (5xx) se reintenta en el mismo trabajador con espera
 * exponencial hasta {@code app.mail.send.max-attempts} intentos: mientras espera no toma otro correo, así una ráfaga que el
 * proveedor frena reduce sola el ritmo. Sin respuesta (tiempo agotado, red) no se reintenta: el correo pudo haber salido.
 * Cada fallo definitivo se registra una vez (tipo de fallo y destinatario enmascarado, nunca el cuerpo).
 * Sin durabilidad: al apagar solo terminan los envíos que acaben dentro de {@code app.mail.send.shutdown-wait}.
 * {@code @DependsOn} fija el orden de apagado: este bean se destruye antes que los proveedores HTTP, que los envíos en vuelo aún usan.
 */
@Component
@DependsOn({"brevoEmailProvider", "cloudflareEmailProvider"})
public class MailDispatcher {

    private static final Logger log = LoggerFactory.getLogger(MailDispatcher.class);

    /**
     * Class: Delivery
     *
     * Un envío pendiente: el proveedor y la configuración se fijan al encolar.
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

    // El estado de las colas se toca solo con el cerrojo; la entrega al proveedor ocurre siempre fuera de él.
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition work = lock.newCondition();
    private final ArrayDeque<Delivery> transactional = new ArrayDeque<>();
    /** Subcolas no vacías en orden de turno: la primera es la siguiente en ser atendida. */
    private final LinkedHashMap<UUID, ArrayDeque<Delivery>> bulk = new LinkedHashMap<>();
    private int bulkSize;
    /** Trabajadores con un correo entre manos. */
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
     * Encola un correo transaccional y vuelve de inmediato. No lanza nunca: si no cabe o se está apagando, lo descarta con un
     * aviso. El correo masivo no ocupa este carril.
     */
    public void submit(Delivery delivery) {
        String refused;
        lock.lock();
        try {
            // los primeros de este carril ya tienen un trabajador libre que los recoge: no cuentan como en espera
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
     * Encola un correo masivo (avisos) del tenant y vuelve de inmediato. No lanza por falta de sitio: si el carril masivo está
     * lleno, el tenant agotó su cupo (ver la clase) o se está apagando, descarta ESTE correo con un aviso.
     *
     * Returns:
     *
     *    {@code true} si lo admitió; {@code false} si lo descartó (el llamador decide si reintentarlo).
     */
    public boolean submitBulk(UUID tenantId, Delivery delivery) {
        Objects.requireNonNull(tenantId, "tenantId");
        String refused;
        lock.lock();
        try {
            ArrayDeque<Delivery> queue = bulk.get(tenantId);
            int own = queue == null ? 0 : queue.size();
            boolean others = bulk.size() > (queue == null ? 0 : 1);
            // los trabajadores libres atienden antes el carril transaccional; los que sobren recogen ya correo masivo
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
     * Bucle de un trabajador: toma el siguiente correo con el cerrojo y lo entrega sin él; termina al apagar con las colas vacías. */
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
                    // un Error del proveedor no debe dejar al despachador sin trabajadores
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
     * Siguiente correo: primero el carril transaccional; si está vacío, uno del tenant al que le toca, que pasa al final del turno. */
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
                // solo el tipo de fallo: el texto del proveedor (p. ej. el motivo de un 400) puede repetir la dirección
                // completa o traer saltos de línea; ese texto se muestra al administrador al probar desde el portal
                log.warn("No se pudo enviar el correo a {} con {} ({}, {}, {} intento(s))", MaskedAddress.of(d.message().to()),
                        d.provider().id(), e.status() == 0 ? "sin respuesta del proveedor" : "HTTP " + e.status(),
                        e.transientFailure() ? "transitorio" : "permanente", attempt);
                return;
            } catch (RuntimeException e) {
                // el mensaje de un fallo inesperado podría llevar datos del correo: solo el tipo
                log.warn("No se pudo enviar el correo a {} con {}: fallo inesperado {}", MaskedAddress.of(d.message().to()),
                        d.provider().id(), e.getClass().getName());
                return;
            }
        }
    }

    /**
     * Espera antes del intento {@code attempt + 1}: la que pidió el proveedor o {@code retryBackoff · 2^(attempt-1)} ±20 %,
     * siempre sin pasar de {@code maxRetryBackoff}.
     */
    Duration backoff(int attempt, Duration retryAfter) {
        if (retryAfter != null) return retryAfter.compareTo(maxRetryBackoff) > 0 ? maxRetryBackoff : retryAfter;
        long base = retryBackoff.toMillis() << Math.min(attempt - 1, 20);
        long jittered = Math.round(base * (0.8 + 0.4 * ThreadLocalRandom.current().nextDouble()));
        return Duration.ofMillis(Math.min(jittered, maxRetryBackoff.toMillis()));
    }

    /** Duerme {@code d}; false si el despachador se está apagando (interrupción), y entonces no se reintenta. */
    private static boolean pause(Duration d) {
        try {
            Thread.sleep(d);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Deja de aceptar envíos, espera a los pendientes hasta {@code shutdownWait} y después interrumpe y descarta el resto. */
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
