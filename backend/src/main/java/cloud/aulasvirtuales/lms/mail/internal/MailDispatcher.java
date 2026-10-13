package cloud.aulasvirtuales.lms.mail.internal;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Component;

/**
 * Envía los correos fuera de la hebra del llamador: cola en memoria acotada ({@code app.mail.send.queue-capacity}) atendida por
 * {@code app.mail.send.workers} trabajadores fijos sobre hilos virtuales. Con la cola llena, o al apagar, el correo se descarta
 * con un aviso. Un rechazo por tasa (429) o un fallo del proveedor (5xx) se reintenta en el mismo trabajador con espera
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

    /** Un envío pendiente: el proveedor y la configuración se fijan al encolar. */
    public record Delivery(EmailProvider provider, MailConfig config, EmailMessage message) {
        public Delivery {
            Objects.requireNonNull(provider, "provider");
            Objects.requireNonNull(config, "config");
            Objects.requireNonNull(message, "message");
        }
    }

    private final ThreadPoolExecutor executor;
    private final Duration shutdownWait;
    private final int maxAttempts;
    private final Duration retryBackoff;
    private final Duration maxRetryBackoff;

    public MailDispatcher(MailProperties props) {
        MailProperties.Send send = props.send();
        // AbortPolicy (por defecto): cola llena o apagado → RejectedExecutionException, que submit convierte en descarte
        this.executor = new ThreadPoolExecutor(send.workers(), send.workers(), 0L, MILLISECONDS,
                new ArrayBlockingQueue<>(send.queueCapacity()), Thread.ofVirtual().name("mail-", 0).factory());
        this.shutdownWait = send.shutdownWait();
        this.maxAttempts = send.maxAttempts();
        this.retryBackoff = send.retryBackoff();
        this.maxRetryBackoff = send.maxRetryBackoff();
    }

    /** Encola el envío y vuelve de inmediato. No lanza nunca: si no cabe o se está apagando, lo descarta con un aviso. */
    public void submit(Delivery delivery) {
        try {
            executor.execute(() -> deliver(delivery));
        } catch (RejectedExecutionException e) {
            log.warn("Correo a {} descartado: {}", MaskedAddress.of(delivery.message().to()),
                    executor.isShutdown() ? "el despachador se está apagando" : "cola llena");
        }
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
        executor.shutdown();
        try {
            if (executor.awaitTermination(shutdownWait.toNanos(), NANOSECONDS)) return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        int pending = executor.shutdownNow().size();
        log.warn("Apagado del correo: {} correo(s) en cola descartado(s) y los envíos en curso interrumpidos", pending);
    }
}
