package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.certificate.internal.render.CertificateStyle;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Plantillas de la institución ({@code certificate_template}, RLS forzada); corre en la transacción en curso. */
@Component
class TemplateStore {

    /** Una firma guardada: imagen opcional (asset PNG/JPEG público), nombre y cargo. */
    record SignatureRef(UUID assetId, String name, String role) { }

    record Template(UUID id, String name, CertificateStyle style, String accentColor, UUID logoAssetId, List<SignatureRef> signatures,
                    boolean showHours, boolean showDates, boolean showGrade, boolean showPeriod, boolean showNationalId,
                    String footerText, boolean isDefault) { }

    private static final TypeReference<List<SignatureRef>> SIGNATURES = new TypeReference<>() { };

    private static final String COLUMNS = """
            id, name, style, accent_color, logo_asset_id, signatures::text AS signatures, show_hours, show_dates, show_grade, show_period,
            show_national_id, footer_text, is_default""";

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    TemplateStore(JdbcTemplate template, ObjectMapper json) {
        this.jdbc = JdbcClient.create(template);
        this.json = json;
    }

    @Transactional(readOnly = true)
    List<Template> list() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM certificate_template ORDER BY lower(name), id").query((rs, n) -> map(rs)).list();
    }

    @Transactional(readOnly = true)
    Optional<Template> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM certificate_template WHERE id = :id").param("id", id).query((rs, n) -> map(rs)).optional();
    }

    @Transactional(readOnly = true)
    Optional<Template> findDefault() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM certificate_template WHERE is_default").query((rs, n) -> map(rs)).optional();
    }

    @Transactional(readOnly = true)
    boolean nameTaken(String name, UUID exceptId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM certificate_template WHERE lower(name) = lower(:name) AND id <> :except)")
                .param("name", name).param("except", exceptId == null ? new UUID(0, 0) : exceptId).query(Boolean.class).single();
    }

    /** Cursos que eligieron explícitamente cada plantilla (las que nadie usa no aparecen). */
    @Transactional(readOnly = true)
    Map<UUID, Integer> explicitUsage() {
        Map<UUID, Integer> usage = new HashMap<>();
        jdbc.sql("SELECT template_id, count(*) AS n FROM course_certificate WHERE template_id IS NOT NULL GROUP BY template_id")
                .query((rs, n) -> usage.put(rs.getObject("template_id", UUID.class), rs.getInt("n"))).list();
        return usage;
    }

    /** Cursos con algún tipo activo y sin plantilla elegida: usan «la de la institución». */
    @Transactional(readOnly = true)
    int enabledWithoutChoice() {
        return jdbc.sql("SELECT count(*) FROM course_certificate WHERE template_id IS NULL AND (participation_enabled OR approval_enabled)")
                .query(Integer.class).single();
    }

    @Transactional(readOnly = true)
    Optional<UUID> courseTemplateId(UUID courseId) {
        return jdbc.sql("SELECT template_id FROM course_certificate WHERE course_id = :course AND template_id IS NOT NULL")
                .param("course", courseId).query(UUID.class).optional();
    }

    /** Inserta; si {@code isDefault}, la anterior por defecto deja de serlo en la misma transacción. */
    @Transactional
    void insert(Template t) {
        if (t.isDefault()) clearDefault();
        jdbc.sql("""
                INSERT INTO certificate_template (id, tenant_id, name, style, accent_color, logo_asset_id, signatures, show_hours, show_dates,
                                                  show_grade, show_period, show_national_id, footer_text, is_default)
                VALUES (:id, :tenant, :name, :style, :accent, :logo, :signatures::jsonb, :hours, :dates, :grade, :period, :nid, :footer, :def)""")
                .param("tenant", TenantContext.require()).params(params(t)).update();
    }

    @Transactional
    void update(Template t) {
        if (t.isDefault()) clearDefault();
        jdbc.sql("""
                UPDATE certificate_template SET name = :name, style = :style, accent_color = :accent, logo_asset_id = :logo,
                       signatures = :signatures::jsonb, show_hours = :hours, show_dates = :dates, show_grade = :grade, show_period = :period,
                       show_national_id = :nid, footer_text = :footer, is_default = :def, updated_at = now()
                 WHERE id = :id""").params(params(t)).update();
    }

    @Transactional
    void delete(UUID id) { jdbc.sql("DELETE FROM certificate_template WHERE id = :id").param("id", id).update(); }

    private void clearDefault() { jdbc.sql("UPDATE certificate_template SET is_default = false WHERE is_default").update(); }

    private Map<String, Object> params(Template t) {
        Map<String, Object> p = new HashMap<>();
        p.put("id", t.id());
        p.put("name", t.name());
        p.put("style", t.style().name());
        p.put("accent", t.accentColor());
        p.put("logo", t.logoAssetId());
        p.put("signatures", json.writeValueAsString(t.signatures()));
        p.put("hours", t.showHours());
        p.put("dates", t.showDates());
        p.put("grade", t.showGrade());
        p.put("period", t.showPeriod());
        p.put("nid", t.showNationalId());
        p.put("footer", t.footerText());
        p.put("def", t.isDefault());
        return p;
    }

    private Template map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Template(rs.getObject("id", UUID.class), rs.getString("name"), CertificateStyle.valueOf(rs.getString("style")),
                rs.getString("accent_color"), rs.getObject("logo_asset_id", UUID.class),
                json.readValue(rs.getString("signatures"), SIGNATURES), rs.getBoolean("show_hours"), rs.getBoolean("show_dates"),
                rs.getBoolean("show_grade"), rs.getBoolean("show_period"), rs.getBoolean("show_national_id"), rs.getString("footer_text"),
                rs.getBoolean("is_default"));
    }
}
