package cloud.aulasvirtuales.lms.material.internal;

import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cuerpo transaccional de la tarea periódica. El bloqueo asesor de transacción evita que dos instancias materialicen a la vez
 * la misma institución (la que no lo obtiene simplemente la omite), como EnrollmentJobs.
 */
@Component
public class MaterialJobs {
    private final MaterialService material;
    private final JdbcTemplate jdbc;
    private final Duration staleUploadAge;
    private final Duration orphanAssetAge;

    MaterialJobs(MaterialService material, JdbcTemplate jdbc,
                 @Value("${app.material.stale-upload-age:PT48H}") Duration staleUploadAge,
                 @Value("${app.material.orphan-asset-age:PT24H}") Duration orphanAssetAge) {
        this.material = material;
        this.jdbc = jdbc;
        this.staleUploadAge = staleUploadAge;
        this.orphanAssetAge = orphanAssetAge;
    }

    @Transactional
    public int publishDue() {
        Boolean locked = jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(hashtextextended('material-publish:' || coalesce(current_setting('app.tenant_id', true), ''), 0))",
                Boolean.class);
        if (!Boolean.TRUE.equals(locked)) return 0;
        return material.publishDue(Instant.now());
    }

    /**
     * Cleanup of what was abandoned (video uploads, PENDING assets and orphan material). No transaction here: the re-read in the video
     * service goes outside any transaction and {@link MaterialService#cleanup} takes the single-instance lock per institution.
     */
    public MaterialService.CleanupResult cleanup() {
        return material.cleanup(Instant.now(), staleUploadAge, orphanAssetAge);
    }
}
