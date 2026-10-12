package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Espacios del foro (tabla forum_space, RLS forzada), uno por curso, creados al primer acceso. Como el resto de stores, cada
 * método corre en una transacción JPA (es la que lleva app.tenant_id a la conexión), con el tenant de {@link TenantContext}.
 */
@Component
public class SpaceStore {

    private record Row(UUID id, Timestamp reopenedAt) { }

    private final JdbcClient jdbc;
    private final TransactionTemplate requiresNew;

    public SpaceStore(JdbcTemplate template, PlatformTransactionManager txManager) {
        this.jdbc = JdbcClient.create(template);
        this.requiresNew = new TransactionTemplate(txManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Devuelve el espacio del curso, creándolo si no existe. La lectura va primero y sirve dentro de transacciones de solo
     * lectura; la creación ({@code INSERT … ON CONFLICT DO NOTHING} y relectura) va en su propia transacción, así dos accesos
     * simultáneos acaban en la misma fila. Escribible: {@code courseEndAt == null || now < courseEndAt || reopened_at != null}.
     */
    @Transactional(readOnly = true)
    public SpaceView ensure(UUID courseId, Instant courseEndAt, Instant now) {
        Row row = find(courseId).orElseGet(() -> requiresNew.execute(s -> {
            jdbc.sql("""
                    INSERT INTO forum_space (id, tenant_id, course_id, kind) VALUES (:id, :tenant, :course, 'WALL')
                    ON CONFLICT (course_id) WHERE kind = 'WALL' DO NOTHING""")
                    .param("id", UUID.randomUUID()).param("tenant", TenantContext.require()).param("course", courseId).update();
            return find(courseId).orElseThrow();
        }));
        boolean reopened = row.reopenedAt() != null;
        boolean writable = courseEndAt == null || now.isBefore(courseEndAt) || reopened;
        return new SpaceView(row.id(), courseId, writable, reopened);
    }

    /** Reabre (o vuelve a cerrar) el espacio de un curso terminado; reabrir de nuevo conserva la fecha original. */
    @Transactional
    public void setReopened(UUID courseId, boolean reopened) {
        jdbc.sql("UPDATE forum_space SET reopened_at = CASE WHEN :reopened THEN coalesce(reopened_at, now()) END WHERE course_id = :course AND kind = 'WALL'")
                .param("reopened", reopened).param("course", courseId).update();
    }

    private Optional<Row> find(UUID courseId) {
        return jdbc.sql("SELECT id, reopened_at FROM forum_space WHERE course_id = :course AND kind = 'WALL'").param("course", courseId)
                .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getTimestamp("reopened_at"))).optional();
    }
}
