package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Órdenes en bloque ({@code certificate_order}, RLS forzada). {@code user_ids} guarda, en orden, las personas resueltas al crear la
 * orden; el trabajo avanza por esa lista y {@code done + failed} es cuántas lleva.
 */
@Component
class OrderStore {

    enum Kind {
        /** Emitir a quienes cumplen y no tienen ningún certificado (vigente ni revocado) de ese tipo. */
        ISSUE_QUALIFIED,
        /** Regenerar los certificados vigentes. */
        REGENERATE;

        /** El valor que envía un cliente; otro o nulo ⇒ 422 {@code VALIDATION}. */
        static Kind parse(String value) {
            if (value != null) {
                for (Kind k : values()) if (k.name().equals(value)) return k;
            }
            throw new DomainException(ErrorCode.VALIDATION);
        }
    }

    /** {@code type} nulo = los dos tipos; {@code requestedBy} nulo si esa cuenta ya no existe. */
    record Order(UUID id, UUID courseId, Kind kind, CertificateType type, List<UUID> userIds, UUID requestedBy, String status, int done,
                 int failed) {

        int next() { return done + failed; }
    }

    private static final String SELECT = """
            SELECT o.id, o.course_id, o.kind, o.type, o.requested_by, o.status, o.done, o.failed,
                   ARRAY(SELECT CAST(e.u AS uuid) FROM jsonb_array_elements_text(o.user_ids) WITH ORDINALITY AS e(u, n) ORDER BY e.n) AS users
              FROM certificate_order o""";

    private final JdbcClient jdbc;

    OrderStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Una orden nueva; sin nadie a quien tocar nace terminada. */
    @Transactional
    void create(UUID id, UUID courseId, Kind kind, CertificateType type, List<UUID> userIds, UUID requestedBy) {
        String users = userIds.stream().map(u -> "\"" + u + "\"").collect(Collectors.joining(",", "[", "]"));
        jdbc.sql("""
                INSERT INTO certificate_order (id, tenant_id, course_id, kind, type, user_ids, requested_by, status, finished_at)
                VALUES (:id, :tenant, :course, :kind, :type, CAST(:users AS jsonb), :by, :status,
                        CASE WHEN :empty THEN now() END)""")
                .param("id", id).param("tenant", TenantContext.require()).param("course", courseId).param("kind", kind.name())
                .param("type", type == null ? null : type.name()).param("users", users).param("by", requestedBy)
                .param("status", userIds.isEmpty() ? "DONE" : "PENDING").param("empty", userIds.isEmpty()).update();
    }

    @Transactional(readOnly = true)
    Optional<Order> find(UUID id) {
        return jdbc.sql(SELECT + " WHERE o.id = :id").param("id", id).query((rs, n) -> map(rs)).optional();
    }

    /** Las órdenes sin terminar, de la más antigua a la más nueva. */
    @Transactional(readOnly = true)
    List<Order> open() {
        return jdbc.sql(SELECT + " WHERE o.status IN ('PENDING','RUNNING') ORDER BY o.created_at, o.id").query((rs, n) -> map(rs)).list();
    }

    /** Guarda el avance; {@code finished}: ya no queda nadie (DONE), si no RUNNING. */
    @Transactional
    void progress(UUID id, int done, int failed, boolean finished) {
        jdbc.sql("""
                UPDATE certificate_order SET done = :done, failed = :failed, status = CASE WHEN :finished THEN 'DONE' ELSE 'RUNNING' END,
                       finished_at = CASE WHEN :finished THEN now() END
                 WHERE id = :id""")
                .param("id", id).param("done", done).param("failed", failed).param("finished", finished).update();
    }

    private static Order map(ResultSet rs) throws SQLException {
        String type = rs.getString("type");
        Array users = rs.getArray("users");
        return new Order(rs.getObject("id", UUID.class), rs.getObject("course_id", UUID.class), Kind.valueOf(rs.getString("kind")),
                type == null ? null : CertificateType.valueOf(type), List.copyOf(Arrays.asList((UUID[]) users.getArray())),
                rs.getObject("requested_by", UUID.class), rs.getString("status"), rs.getInt("done"), rs.getInt("failed"));
    }
}
