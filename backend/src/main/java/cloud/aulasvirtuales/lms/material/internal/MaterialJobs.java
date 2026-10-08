package cloud.aulasvirtuales.lms.material.internal;

import java.time.Instant;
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

    MaterialJobs(MaterialService material, JdbcTemplate jdbc) {
        this.material = material;
        this.jdbc = jdbc;
    }

    @Transactional
    public int publishDue() {
        Boolean locked = jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(hashtextextended('material-publish:' || coalesce(current_setting('app.tenant_id', true), ''), 0))",
                Boolean.class);
        if (!Boolean.TRUE.equals(locked)) return 0;
        return material.publishDue(Instant.now());
    }
}
