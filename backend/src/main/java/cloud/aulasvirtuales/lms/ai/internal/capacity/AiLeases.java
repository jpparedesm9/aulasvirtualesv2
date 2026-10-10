package cloud.aulasvirtuales.lms.ai.internal.capacity;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Permisos en vuelo compartidos por todas las réplicas (ai_lease). Transacción corta con bloqueo asesor por modelo:
 * contar vivos → insertar si cabe. Liberar borra la fila y avisa (NOTIFY) a los que esperan en cualquier réplica.
 */
@Component
public class AiLeases {

    static final String CHANNEL = "ai_lease";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public AiLeases(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    /** @return id del lease, o null si ya hay {@code cap} vivos. */
    public UUID tryAcquire(String modelKey, int cap, Duration ttl) {
        return tx.execute(status -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", "ai:" + modelKey).query((rs, i) -> 1).optional();   // devuelve void: solo importa que se ejecute
            int live = jdbc.sql("SELECT count(*) FROM ai_lease WHERE model_key = :k AND expires_at > now()").param("k", modelKey)
                    .query(Integer.class).single();
            if (live >= cap) return null;
            UUID id = UUID.randomUUID();
            jdbc.sql("INSERT INTO ai_lease (id, model_key, expires_at) VALUES (:id, :k, :exp)")
                    .param("id", id).param("k", modelKey).param("exp", Timestamp.from(Instant.now().plus(ttl))).update();
            return id;
        });
    }

    public void release(UUID id, String modelKey) {
        jdbc.sql("DELETE FROM ai_lease WHERE id = :id").param("id", id).update();
        jdbc.sql("SELECT pg_notify(:ch, :k)").param("ch", CHANNEL).param("k", modelKey).query(String.class).optional();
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
