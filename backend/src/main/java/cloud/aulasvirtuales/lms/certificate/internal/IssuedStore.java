package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.EnumMap;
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
 * Class: IssuedStore
 *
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

    /** Una fila de «Mis certificados», con lo impreso en la foto. {@code hours}: nula si la plantilla no la imprimió. */
    record Mine(UUID id, String code, CertificateType type, String status, String courseName, BigDecimal hours, Instant issuedAt,
                String verificationUrl) { }

    /** Una fila de la lista de la institución. */
    record Listed(UUID id, String code, CertificateType type, String status, String participantName, String courseName, Instant issuedAt,
                  boolean manual, Instant revokedAt) { }

    /** Filtros de la lista de la institución; todos opcionales. {@code codeLike}/{@code textLike}: ya con comodines y escapados. */
    record Filter(String codeLike, String textLike, String status, UUID courseId, Instant from, Instant to) { }

    record Found(List<Listed> items, long total) { }

    /**
     * Lo que enseña la verificación pública, de la foto: los datos que la plantilla apagó llegan nulos ({@code nationalId} entero: quien
     * llama lo enmascara). Nunca lleva el motivo de revocación.
     */
    record Verified(String code, CertificateType type, String status, Instant issuedAt, Instant revokedAt, UUID pdfAssetId,
                    String participantName, String nationalId, String courseName, BigDecimal hours, LocalDate start, LocalDate end) { }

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

    /** La nota impresa en la foto guardada ({@code gradePercent}); nula si no se imprimió o el certificado no existe. */
    @Transactional(readOnly = true)
    Integer printedGrade(UUID id) {
        return jdbc.sql("SELECT (snapshot ->> 'gradePercent')::int FROM certificate WHERE id = :id")
                .param("id", id).query(Integer.class).optional().orElse(null);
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

    /**
     * El certificado más reciente de cada tipo de estas personas en el curso: el vigente y, si no hay, el último revocado (a lo sumo
     * uno vigente por tipo). Una consulta para todas.
     */
    @Transactional(readOnly = true)
    Map<UUID, Map<CertificateType, IssuedRef>> latestByUser(UUID courseId, Collection<UUID> userIds) {
        Map<UUID, Map<CertificateType, IssuedRef>> out = new HashMap<>();
        if (userIds.isEmpty()) return out;
        jdbc.sql("""
                SELECT DISTINCT ON (user_id, type) user_id, type, id, code, status, issued_at FROM certificate
                 WHERE course_id = :course AND user_id = ANY(CAST(:users AS uuid[]))
                 ORDER BY user_id, type, (status = 'VALID') DESC, issued_at DESC, id""")
                .param("course", courseId).param("users", userIds.toArray(UUID[]::new))
                .query(rs -> {
                    out.computeIfAbsent(rs.getObject("user_id", UUID.class), u -> new EnumMap<>(CertificateType.class))
                            .put(CertificateType.valueOf(rs.getString("type")), new IssuedRef(rs.getObject("id", UUID.class),
                                    rs.getString("code"), rs.getString("status"), rs.getTimestamp("issued_at").toInstant()));
                });
        return out;
    }

    /** El certificado de la institución actual con ese código exacto ({@code XXXX-XXXX-XXXX}, por el índice único), para la verificación. */
    @Transactional(readOnly = true)
    Optional<Verified> verified(String code) {
        return jdbc.sql("""
                SELECT code, type, status, issued_at, revoked_at, pdf_asset_id, snapshot ->> 'participantName' AS participant_name,
                       snapshot ->> 'nationalId' AS national_id, snapshot ->> 'courseName' AS course_name,
                       (snapshot ->> 'hours')::numeric AS hours, (snapshot ->> 'startDate')::date AS start_date,
                       (snapshot ->> 'endDate')::date AS end_date
                  FROM certificate WHERE code = :code""")
                .param("code", code)
                .query((rs, n) -> new Verified(rs.getString("code"), CertificateType.valueOf(rs.getString("type")), rs.getString("status"),
                        rs.getTimestamp("issued_at").toInstant(),
                        rs.getTimestamp("revoked_at") == null ? null : rs.getTimestamp("revoked_at").toInstant(),
                        rs.getObject("pdf_asset_id", UUID.class), rs.getString("participant_name"), rs.getString("national_id"),
                        rs.getString("course_name"), rs.getBigDecimal("hours"), rs.getObject("start_date", LocalDate.class),
                        rs.getObject("end_date", LocalDate.class)))
                .optional();
    }

    /** Los certificados de la persona, vigentes y revocados, el más reciente primero. */
    @Transactional(readOnly = true)
    List<Mine> mine(UUID userId) {
        return jdbc.sql("""
                SELECT id, code, type, status, issued_at, snapshot ->> 'courseName' AS course_name,
                       (snapshot ->> 'hours')::numeric AS hours, snapshot ->> 'verificationUrl' AS verification_url
                  FROM certificate WHERE user_id = :user ORDER BY issued_at DESC, id""")
                .param("user", userId)
                .query((rs, n) -> new Mine(rs.getObject("id", UUID.class), rs.getString("code"), CertificateType.valueOf(rs.getString("type")),
                        rs.getString("status"), rs.getString("course_name"), rs.getBigDecimal("hours"),
                        rs.getTimestamp("issued_at").toInstant(), rs.getString("verification_url"))).list();
    }

    /** Página de la lista de la institución, la más reciente primero, y el total que cumple los filtros. */
    @Transactional(readOnly = true)
    Found search(Filter f, int offset, int limit) {
        String where = """
                 WHERE (CAST(:status AS text) IS NULL OR status = :status)
                   AND (CAST(:course AS uuid) IS NULL OR course_id = :course)
                   AND (CAST(:from AS timestamptz) IS NULL OR issued_at >= :from)
                   AND (CAST(:to AS timestamptz) IS NULL OR issued_at < :to)
                   AND (CAST(:text AS text) IS NULL
                        OR replace(code, '-', '') LIKE :code ESCAPE '\\'
                        OR snapshot ->> 'participantName' ILIKE :text ESCAPE '\\'
                        OR snapshot ->> 'courseName' ILIKE :text ESCAPE '\\')""";
        long total = bind(jdbc.sql("SELECT count(*) FROM certificate " + where), f).query(Long.class).single();
        List<Listed> items = bind(jdbc.sql("""
                SELECT id, code, type, status, issued_at, manual, revoked_at, snapshot ->> 'participantName' AS participant_name,
                       snapshot ->> 'courseName' AS course_name FROM certificate""" + " " + where
                + " ORDER BY issued_at DESC, id LIMIT :limit OFFSET :offset"), f)
                .param("limit", limit).param("offset", offset)
                .query((rs, n) -> new Listed(rs.getObject("id", UUID.class), rs.getString("code"), CertificateType.valueOf(rs.getString("type")),
                        rs.getString("status"), rs.getString("participant_name"), rs.getString("course_name"),
                        rs.getTimestamp("issued_at").toInstant(), rs.getBoolean("manual"),
                        rs.getTimestamp("revoked_at") == null ? null : rs.getTimestamp("revoked_at").toInstant())).list();
        return new Found(items, total);
    }

    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, Filter f) {
        return spec.param("status", f.status(), java.sql.Types.VARCHAR).param("course", f.courseId(), java.sql.Types.OTHER)
                .param("from", f.from() == null ? null : Timestamp.from(f.from()), java.sql.Types.TIMESTAMP)
                .param("to", f.to() == null ? null : Timestamp.from(f.to()), java.sql.Types.TIMESTAMP)
                .param("text", f.textLike(), java.sql.Types.VARCHAR).param("code", f.codeLike() == null ? "" : f.codeLike());
    }

    private static Issued map(ResultSet rs) throws SQLException {
        return new Issued(rs.getObject("id", UUID.class), rs.getObject("course_id", UUID.class), rs.getObject("user_id", UUID.class),
                CertificateType.valueOf(rs.getString("type")), rs.getString("code"), rs.getString("status"),
                rs.getTimestamp("issued_at").toInstant(), rs.getObject("pdf_asset_id", UUID.class));
    }
}
