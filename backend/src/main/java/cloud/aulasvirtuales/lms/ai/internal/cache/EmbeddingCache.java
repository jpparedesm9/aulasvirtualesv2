package cloud.aulasvirtuales.lms.ai.internal.cache;

import java.sql.Array;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Vectores por hash de texto y modelo (ai_embedding_cache, global, sin texto). */
@Component
public class EmbeddingCache {

    private final JdbcTemplate jdbc;

    public EmbeddingCache(DataSource dataSource) { this.jdbc = new JdbcTemplate(dataSource); }

    /** @return índice en {@code keys} → vector, solo para los aciertos vivos. */
    public Map<Integer, float[]> get(String modelKey, List<byte[]> keys) {
        if (keys.isEmpty()) return Map.of();
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < keys.size(); i++) index.put(java.util.HexFormat.of().formatHex(keys.get(i)), i);
        Map<Integer, float[]> out = new HashMap<>();
        jdbc.query(con -> {
            var ps = con.prepareStatement(
                    "SELECT encode(cache_key, 'hex'), vector FROM ai_embedding_cache WHERE model_key = ? AND cache_key = ANY(?) AND expires_at > now()");
            ps.setString(1, modelKey);
            ps.setArray(2, con.createArrayOf("bytea", keys.toArray(new byte[0][])));
            return ps;
        }, rs -> {
            Integer i = index.get(rs.getString(1));
            if (i != null) out.put(i, toFloats(rs.getArray(2)));
        });
        return out;
    }

    public void put(String modelKey, List<byte[]> keys, List<float[]> vectors, Duration ttl) {
        if (ttl.isZero() || ttl.isNegative() || keys.isEmpty()) return;
        Timestamp exp = Timestamp.from(Instant.now().plus(ttl));
        jdbc.batchUpdate("""
                INSERT INTO ai_embedding_cache (cache_key, model_key, vector, expires_at) VALUES (?, ?, ?, ?)
                ON CONFLICT (model_key, cache_key) DO UPDATE SET vector = excluded.vector, expires_at = excluded.expires_at, created_at = now()""",
                keys, keys.size(), (ps, key) -> {
                    int i = keys.indexOf(key);
                    ps.setBytes(1, key);
                    ps.setString(2, modelKey);
                    Float[] boxed = new Float[vectors.get(i).length];
                    for (int j = 0; j < boxed.length; j++) boxed[j] = vectors.get(i)[j];
                    ps.setArray(3, ps.getConnection().createArrayOf("float4", boxed));
                    ps.setTimestamp(4, exp);
                });
    }

    public int sweep() { return jdbc.update("DELETE FROM ai_embedding_cache WHERE expires_at <= now()"); }

    private static float[] toFloats(Array array) throws java.sql.SQLException {
        Object[] raw = (Object[]) array.getArray();
        float[] out = new float[raw.length];
        for (int i = 0; i < raw.length; i++) out[i] = ((Number) raw[i]).floatValue();
        return out;
    }
}
