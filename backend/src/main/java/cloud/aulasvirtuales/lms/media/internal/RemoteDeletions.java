package cloud.aulasvirtuales.lms.media.internal;

import java.time.Duration;
import java.util.Collection;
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

    /**
     * Marca de {@code last_error} de un borrado del servicio de vídeo que ya respondió 200 y espera su reintento de cortesía (spec
     * VIDEO_SERVICE §3.6: un PUT tardío con una URL ya emitida podría dejar un huérfano). Se conserva como prefijo si ese reintento falla.
     */
    static final String COURTESY = "cortesía";

    /** {@code courtesy}: el servicio ya lo borró una vez; el siguiente 200/404 lo da por hecho. */
    public record Due(UUID id, String provider, String libraryId, String externalId, int attempts, boolean courtesy) { }

    /**
     * Reclama hasta {@code limit} borrados vencidos de {@code providers} (FOR UPDATE SKIP LOCKED: varias réplicas se los reparten) y
     * programa ya el siguiente intento: min(6 h, 1 min · 2^intentos). Solo se reclaman los proveedores que el llamador sabe procesar
     * (los configurados): los demás no gastan intentos ni esperas. Si el proceso muere a mitad, el borrado vuelve a vencer solo. El
     * exponente se acota a 10 (2^9 min ya pasa de 6 h): least() evalúa ambos lados y con ~37 intentos {@code interval * double}
     * desborda («interval out of range»), lo que tumbaría el UPDATE del lote entero y bloquearía la cola de todas las instituciones.
     */
    @Transactional
    public List<Due> claim(int limit, Collection<String> providers) {
        if (providers.isEmpty()) return List.of();
        return jdbc.query("""
                UPDATE media_remote_deletion d
                   SET attempts = d.attempts + 1,
                       next_attempt_at = now() + least(interval '6 hours', interval '1 minute' * power(2, least(d.attempts, 10)))
                 WHERE d.id IN (SELECT id FROM media_remote_deletion WHERE next_attempt_at <= now() AND provider = ANY (?)
                                ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING d.id, d.provider, d.library_id, d.external_id, d.attempts, coalesce(d.last_error LIKE ? || '%', false)""",
                (rs, i) -> new Due(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getBoolean(6)),
                providers.toArray(String[]::new), limit, COURTESY);
    }

    public void done(UUID id) { jdbc.update("DELETE FROM media_remote_deletion WHERE id = ?", id); }

    /** El servicio respondió 200: un único reintento de cortesía dentro de {@code delay} (sustituye la espera que programó {@link #claim}). */
    public void courtesyRetry(UUID id, Duration delay) {
        jdbc.update("UPDATE media_remote_deletion SET next_attempt_at = now() + make_interval(secs => ?), last_error = ? WHERE id = ?",
                (double) delay.toSeconds(), COURTESY, id);
    }

    /**
     * Solo anota el error (recortado a 200 caracteres): el siguiente intento ya lo programó {@link #claim}. Un borrado que esperaba su
     * reintento de cortesía conserva la marca delante del error.
     */
    public void failed(UUID id, String error) {
        String e = error == null ? "" : error;
        jdbc.update("""
                UPDATE media_remote_deletion
                   SET last_error = CASE WHEN last_error LIKE ? || '%' THEN ? ELSE ? END
                 WHERE id = ?""", COURTESY, clip(COURTESY + ": " + e), clip(e), id);
    }

    /** Recorta a 200 caracteres sin partir un par sustituto. */
    private static String clip(String e) {
        if (e.length() <= 200) return e;
        return e.substring(0, Character.isHighSurrogate(e.charAt(199)) ? 199 : 200);
    }
}
