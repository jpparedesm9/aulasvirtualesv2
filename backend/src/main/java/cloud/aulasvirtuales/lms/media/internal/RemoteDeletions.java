package cloud.aulasvirtuales.lms.media.internal;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Cola global de borrados en Bunny (tabla media_remote_deletion, sin RLS: solo biblioteca y GUID). La procesa MediaJobs. */
@Component
public class RemoteDeletions {

    private final JdbcTemplate jdbc;

    public RemoteDeletions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Idempotente; participa en la transacción en curso (si se deshace, no queda nada encolado). */
    public void enqueue(String libraryId, String externalId) {
        if (libraryId == null || libraryId.isBlank() || externalId == null || externalId.isBlank()) return;
        jdbc.update("INSERT INTO media_remote_deletion(id, library_id, external_id) VALUES (?, ?, ?) ON CONFLICT (library_id, external_id) DO NOTHING",
                UUID.randomUUID(), libraryId, externalId);
    }
}
