package cloud.aulasvirtuales.lms.enrollment.internal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cuerpo transaccional de las tareas periódicas. El bloqueo asesor de transacción evita que dos instancias de la aplicación
 * reconcilien a la vez la misma institución (la que no lo obtiene simplemente lo omite).
 */
@Component
public class EnrollmentJobs {
    private final EnrollmentService enrollment;
    private final JdbcTemplate jdbc;

    EnrollmentJobs(EnrollmentService enrollment, JdbcTemplate jdbc) {
        this.enrollment = enrollment;
        this.jdbc = jdbc;
    }

    @Transactional
    public void reconcile(boolean syncCohorts) {
        Boolean locked = jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(hashtextextended('enrollment-reconcile:' || coalesce(current_setting('app.tenant_id', true), ''), 0))",
                Boolean.class);
        if (!Boolean.TRUE.equals(locked)) return;
        enrollment.reconcile();
        if (syncCohorts) enrollment.syncAllCohortMethods();
    }
}
