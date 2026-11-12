package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.sql.DataSource;
import net.minidev.json.JSONArray;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Respaldo del certificado (spec frente C §11): la configuración del curso y los vistos buenos van y vuelven; un paquete anterior a V51
 * se restaura con las dos tablas vacías y el aviso de tabla ausente. El visto bueno se siembra por SQL (su API llega en la Tarea 7).
 */
@Import(CertificateBackupTest.MemoryStorage.class)
class CertificateBackupTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    static final Set<String> TABLES = Set.of("course_certificate", "certificate_endorsement");

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;
    @Autowired DataSource dataSource;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin, course, student;

    @BeforeEach
    void seed() {
        t = fixtures.provision("cbk");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        course = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CBK\",\"fullName\":\"Curso CBK\"}"), "$.id");
        student = api.createUser(admin, "alumna");
        assertThat(api.put(admin, "/api/tenant/courses/" + course + "/certificate",
                "{\"participation\":true,\"approval\":false,\"minAttendancePercent\":75,\"minGradePercent\":65,\"requireEndorsement\":true}"))
                .hasStatusOk();
        tenantSql(j -> j.update("INSERT INTO certificate_endorsement(tenant_id, course_id, user_id) VALUES (?, ?::uuid, ?::uuid)",
                t.tenantId(), course, student));
    }

    @Test
    void configurationAndEndorsementsSurviveARoundTrip() {
        byte[] zip = backupBytes();
        tenantSql(j -> j.update("DELETE FROM certificate_endorsement") + j.update("DELETE FROM course_certificate"));

        restore(importPackage(zip));

        Map<String, Object> config = tenantSql(j -> j.queryForMap(
                "SELECT participation_enabled, approval_enabled, min_attendance_percent, min_grade_percent, require_endorsement FROM course_certificate"));
        assertThat(config).containsEntry("participation_enabled", true).containsEntry("approval_enabled", false)
                .containsEntry("min_attendance_percent", 75).containsEntry("min_grade_percent", 65).containsEntry("require_endorsement", true);
        String endorsed = tenantSql(j -> j.queryForObject("SELECT user_id::text FROM certificate_endorsement", String.class));
        assertThat(endorsed).isEqualTo(student);
    }

    @Test
    void anOlderPackageRestoresWithoutCertificates() throws Exception {
        List<String> warnings = restore(importPackage(withoutCertificateTables(backupBytes())));

        for (String table : TABLES) assertThat(warnings).anyMatch(w -> w.contains("table " + table + " not present in the backup"));
        Long rows = tenantSql(j -> j.queryForObject(
                "SELECT (SELECT count(*) FROM course_certificate) + (SELECT count(*) FROM certificate_endorsement)", Long.class));
        assertThat(rows).isZero();
        // el curso sigue: sin configuración, el certificado vuelve a sus valores por defecto
        assertThat(api.get(admin, "/api/tenant/courses/" + course + "/certificate")).hasStatusOk()
                .bodyJson().extractingPath("$.participation").isEqualTo(false);
    }

    private byte[] backupBytes() {
        var r = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":false}");
        assertThat(r).hasStatus(202);
        return storage.bytes("t/" + t.tenantId() + "/prv/backups/" + TenantApi.<String>json(r, "$.id") + ".zip");
    }

    private String importPackage(byte[] bytes) {
        var ticket = api.post(admin, "/api/tenant/backups/uploads", "{\"filename\":\"f.zip\",\"sizeBytes\":%d}".formatted(bytes.length));
        String importId = TenantApi.json(ticket, "$.jobId");
        storage.put("t/" + t.tenantId() + "/prv/backups/" + importId + ".zip", "application/zip", bytes);
        assertThat(api.post(admin, "/api/tenant/backups/" + importId + "/complete", "{}")).hasStatus(202);
        return importId;
    }

    /** Restaura y devuelve los avisos del informe (vacío si no hay). */
    private List<String> restore(String backupId) {
        var r = api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()));
        assertThat(r).hasStatus(202);
        var job = api.get(api.login(t.adminEmail(), t.adminPassword()), "/api/tenant/backups/" + TenantApi.<String>json(r, "$.id"));
        assertThat(job).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        if (!TenantApi.body(job).contains("\"warnings\"")) return List.of();
        JSONArray warnings = TenantApi.json(job, "$.stats.warnings[*]");
        return warnings.stream().map(Object::toString).toList();
    }

    private <T> T tenantSql(Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(jdbc);
        });
    }

    /** El paquete como lo hacía una versión anterior a V51: sin las dos tablas del certificado. */
    private static byte[] withoutCertificateTables(byte[] zipBytes) throws Exception {
        ObjectMapper json = new ObjectMapper();
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) entries.put(e.getName(), in.readAllBytes());
        }
        for (String table : TABLES) assertThat(entries.remove("data/" + table + ".ndjson")).isNotNull();
        ObjectNode manifest = (ObjectNode) json.readTree(entries.get("manifest.json"));
        ArrayNode tables = (ArrayNode) manifest.get("tables");
        for (int i = tables.size() - 1; i >= 0; i--) {
            if (TABLES.contains(tables.get(i).get("name").asString())) tables.remove(i);
        }
        entries.put("manifest.json", json.writeValueAsBytes(manifest));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (var e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
