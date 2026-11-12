package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Configuración del certificado por curso ({@code course_certificate}, RLS forzada); corre en la transacción en curso. */
@Component
class CertificateConfigStore {

    private final JdbcClient jdbc;

    CertificateConfigStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** La configuración guardada; vacía si el curso nunca se configuró. */
    @Transactional(readOnly = true)
    Optional<CertificateConfig> find(UUID courseId) {
        return jdbc.sql("""
                SELECT course_id, participation_enabled, approval_enabled, min_attendance_percent, min_grade_percent, require_endorsement
                  FROM course_certificate WHERE course_id = :course""")
                .param("course", courseId)
                .query((rs, n) -> new CertificateConfig(rs.getObject("course_id", UUID.class), rs.getBoolean("participation_enabled"),
                        rs.getBoolean("approval_enabled"), rs.getObject("min_attendance_percent", Integer.class),
                        rs.getInt("min_grade_percent"), rs.getBoolean("require_endorsement")))
                .optional();
    }

    @Transactional
    void save(CertificateConfig c, UUID templateId, UUID updatedBy) {
        jdbc.sql("""
                INSERT INTO course_certificate (tenant_id, course_id, participation_enabled, approval_enabled, min_attendance_percent,
                                                min_grade_percent, require_endorsement, template_id, updated_by, updated_at)
                VALUES (:tenant, :course, :participation, :approval, :minAttendance, :minGrade, :endorsement, :template, :by, now())
                ON CONFLICT (course_id) DO UPDATE SET participation_enabled = EXCLUDED.participation_enabled,
                       approval_enabled = EXCLUDED.approval_enabled, min_attendance_percent = EXCLUDED.min_attendance_percent,
                       min_grade_percent = EXCLUDED.min_grade_percent, require_endorsement = EXCLUDED.require_endorsement, template_id = EXCLUDED.template_id,
                       updated_by = EXCLUDED.updated_by, updated_at = EXCLUDED.updated_at""")
                .param("tenant", TenantContext.require()).param("course", c.courseId()).param("participation", c.participation())
                .param("approval", c.approval()).param("minAttendance", c.minAttendancePercent()).param("minGrade", c.minGradePercent())
                .param("endorsement", c.requireEndorsement()).param("template", templateId, java.sql.Types.OTHER).param("by", updatedBy).update();
    }
}
