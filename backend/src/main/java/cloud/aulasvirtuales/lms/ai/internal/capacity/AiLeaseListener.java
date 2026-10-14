package cloud.aulasvirtuales.lms.ai.internal.capacity;

import cloud.aulasvirtuales.lms.ai.internal.provider.AiProperties;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    /**
     * Estado por modelo: {@code generation} sube con cada liberación; {@code waiters} son los que esperan ese modelo, en orden de
     * llegada (un mismo {@link Waiter} puede estar en varios modelos a la vez: la pasada de espera del gateway espera la cadena
     * entera). Ambos se tocan bajo el monitor del Gate; {@code generation} es volatile para leerla sin él.
     */
    private static final class Gate {
        volatile long generation;
        final Set<Waiter> waiters = new LinkedHashSet<>();
    }

    /** Un hilo que espera. {@code signaled} se toma con CAS: dos avisos de modelos distintos no despiertan dos veces al mismo. */
    private static final class Waiter {
        final AtomicBoolean signaled = new AtomicBoolean(false);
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
        return awaitAny(Map.of(modelKey, seenGeneration), millis);
    }

    /**
     * Como {@link #await} sobre varios modelos: vuelve en cuanto se libera cupo en CUALQUIERA de ellos (o ya se liberó desde su
     * instantánea). El que espera se apunta en la cola de cada modelo; un aviso despierta al más antiguo aún no despertado de
     * esa cola, de modo que una liberación sigue despertando a uno solo aunque haya hilos esperando cadenas que se solapan.
     */
    public boolean awaitAny(Map<String, Long> seenGenerations, long millis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, millis));
        Waiter w = new Waiter();
        List<Gate> joined = new ArrayList<>(seenGenerations.size());
        try {
            for (Map.Entry<String, Long> e : seenGenerations.entrySet()) {
                Gate g = gate(e.getKey());
                synchronized (g) {
                    if (g.generation != e.getValue()) return true;
                    g.waiters.add(w);
                }
                joined.add(g);
            }
            synchronized (w) {
                while (!w.signaled.get()) {
                    for (Map.Entry<String, Long> e : seenGenerations.entrySet()) {
                        if (gate(e.getKey()).generation != e.getValue()) return true;
                    }
                    long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                    if (remainingMs <= 0) return false;
                    w.wait(remainingMs);
                }
                return true;
            }
        } finally {
            for (Gate g : joined) {
                synchronized (g) { g.waiters.remove(w); }
            }
        }
    }

    /**
     * Avisa de una liberación: sube la generación (barato, siempre) y despierta a UN solo esperador, el más antiguo de ese modelo
     * aún sin despertar, y solo si hay alguno; el resto de los avisos no tiene a quién despertar y es un no-op. Cada liberación
     * llega dos veces (el cierre del permiso local y el eco del NOTIFY), de modo que como mucho se despierta a dos esperadores
     * por liberación; el que no encuentre cupo vuelve a esperar. Un aviso que cae justo en el instante en que el despertado
     * agota su plazo puede dejar a otro esperador hasta el sondeo de seguridad de 1 s.
     */
    public void wake(String modelKey) {
        Gate g = gate(modelKey);
        Waiter target = null;
        synchronized (g) {
            g.generation++;
            for (Waiter w : g.waiters) {
                if (w.signaled.compareAndSet(false, true)) { target = w; break; }
            }
        }
        if (target != null) {
            synchronized (target) { target.notify(); }
        }
    }

    /** Hilos apuntados en la cola de ese modelo (pruebas). */
    int waitersForTests(String modelKey) {
        Gate g = gate(modelKey);
        synchronized (g) { return g.waiters.size(); }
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
