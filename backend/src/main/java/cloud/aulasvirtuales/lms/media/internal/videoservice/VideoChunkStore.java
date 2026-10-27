package cloud.aulasvirtuales.lms.media.internal.videoservice;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Chunks del análisis de cada vídeo ({@code media_video_chunk}, RLS forzada) y la conservación de sus vectores
 * ({@code media_video_chunk_embedding}). Exige la transacción del llamador ({@link Propagation#MANDATORY}): la sustitución entera es atómica.
 */
@Component
public class VideoChunkStore {

    private static final String UPSERT = """
            INSERT INTO media_video_chunk (id, tenant_id, video_id, arev, chunk_id, kind, chapter, start_sec, end_sec, text, lang, text_hash)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (video_id, chunk_id) DO UPDATE
               SET arev = EXCLUDED.arev, kind = EXCLUDED.kind, chapter = EXCLUDED.chapter, start_sec = EXCLUDED.start_sec,
                   end_sec = EXCLUDED.end_sec, text = EXCLUDED.text, lang = EXCLUDED.lang, text_hash = EXCLUDED.text_hash""";

    /**
     * Vectores de chunks que ya no se van a conservar (de otro {@code arev} o desaparecidos) cuyo texto es idéntico ({@code text_hash}) al de
     * un chunk nuevo que aún no tiene vector: candidatos a pasar al chunk nuevo en vez de volver a pagar el embedding.
     */
    private static final String CARRY_CANDIDATES = """
            SELECT o.id AS old_id, n.id AS new_id
              FROM media_video_chunk n
              JOIN media_video_chunk o ON o.video_id = n.video_id AND o.text_hash = n.text_hash AND NOT (o.chunk_id = ANY (?))
              JOIN media_video_chunk_embedding e ON e.chunk_id = o.id
             WHERE n.video_id = ? AND n.chunk_id = ANY (?)
               AND NOT EXISTS (SELECT 1 FROM media_video_chunk_embedding x WHERE x.chunk_id = n.id)
             ORDER BY n.start_sec, n.chunk_id, o.chunk_id""";

    private final JdbcTemplate jdbc;

    public VideoChunkStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /**
     * Deja como chunks del vídeo exactamente {@code lines} (todas del {@code arev} dado). Orden, dentro de la transacción del llamador:
     * <ol>
     *   <li><i>upsert</i> por {@code (video_id, chunk_id)} con {@code text_hash = sha256(text)}: un chunk que ya existía conserva su fila
     *       y, si su texto no cambió, su vector;</li>
     *   <li>se borran los vectores cuyo {@code text_hash} ya no coincide con el de su chunk (texto cambiado: se reindexa);</li>
     *   <li>un chunk nuevo sin vector hereda el de un chunk saliente con el mismo {@code text_hash} (p. ej. el mismo texto en el {@code arev}
     *       siguiente, cuyo {@code chunk_id} cambia): cada vector se hereda una sola vez;</li>
     *   <li>solo entonces se borran los chunks que no están en {@code lines} (otros {@code arev}); la cascada se lleva sus vectores.</li>
     * </ol>
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void replace(UUID videoId, UUID tenantId, int arev, List<ChunkLine> lines) {
        String[] ids = lines.stream().map(ChunkLine::chunkId).toArray(String[]::new);
        jdbc.batchUpdate(UPSERT, lines, 500, (ps, c) -> {
            ps.setObject(1, UUID.randomUUID());
            ps.setObject(2, tenantId);
            ps.setObject(3, videoId);
            ps.setInt(4, arev);
            ps.setString(5, c.chunkId());
            ps.setString(6, c.kind());
            if (c.chapter() == null) ps.setNull(7, Types.INTEGER);
            else ps.setInt(7, c.chapter());
            ps.setBigDecimal(8, BigDecimal.valueOf(c.startSec()));
            ps.setBigDecimal(9, BigDecimal.valueOf(c.endSec()));
            ps.setString(10, c.text());
            ps.setString(11, c.lang());
            ps.setBytes(12, sha256(c.text()));
        });
        jdbc.update("""
                DELETE FROM media_video_chunk_embedding e USING media_video_chunk c
                 WHERE e.chunk_id = c.id AND c.video_id = ? AND e.text_hash <> c.text_hash""", videoId);
        List<UUID[]> moves = new ArrayList<>();
        Set<UUID> used = new HashSet<>();
        Set<UUID> filled = new HashSet<>();
        jdbc.query(CARRY_CANDIDATES, rs -> {
            UUID old = rs.getObject("old_id", UUID.class);
            UUID next = rs.getObject("new_id", UUID.class);
            if (!used.contains(old) && !filled.contains(next)) {
                used.add(old);
                filled.add(next);
                moves.add(new UUID[]{old, next});
            }
        }, ids, videoId, ids);
        if (!moves.isEmpty()) {
            jdbc.batchUpdate("UPDATE media_video_chunk_embedding SET chunk_id = ? WHERE chunk_id = ?", moves, 500, (ps, m) -> {
                ps.setObject(1, m[1]);
                ps.setObject(2, m[0]);
            });
        }
        jdbc.update("DELETE FROM media_video_chunk WHERE video_id = ? AND NOT (chunk_id = ANY (?))", videoId, ids);
    }

    static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
