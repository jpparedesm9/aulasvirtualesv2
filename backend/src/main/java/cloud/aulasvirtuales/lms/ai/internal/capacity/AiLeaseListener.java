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
    private final Map<String, Object> monitors = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread thread;

    public AiLeaseListener(@Value("${spring.datasource.url}") String url, @Value("${spring.datasource.username}") String user,
                           @Value("${spring.datasource.password}") String password, AiProperties props) {
        this.url = url;
        this.user = user;
        this.password = password;
        this.enabled = props.listenerEnabled();
    }

    /** Espera hasta {@code millis} a que alguien libere ese modelo. @return true si llegó un aviso (o alguien llamó a wake). */
    public boolean await(String modelKey, long millis) throws InterruptedException {
        Object m = monitors.computeIfAbsent(modelKey, k -> new Object());
        synchronized (m) {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(1, millis));
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remaining <= 0) return false;
            m.wait(remaining);
            return TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()) > 5;
        }
    }

    public void wake(String modelKey) {
        Object m = monitors.get(modelKey);
        if (m == null) return;
        synchronized (m) { m.notifyAll(); }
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
