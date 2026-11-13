package cloud.aulasvirtuales.lms.quiz.internal.importing;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Importaciones pendientes de confirmar ({@code quiz_import}, RLS forzada): el archivo de cada vista previa, de su autor y su curso,
 * hasta que vence ({@value #TTL_MINUTES} min, con el reloj de la base). En la base y no en memoria porque el backend corre con varias
 * réplicas: la confirmación puede llegar a otra. Como el resto de stores, cada método corre en la transacción en curso.
 */
@Component
class ImportStore {

    static final int TTL_MINUTES = 15;

    /** Una importación pendiente; {@code expired} según el reloj de la base. */
    record Pending(UUID id, UUID courseId, UUID userId, String format, byte[] content, boolean expired) { }

    private final JdbcClient jdbc;

    ImportStore(JdbcTemplate template) {
        this.jdbc = JdbcClient.create(template);
    }

    /** Quita las vencidas de la institución y la anterior de esta persona en este curso (una pendiente por persona y curso). */
    @Transactional
    void purge(UUID userId, UUID courseId) {
        jdbc.sql("DELETE FROM quiz_import WHERE expires_at <= now() OR (user_id = :user AND course_id = :course)")
                .param("user", userId).param("course", courseId).update();
    }

    /** Quita las vencidas de la institución; devuelve cuántas. */
    @Transactional
    int purgeExpired() {
        return jdbc.sql("DELETE FROM quiz_import WHERE expires_at <= now()").update();
    }

    @Transactional
    UUID insert(UUID courseId, UUID userId, String format, byte[] content) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO quiz_import (id, tenant_id, course_id, user_id, format, content, expires_at)
                VALUES (:id, :tenant, :course, :user, :format, :content, now() + make_interval(mins => :ttl))""")
                .param("id", id).param("tenant", TenantContext.require()).param("course", courseId).param("user", userId)
                .param("format", format).param("content", content).param("ttl", TTL_MINUTES).update();
        return id;
    }

    @Transactional(readOnly = true)
    Optional<Pending> find(UUID id) {
        return jdbc.sql("SELECT id, course_id, user_id, format, content, expires_at <= now() AS expired FROM quiz_import WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new Pending(rs.getObject("id", UUID.class), rs.getObject("course_id", UUID.class),
                        rs.getObject("user_id", UUID.class), rs.getString("format"), rs.getBytes("content"), rs.getBoolean("expired")))
                .optional();
    }

    /** Bloquea la fila hasta el fin de la transacción (dos confirmaciones a la vez: la segunda ya no la encuentra). ¿Existía? */
    @Transactional
    boolean lock(UUID id) {
        return !jdbc.sql("SELECT 1 FROM quiz_import WHERE id = :id FOR UPDATE").param("id", id).query(Integer.class).list().isEmpty();
    }

    @Transactional
    void delete(UUID id) {
        jdbc.sql("DELETE FROM quiz_import WHERE id = :id").param("id", id).update();
    }
}
