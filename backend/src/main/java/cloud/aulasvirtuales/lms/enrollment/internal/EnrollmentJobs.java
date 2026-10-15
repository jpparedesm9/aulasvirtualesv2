package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Cuerpo de las tareas periódicas. El bloqueo asesor de transacción evita que dos instancias de la aplicación
 * reconcilien a la vez la misma institución (la que no lo obtiene simplemente lo omite). La reparación de matrículas por
 * membresía corre DESPUÉS de esa transacción y en lotes propios: no retiene el bloqueo ni una transacción sobre toda la institución.
 */
@Component
public class EnrollmentJobs {
    private final EnrollmentService enrollment;
    private final MembershipEnrollmentSync membershipSync;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    EnrollmentJobs(EnrollmentService enrollment, MembershipEnrollmentSync membershipSync, JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.enrollment = enrollment;
        this.membershipSync = membershipSync;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
    }

    public void reconcile(boolean syncCohorts) {
        boolean ran = Boolean.TRUE.equals(tx.execute(status -> {
            Boolean locked = jdbc.queryForObject(
                    "SELECT pg_try_advisory_xact_lock(hashtextextended('enrollment-reconcile:' || coalesce(current_setting('app.tenant_id', true), ''), 0))",
                    Boolean.class);
            if (!Boolean.TRUE.equals(locked)) return false;
            enrollment.reconcile();
            if (syncCohorts) enrollment.syncAllCohortMethods();
            return true;
        }));
        if (ran && syncCohorts) membershipSync.repair(TenantContext.require());
    }
}
