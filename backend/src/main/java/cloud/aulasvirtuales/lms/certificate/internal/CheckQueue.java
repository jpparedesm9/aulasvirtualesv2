package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: CheckQueue
 *
 * Cola de personas a re-evaluar ({@code certificate_check}) y hasta dónde llegó el barrido de cierres ({@code certificate_sweep}), con
 * RLS forzada. Solo encola un acto sobre la persona (spec frente C §4.6): {@link CertificateTriggers} y el barrido de
 * {@link CertificateJobs}; ninguna ruta del personal.
 */
@Component
class CheckQueue {

    /** Una persona pendiente de re-evaluar en un curso. */
    record Check(UUID courseId, UUID userId) { }

    /** La fila bloqueada: intentos fallidos y cuándo se encoló (el último acto de la persona). */
    record Pending(int attempts, Instant enqueuedAt) { }

    private final JdbcClient jdbc;

    CheckQueue(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /**
     * Encola a estas personas del curso solo si el curso tiene algún tipo de certificado activo; devuelve cuántas filas escribió. Corre
     * en la transacción de quien llama, que tiene que existir (sin anotación a propósito: así un fallo no marca para deshacer la
     * transacción del acto, ver {@link CertificateTriggers}). Si la persona ya estaba en la cola renueva su fila ({@code enqueued_at},
     * intentos a cero) en vez de no hacer nada: esa escritura espera a que el trabajo suelte la fila si la está procesando, de modo que
     * un acto que llega mientras se evalúa a la persona nunca se pierde (el trabajo borra la fila y este alta la vuelve a crear). La
     * renovación también quita la espera de un reintento ({@code retry_at}): el acto nuevo se revisa en la próxima vuelta.
     */
    int enqueue(UUID courseId, Collection<UUID> userIds) {
        if (userIds.isEmpty()) return 0;
        // sin repetidos (ON CONFLICT DO UPDATE no admite dos veces la misma fila) y en un orden fijo, para que dos altas no se crucen
        UUID[] users = new TreeSet<>(userIds).toArray(UUID[]::new);
        return jdbc.sql("""
                INSERT INTO certificate_check (tenant_id, course_id, user_id)
                SELECT :tenant, :course, u FROM unnest(CAST(:users AS uuid[])) WITH ORDINALITY AS t(u, n)
                 WHERE EXISTS (SELECT 1 FROM course_certificate c
                                WHERE c.course_id = :course AND (c.participation_enabled OR c.approval_enabled))
                 ORDER BY n
                ON CONFLICT (course_id, user_id) DO UPDATE SET enqueued_at = now(), attempts = 0, retry_at = NULL""")
                .param("tenant", TenantContext.require()).param("course", courseId).param("users", users).update();
    }

    /**
     * Las {@code max} filas más antiguas que ya tocan a {@code now} (sin reintento pendiente o con su espera cumplida), sin bloquearlas
     * (cada una se bloquea al procesarla, ver {@link #lock}).
     */
    @Transactional(readOnly = true)
    List<Check> due(Instant now, int max) {
        return jdbc.sql("""
                SELECT course_id, user_id FROM certificate_check WHERE retry_at IS NULL OR retry_at <= :now
                 ORDER BY enqueued_at, course_id, user_id LIMIT :max""")
                .param("now", Timestamp.from(now)).param("max", max)
                .query((rs, n) -> new Check(rs.getObject("course_id", UUID.class), rs.getObject("user_id", UUID.class)))
                .list();
    }

    /**
     * Bloquea la fila hasta el final de la transacción y devuelve sus intentos fallidos y cuándo se encoló; vacío si ya no existe o la
     * tiene otra transacción (otro trabajo, o un acto que la está renovando: se verá en la próxima vuelta).
     */
    @Transactional
    Optional<Pending> lock(UUID courseId, UUID userId) {
        return jdbc.sql("""
                SELECT attempts, enqueued_at FROM certificate_check WHERE course_id = :course AND user_id = :user FOR UPDATE SKIP LOCKED""")
                .param("course", courseId).param("user", userId)
                .query((rs, n) -> new Pending(rs.getInt("attempts"), rs.getTimestamp("enqueued_at").toInstant()))
                .optional();
    }

    @Transactional
    void delete(UUID courseId, UUID userId) {
        jdbc.sql("DELETE FROM certificate_check WHERE course_id = :course AND user_id = :user")
                .param("course", courseId).param("user", userId).update();
    }

    /** Un intento fallido más; la fila sigue en la cola, pero no se vuelve a intentar antes de {@code retryAt}. */
    @Transactional
    void failed(UUID courseId, UUID userId, Instant retryAt) {
        jdbc.sql("UPDATE certificate_check SET attempts = attempts + 1, retry_at = :retry WHERE course_id = :course AND user_id = :user")
                .param("retry", Timestamp.from(retryAt)).param("course", courseId).param("user", userId).update();
    }

    /** Hasta dónde se barrieron los cierres de actividades, bloqueando la fila; vacío si nunca se barrió. */
    @Transactional
    Optional<Instant> closedUntil() {
        return jdbc.sql("SELECT closed_until FROM certificate_sweep FOR UPDATE").query(Timestamp.class).optional().map(Timestamp::toInstant);
    }

    @Transactional
    void closeUntil(Instant until) {
        jdbc.sql("""
                INSERT INTO certificate_sweep (tenant_id, closed_until) VALUES (:tenant, :until)
                ON CONFLICT (tenant_id) DO UPDATE SET closed_until = EXCLUDED.closed_until""")
                .param("tenant", TenantContext.require()).param("until", Timestamp.from(until)).update();
    }
}
