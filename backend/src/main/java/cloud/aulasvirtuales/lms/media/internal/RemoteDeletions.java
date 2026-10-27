package cloud.aulasvirtuales.lms.media.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cola global de borrados remotos (tabla media_remote_deletion, sin RLS: solo proveedor, biblioteca/proyecto e id). La procesa MediaJobs.
 * Para Bunny library_id es la biblioteca; para VIDEO_SERVICE es el project_id (prj_…).
 */
@Component
public class RemoteDeletions {

    private final JdbcTemplate jdbc;

    public RemoteDeletions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Idempotente; participa en la transacción en curso (si se deshace, no queda nada encolado). */
    public void enqueue(String provider, String libraryId, String externalId) {
        if (provider == null || provider.isBlank() || libraryId == null || libraryId.isBlank() || externalId == null || externalId.isBlank()) return;
        jdbc.update("INSERT INTO media_remote_deletion(id, provider, library_id, external_id) VALUES (?, ?, ?, ?) ON CONFLICT (library_id, external_id) DO NOTHING",
                UUID.randomUUID(), provider, libraryId, externalId);
    }

    public record Due(UUID id, String provider, String libraryId, String externalId, int attempts) { }

    /**
     * Reclama hasta {@code limit} borrados vencidos (FOR UPDATE SKIP LOCKED: varias réplicas se los reparten) y programa ya el
     * siguiente intento: min(6 h, 1 min · 2^intentos). Si el proceso muere a mitad, el borrado vuelve a vencer solo. El exponente se
     * acota a 10 (2^9 min ya pasa de 6 h): least() evalúa ambos lados y con ~37 intentos {@code interval * double} desborda
     * («interval out of range»), lo que tumbaría el UPDATE del lote entero y bloquearía la cola de todas las instituciones.
     */
    @Transactional
    public List<Due> claim(int limit) {
        return jdbc.query("""
                UPDATE media_remote_deletion d
                   SET attempts = d.attempts + 1,
                       next_attempt_at = now() + least(interval '6 hours', interval '1 minute' * power(2, least(d.attempts, 10)))
                 WHERE d.id IN (SELECT id FROM media_remote_deletion WHERE next_attempt_at <= now()
                                ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING d.id, d.provider, d.library_id, d.external_id, d.attempts""",
                (rs, i) -> new Due(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5)), limit);
    }

    public void done(UUID id) { jdbc.update("DELETE FROM media_remote_deletion WHERE id = ?", id); }

    /** Solo anota el error (recortado a 200 caracteres): el siguiente intento ya lo programó {@link #claim}. */
    public void failed(UUID id, String error) {
        String e = error == null ? "" : error;
        if (e.length() > 200) e = e.substring(0, Character.isHighSurrogate(e.charAt(199)) ? 199 : 200);   // nunca parte un par sustituto
        jdbc.update("UPDATE media_remote_deletion SET last_error = ? WHERE id = ?", e, id);
    }
}
