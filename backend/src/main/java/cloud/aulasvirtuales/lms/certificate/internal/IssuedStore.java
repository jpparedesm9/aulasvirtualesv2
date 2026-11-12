package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Certificados emitidos ({@code certificate}, RLS forzada); corre en la transacción en curso. El código es único en toda la instalación
 * y una institución no ve los de otra: el alta usa {@code ON CONFLICT (code) DO NOTHING} para que un choque no aborte la transacción.
 */
@Component
class IssuedStore {

    /** Una fila; {@code courseId}/{@code userId} nulos si el curso o la persona se borraron. */
    record Issued(UUID id, UUID courseId, UUID userId, CertificateType type, String code, String status, Instant issuedAt,
                  UUID pdfAssetId) {

        boolean revoked() { return "REVOKED".equals(status); }
    }

    /** Lo que se inserta al emitir; {@code issuedBy} nulo = emisión automática. */
    record NewIssued(UUID id, UUID courseId, UUID userId, CertificateType type, String code, Instant issuedAt, UUID issuedBy,
                     boolean manual, String manualNote, String snapshotJson, UUID pdfAssetId) { }

    private final JdbcClient jdbc;

    IssuedStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /**
     * Inserta un certificado VALID; {@code false} si su código ya existe (en esta institución o en otra) y no insertó nada. Un segundo
     * vigente del mismo curso, persona y tipo sí lanza ({@code certificate_valid_uq}).
     */
    @Transactional
    boolean insert(NewIssued c) {
        return jdbc.sql("""
                INSERT INTO certificate (id, tenant_id, course_id, user_id, type, code, status, issued_at, issued_by, manual, manual_note,
                                         snapshot, pdf_asset_id)
                VALUES (:id, :tenant, :course, :user, :type, :code, 'VALID', :issuedAt, :by, :manual, :note, CAST(:snapshot AS jsonb), :pdf)
                ON CONFLICT (code) DO NOTHING""")
                .param("id", c.id()).param("tenant", TenantContext.require()).param("course", c.courseId()).param("user", c.userId())
                .param("type", c.type().name()).param("code", c.code()).param("issuedAt", Timestamp.from(c.issuedAt()))
                .param("by", c.issuedBy()).param("manual", c.manual()).param("note", c.manualNote()).param("snapshot", c.snapshotJson())
                .param("pdf", c.pdfAssetId()).update() == 1;
    }

    @Transactional(readOnly = true)
    Optional<Issued> find(UUID id) {
        return jdbc.sql("SELECT id, course_id, user_id, type, code, status, issued_at, pdf_asset_id FROM certificate WHERE id = :id")
                .param("id", id).query((rs, n) -> map(rs)).optional();
    }

    /** Como {@link #find} pero bloqueando la fila hasta el final de la transacción (regenerar: dos a la vez no pierden un PDF). */
    @Transactional
    Optional<Issued> lock(UUID id) {
        return jdbc.sql("SELECT id, course_id, user_id, type, code, status, issued_at, pdf_asset_id FROM certificate WHERE id = :id FOR UPDATE")
                .param("id", id).query((rs, n) -> map(rs)).optional();
    }

    /** ¿Tiene la persona un certificado vigente de ese tipo en el curso? */
    @Transactional(readOnly = true)
    boolean hasValid(UUID courseId, UUID userId, CertificateType type) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM certificate WHERE course_id = :course AND user_id = :user AND type = :type AND status = 'VALID')""")
                .param("course", courseId).param("user", userId).param("type", type.name()).query(Boolean.class).single();
    }

    /** ¿Tiene alguna de estas personas algún certificado vigente en el curso? */
    @Transactional(readOnly = true)
    boolean anyValid(UUID courseId, Collection<UUID> userIds) {
        if (userIds.isEmpty()) return false;
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM certificate
                                WHERE course_id = :course AND user_id = ANY(CAST(:users AS uuid[])) AND status = 'VALID')""")
                .param("course", courseId).param("users", userIds.toArray(UUID[]::new)).query(Boolean.class).single();
    }

    /** Tipos de los que cada una de estas personas tiene algún certificado en el curso, vigente o revocado (sin entrada si ninguno). */
    @Transactional(readOnly = true)
    Map<UUID, Set<CertificateType>> issuedTypes(UUID courseId, Collection<UUID> userIds) {
        Map<UUID, Set<CertificateType>> out = new HashMap<>();
        if (userIds.isEmpty()) return out;
        jdbc.sql("SELECT DISTINCT user_id, type FROM certificate WHERE course_id = :course AND user_id = ANY(CAST(:users AS uuid[]))")
                .param("course", courseId).param("users", userIds.toArray(UUID[]::new))
                .query(rs -> {
                    out.computeIfAbsent(rs.getObject("user_id", UUID.class), u -> EnumSet.noneOf(CertificateType.class))
                            .add(CertificateType.valueOf(rs.getString("type")));
                });
        return out;
    }

    /** Certificados vigentes del curso de estas personas, del tipo pedido o de los dos ({@code typeOrNull} nulo). */
    @Transactional(readOnly = true)
    List<Issued> valid(UUID courseId, Collection<UUID> userIds, CertificateType typeOrNull) {
        if (userIds.isEmpty()) return List.of();
        return jdbc.sql("""
                SELECT id, course_id, user_id, type, code, status, issued_at, pdf_asset_id FROM certificate
                 WHERE course_id = :course AND user_id = ANY(CAST(:users AS uuid[])) AND status = 'VALID'
                   AND (CAST(:type AS text) IS NULL OR type = :type)
                 ORDER BY issued_at, id""")
                .param("course", courseId).param("users", userIds.toArray(UUID[]::new))
                .param("type", typeOrNull == null ? null : typeOrNull.name(), java.sql.Types.VARCHAR)
                .query((rs, n) -> map(rs)).list();
    }

    /** Cambia la foto y el PDF de un certificado vigente (regenerar); {@code false} si ya no está vigente y no tocó nada. */
    @Transactional
    boolean replace(UUID id, String snapshotJson, UUID pdfAssetId, UUID by) {
        return jdbc.sql("""
                UPDATE certificate SET snapshot = CAST(:snapshot AS jsonb), pdf_asset_id = :pdf, regenerated_at = now(), regenerated_by = :by
                 WHERE id = :id AND status = 'VALID'""")
                .param("id", id).param("snapshot", snapshotJson).param("pdf", pdfAssetId).param("by", by).update() == 1;
    }

    /** Revoca un certificado vigente; {@code false} si ya estaba revocado (o no existe) y no tocó nada. */
    @Transactional
    boolean revoke(UUID id, String reason, UUID by) {
        return jdbc.sql("""
                UPDATE certificate SET status = 'REVOKED', revoked_at = now(), revoked_by = :by, revoke_reason = :reason
                 WHERE id = :id AND status = 'VALID'""")
                .param("id", id).param("reason", reason).param("by", by).update() == 1;
    }

    private static Issued map(ResultSet rs) throws SQLException {
        return new Issued(rs.getObject("id", UUID.class), rs.getObject("course_id", UUID.class), rs.getObject("user_id", UUID.class),
                CertificateType.valueOf(rs.getString("type")), rs.getString("code"), rs.getString("status"),
                rs.getTimestamp("issued_at").toInstant(), rs.getObject("pdf_asset_id", UUID.class));
    }
}
