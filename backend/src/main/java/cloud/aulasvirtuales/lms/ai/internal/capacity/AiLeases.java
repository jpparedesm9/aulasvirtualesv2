package cloud.aulasvirtuales.lms.ai.internal.capacity;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Permisos en vuelo compartidos por todas las réplicas (ai_lease). Transacción corta con bloqueo asesor por modelo:
 * contar vivos → insertar si cabe. Liberar borra la fila y avisa (NOTIFY) a los que esperan en cualquier réplica.
 * Adquirir y liberar corren en su PROPIA transacción (REQUIRES_NEW), aunque el llamador tenga una abierta: el bloqueo asesor
 * se suelta al terminar la operación y una liberación no se difiere ni se pierde por el rollback del llamador. La caducidad
 * se calcula con el reloj de la BD, el mismo que decide quién está vivo.
 */
@Component
public class AiLeases {

    static final String CHANNEL = "ai_lease";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public AiLeases(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** @return id del lease, o null si ya hay {@code cap} vivos. */
    public UUID tryAcquire(String modelKey, int cap, Duration ttl) {
        return tx.execute(status -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", "ai:" + modelKey).query((rs, i) -> 1).optional();   // devuelve void: solo importa que se ejecute
            int live = jdbc.sql("SELECT count(*) FROM ai_lease WHERE model_key = :k AND expires_at > now()").param("k", modelKey)
                    .query(Integer.class).single();
            if (live >= cap) return null;
            UUID id = UUID.randomUUID();
            jdbc.sql("INSERT INTO ai_lease (id, model_key, expires_at) VALUES (:id, :k, now() + (:ttlMs * interval '1 millisecond'))")
                    .param("id", id).param("k", modelKey).param("ttlMs", ttl.toMillis()).update();
            return id;
        });
    }

    /** Borra la fila y emite el NOTIFY en una sola sentencia y transacción: el aviso sale al confirmarse el borrado. */
    public void release(UUID id, String modelKey) {
        tx.executeWithoutResult(status -> jdbc.sql(
                        "WITH d AS (DELETE FROM ai_lease WHERE id = :id RETURNING 1) SELECT pg_notify(:ch, :k)")
                .param("id", id).param("ch", CHANNEL).param("k", modelKey).query((rs, i) -> 1).optional());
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
