package cloud.aulasvirtuales.lms.ai.internal.capacity;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SQLExceptionTranslator;
import org.springframework.stereotype.Component;

/**
 * Permisos en vuelo compartidos por todas las réplicas (ai_lease). Transacción corta con bloqueo asesor por modelo:
 * contar vivos → insertar si cabe. Liberar borra la fila y avisa (NOTIFY) a los que esperan en cualquier réplica.
 * Adquirir y liberar usan una conexión NUEVA del pool ({@code dataSource.getConnection()}, JDBC plano), nunca la enlazada al
 * hilo: así no confirman ni retienen la transacción del llamador (JPA enlaza su conexión al mismo DataSource sin marcarla
 * como transacción de JDBC, y un REQUIRES_NEW de Spring la reutilizaría y le haría commit). El bloqueo asesor se suelta al
 * terminar la operación y una liberación no se difiere ni se pierde por el rollback del llamador. La caducidad se calcula
 * con el reloj de la BD, el mismo que decide quién está vivo.
 */
@Component
public class AiLeases {

    static final String CHANNEL = "ai_lease";

    private final DataSource dataSource;
    private final JdbcClient jdbc;
    private final SQLExceptionTranslator translator;

    public AiLeases(DataSource dataSource) {
        this.dataSource = dataSource;
        this.jdbc = JdbcClient.create(dataSource);
        this.translator = new JdbcTemplate(dataSource).getExceptionTranslator();
    }

    @FunctionalInterface
    private interface ConnectionWork<T> {
        T run(Connection c) throws SQLException;
    }

    /** Ejecuta en una conexión propia con commit/rollback explícitos; nunca deja escapar una SQLException comprobada. */
    private <T> T inOwnTransaction(String task, ConnectionWork<T> work) {
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                T out = work.run(c);
                c.commit();
                return out;
            } catch (SQLException | RuntimeException e) {
                try {
                    c.rollback();
                } catch (SQLException re) {
                    e.addSuppressed(re);
                }
                throw e;
            } finally {
                try {
                    c.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // la conexión se cierra a continuación; el pool la valida al reutilizarla
                }
            }
        } catch (SQLException e) {
            throw translated(task, e);
        }
    }

    private RuntimeException translated(String task, SQLException e) {
        RuntimeException t = translator.translate(task, null, e);
        return t != null ? t : new UncategorizedSQLException(task, null, e);
    }

    /** @return id del lease, o null si ya hay {@code cap} vivos. */
    public UUID tryAcquire(String modelKey, int cap, Duration ttl) {
        return inOwnTransaction("ai_lease acquire", c -> {
            try (PreparedStatement lock = c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                lock.setString(1, "ai:" + modelKey);
                lock.execute();   // devuelve void: solo importa que se ejecute
            }
            int live;
            try (PreparedStatement count = c.prepareStatement("SELECT count(*) FROM ai_lease WHERE model_key = ? AND expires_at > now()")) {
                count.setString(1, modelKey);
                try (ResultSet rs = count.executeQuery()) {
                    rs.next();
                    live = rs.getInt(1);
                }
            }
            if (live >= cap) return null;
            UUID id = UUID.randomUUID();
            try (PreparedStatement ins = c.prepareStatement(
                    "INSERT INTO ai_lease (id, model_key, expires_at) VALUES (?, ?, now() + (? * interval '1 millisecond'))")) {
                ins.setObject(1, id);
                ins.setString(2, modelKey);
                ins.setLong(3, ttl.toMillis());
                ins.executeUpdate();
            }
            return id;
        });
    }

    /** Borra la fila y emite el NOTIFY en una sola sentencia y transacción: el aviso sale al confirmarse el borrado. */
    public void release(UUID id, String modelKey) {
        inOwnTransaction("ai_lease release", c -> {
            try (PreparedStatement st = c.prepareStatement(
                    "WITH d AS (DELETE FROM ai_lease WHERE id = ? RETURNING 1) SELECT pg_notify(?, ?)")) {
                st.setObject(1, id);
                st.setString(2, CHANNEL);
                st.setString(3, modelKey);
                st.execute();
            }
            return null;
        });
    }

    /** Pid del backend de la conexión que usan adquirir/liberar (para comprobar que no es la del llamador). */
    int backendPidForTests() {
        return inOwnTransaction("ai_lease pid", c -> {
            try (PreparedStatement st = c.prepareStatement("SELECT pg_backend_pid()"); ResultSet rs = st.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        });
    }

    public int live(String modelKey) {
        return jdbc.sql("SELECT count(*) FROM ai_lease WHERE model_key = :k AND expires_at > now()").param("k", modelKey).query(Integer.class).single();
    }

    public Map<String, Integer> liveByModel() {
        Map<String, Integer> out = new LinkedHashMap<>();
        jdbc.sql("SELECT model_key, count(*) FROM ai_lease WHERE expires_at > now() GROUP BY model_key ORDER BY 1")
                .query((rs, i) -> Map.entry(rs.getString(1), rs.getInt(2))).list().forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    public int sweepExpired() {
        return jdbc.sql("DELETE FROM ai_lease WHERE expires_at <= now()").update();
    }
}
