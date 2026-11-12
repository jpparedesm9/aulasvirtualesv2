package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** V52: tablas de emisión con RLS forzada, código único en toda la instalación, un vigente por curso/persona/tipo y el nuevo propósito de archivo. */
class CertificateIssueSchemaTest extends AbstractIntegrationTest {

    @Autowired Environment env;
    @Autowired TestFixtures fixtures;

    private JdbcTemplate ownerJdbc() {
        return new JdbcTemplate(new DriverManagerDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password")));
    }

    private UUID course(JdbcTemplate j, UUID tenant, String shortName) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, (SELECT id FROM scope_node WHERE tenant_id = ? AND level = 10 LIMIT 1), ?, ?)",
                id, tenant, tenant, shortName, shortName);
        return id;
    }

    private UUID user(JdbcTemplate j, UUID tenant, String login) {
        return j.queryForObject("SELECT id FROM app_user WHERE tenant_id = ? ORDER BY id LIMIT 1", UUID.class, tenant);
    }

    private void certificate(JdbcTemplate j, UUID tenant, UUID course, UUID user, String type, String code, String status) {
        j.update("""
                INSERT INTO certificate(id, tenant_id, course_id, user_id, type, code, status, issued_at, manual, snapshot, revoked_at, revoke_reason)
                VALUES (?, ?, ?, ?, ?, ?, ?, now(), false, '{}'::jsonb, CASE WHEN ? = 'REVOKED' THEN now() END, CASE WHEN ? = 'REVOKED' THEN 'motivo' END)""",
                UUID.randomUUID(), tenant, course, user, type, code, status, status, status);
    }

    @Test
    void newTablesHaveForcedRls() {
        List<String> forced = ownerJdbc().queryForList("""
                SELECT relname FROM pg_class WHERE relname IN ('certificate_template', 'certificate', 'certificate_check', 'certificate_order', 'certificate_sweep')
                  AND relkind = 'r' AND relrowsecurity AND relforcerowsecurity ORDER BY 1""", String.class);
        assertThat(forced).containsExactly("certificate", "certificate_check", "certificate_order", "certificate_sweep", "certificate_template");
    }

    @Test
    void codeIsUniqueAcrossTenants() {
        var a = fixtures.provision("certcodea");
        var b = fixtures.provision("certcodeb");
        JdbcTemplate j = ownerJdbc();
        try {
            UUID ca = course(j, a.tenantId(), "CA"), cb = course(j, b.tenantId(), "CB");
            certificate(j, a.tenantId(), ca, user(j, a.tenantId(), "x"), "PARTICIPATION", "AV-SAME-0001", "VALID");
            assertThatThrownBy(() -> certificate(j, b.tenantId(), cb, user(j, b.tenantId(), "x"), "PARTICIPATION", "AV-SAME-0001", "VALID"))
                    .isInstanceOf(DuplicateKeyException.class);
        } finally {
            j.update("DELETE FROM tenant WHERE id IN (?, ?)", a.tenantId(), b.tenantId());
        }
    }

    @Test
    void onlyOneValidPerCourseUserAndType() {
        var t = fixtures.provision("certvalid");
        JdbcTemplate j = ownerJdbc();
        try {
            UUID c = course(j, t.tenantId(), "CV");
            UUID u = user(j, t.tenantId(), "x");
            certificate(j, t.tenantId(), c, u, "PARTICIPATION", "AV-V-0001", "VALID");
            assertThatThrownBy(() -> certificate(j, t.tenantId(), c, u, "PARTICIPATION", "AV-V-0002", "VALID"))
                    .isInstanceOf(DuplicateKeyException.class);
            // otro tipo sí cabe; un revocado más un vigente también
            certificate(j, t.tenantId(), c, u, "APPROVAL", "AV-V-0003", "VALID");
            certificate(j, t.tenantId(), c, u, "APPROVAL", "AV-V-0004", "REVOKED");
            certificate(j, t.tenantId(), c, u, "PARTICIPATION", "AV-V-0005", "REVOKED");
            assertThat(j.queryForObject("SELECT count(*) FROM certificate WHERE tenant_id = ?", Integer.class, t.tenantId())).isEqualTo(4);
        } finally {
            j.update("DELETE FROM tenant WHERE id = ?", t.tenantId());
        }
    }

    /** V53: la cola guarda cuándo reintentar y el certificado tiene un índice por curso y persona para todos los estados. */
    @Test
    void retryColumnAndCourseUserIndexExist() {
        JdbcTemplate j = ownerJdbc();
        assertThat(j.queryForObject("""
                SELECT data_type FROM information_schema.columns WHERE table_name = 'certificate_check' AND column_name = 'retry_at'""",
                String.class)).isEqualTo("timestamp with time zone");
        assertThat(j.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = 'certificate_course_user_idx'", String.class))
                .contains("(course_id, user_id)").doesNotContain("WHERE");
    }

    @Test
    void certificatePurposeIsAllowed() {
        var t = fixtures.provision("certpurp");
        JdbcTemplate j = ownerJdbc();
        try {
            j.update("""
                    INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                    VALUES (?, ?, ?, 'application/pdf', 10, 'c.pdf', 'PRIVATE', 'READY', 'CERTIFICATE')""",
                    UUID.randomUUID(), t.tenantId(), "t/" + t.tenantId() + "/prv/cert-" + UUID.randomUUID() + ".pdf");
            assertThat(j.queryForObject("SELECT count(*) FROM asset WHERE tenant_id = ? AND purpose = 'CERTIFICATE'", Integer.class, t.tenantId())).isEqualTo(1);
        } finally {
            j.update("DELETE FROM tenant WHERE id = ?", t.tenantId());
        }
    }
}
