package cloud.aulasvirtuales.lms.ai.internal.capacity;

import cloud.aulasvirtuales.lms.ai.internal.provider.AiProperties;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Un hilo por proceso con una conexión JDBC propia (fuera de Hikari) en LISTEN ai_lease: cada liberación de cupo en cualquier
 * réplica despierta a los que esperan ese modelo aquí. Si la conexión cae se reabre con backoff; mientras, el sondeo de 1 s
 * de {@link AiCapacity} sostiene la cola.
 */
@Component
public class AiLeaseListener implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(AiLeaseListener.class);

    private final String url;
    private final String user;
    private final String password;
    private final boolean enabled;
    /** Monitor por modelo; {@code generation} y {@code waiters} se leen y escriben siempre bajo su monitor. */
    private static final class Gate {
        volatile long generation;
        int waiters;
    }

    private final Map<String, Gate> gates = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread thread;

    public AiLeaseListener(@Value("${spring.datasource.url}") String url, @Value("${spring.datasource.username}") String user,
                           @Value("${spring.datasource.password}") String password, AiProperties props) {
        this.url = url;
        this.user = user;
        this.password = password;
        this.enabled = props.listenerEnabled();
    }

    /** Instantánea de la generación del modelo. Tomarla ANTES de intentar el lease y pasarla a {@link #await}. */
    public long generation(String modelKey) {
        return gate(modelKey).generation;
    }

    /**
     * Espera hasta {@code millis} a que alguien libere ese modelo. Si desde la instantánea {@code seenGeneration} ya hubo un
     * aviso (aunque nadie estuviera esperando entonces) devuelve true al instante: así no se pierde el aviso que cae entre
     * un intento de lease fallido y el wait.
     *
     * @return true si llegó un aviso (o alguien llamó a wake), false si venció el plazo.
     */
    public boolean await(String modelKey, long seenGeneration, long millis) throws InterruptedException {
        Gate g = gate(modelKey);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, millis));
        synchronized (g) {
            g.waiters++;
            try {
                while (g.generation == seenGeneration) {
                    long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                    if (remainingMs <= 0) return false;
                    g.wait(remainingMs);
                }
                return true;
            } finally {
                g.waiters--;
            }
        }
    }

    /**
     * Avisa de una liberación: sube la generación (barato, siempre) y despierta a UN solo esperador, y solo si hay alguno; el
     * resto de los avisos no tiene a quién despertar y es un no-op. Cada liberación llega dos veces (el cierre del permiso
     * local y el eco del NOTIFY), de modo que como mucho se despierta a dos esperadores por liberación; el que no encuentre
     * cupo vuelve a esperar. Un aviso que cae justo en el instante en que el despertado agota su plazo puede dejar a otro
     * esperador hasta el sondeo de seguridad de 1 s.
     */
    public void wake(String modelKey) {
        Gate g = gate(modelKey);
        synchronized (g) {
            g.generation++;
            if (g.waiters > 0) g.notify();
        }
    }

    private Gate gate(String modelKey) {
        return gates.computeIfAbsent(modelKey, k -> new Gate());
    }

    @Override
    public void start() {
        if (!enabled || !running.compareAndSet(false, true)) return;
        thread = new Thread(this::loop, "ai-lease-listener");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void stop() {
        running.set(false);
        if (thread != null) thread.interrupt();
    }

    @Override
    public boolean isRunning() { return running.get(); }

    private void loop() {
        long backoffMs = 500;
        while (running.get()) {
            try (Connection c = DriverManager.getConnection(url, user, password); Statement st = c.createStatement()) {
                st.execute("LISTEN " + AiLeases.CHANNEL);
                PGConnection pg = c.unwrap(PGConnection.class);
                backoffMs = 500;
                while (running.get()) {
                    PGNotification[] ns = pg.getNotifications(1000);
                    if (ns == null) continue;
                    for (PGNotification n : ns) wake(n.getParameter());
                }
            } catch (SQLException e) {
                if (!running.get()) return;
                log.warn("Oyente de cupo de IA desconectado ({}); reintento en {} ms", e.getClass().getSimpleName(), backoffMs);
                try {
                    Thread.sleep(backoffMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
                backoffMs = Math.min(backoffMs * 2, 30_000);
            }
        }
    }
}
