package cloud.aulasvirtuales.lms.backup.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Respaldo y periodos académicos: el viaje de ida y vuelta devuelve el periodo, su estado y el periodo de un curso y de una cohorte; y un
 * paquete anterior a los periodos restaura los cursos sin periodo, con el aviso de la tabla ausente. Los periodos se siembran por JDBC
 * porque la API llega en tareas posteriores.
 */
@Import(PeriodBackupTest.MemoryStorage.class)
class PeriodBackupTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;
    @Autowired DataSource dataSource;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin, course, cohort;
    UUID period;

    @BeforeEach
    void seed() {
        t = fixtures.provision("bkp");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        course = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"BKP1\",\"fullName\":\"Curso BKP1\"}"), "$.id");
        cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"8B\"}"), "$.id");
        period = UUID.randomUUID();
        tenantSql(j -> {
            j.update("INSERT INTO academic_period(id, tenant_id, name, code, starts_on, ends_on, status) VALUES (?, ?, 'Semestre 2027-1', 'S271', '2027-01-10', '2027-06-30', 'CLOSED')",
                    period, t.tenantId());
            j.update("UPDATE course SET period_id = ? WHERE id = ?::uuid", period, course);
            j.update("UPDATE cohort SET period_id = ? WHERE id = ?::uuid", period, cohort);
            return null;
        });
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

    private String periodOf(String table, String id) {
        return tenantSql(j -> j.queryForObject("SELECT period_id::text FROM " + table + " WHERE id = ?::uuid", String.class, id));
    }

    @Test
    void aRoundTripRestoresPeriodsAndTheirCoursesAndCohorts() {
        byte[] zip = backupBytes();
        tenantSql(j -> {
            j.update("UPDATE course SET period_id = NULL");
            j.update("UPDATE cohort SET period_id = NULL");
            j.update("DELETE FROM academic_period");
            return null;
        });

        restore(importPackage(zip));

        List<Map<String, Object>> periods = tenantSql(j -> j.queryForList("SELECT id, name, code, status FROM academic_period"));
        assertThat(periods).hasSize(1);
        assertThat(periods.get(0)).containsEntry("id", period).containsEntry("name", "Semestre 2027-1").containsEntry("code", "S271")
                .containsEntry("status", "CLOSED");
        assertThat(periodOf("course", course)).isEqualTo(period.toString());
        assertThat(periodOf("cohort", cohort)).isEqualTo(period.toString());
    }

    @Test
    void aPackageWithoutThePeriodTableRestoresCoursesWithoutPeriod() throws Exception {
        List<String> warnings = restore(importPackage(older(backupBytes())));

        assertThat(warnings).anyMatch(w -> w.contains("academic_period") && w.contains("not present"));
        Long periods = tenantSql(j -> j.queryForObject("SELECT count(*) FROM academic_period", Long.class));
        assertThat(periods).isZero();
        assertThat(periodOf("course", course)).isNull();
        assertThat(periodOf("cohort", cohort)).isNull();
    }

    /** Un paquete hecho antes de V49: sin la tabla de periodos y sin la columna period_id de curso y cohorte. */
    private static byte[] older(byte[] zipBytes) throws Exception {
        ObjectMapper json = new ObjectMapper();
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) entries.put(e.getName(), in.readAllBytes());
        }
        entries.remove("data/academic_period.ndjson");
        ObjectNode manifest = (ObjectNode) json.readTree(entries.get("manifest.json"));
        ArrayNode tables = (ArrayNode) manifest.get("tables");
        for (int i = tables.size() - 1; i >= 0; i--) {
            if (tables.get(i).get("name").asString().equals("academic_period")) tables.remove(i);
        }
        manifest.put("schemaVersion", "48");
        for (String table : new String[] {"course", "cohort"}) {
            byte[] raw = entries.get("data/" + table + ".ndjson");
            StringBuilder data = new StringBuilder();
            long rows = 0;
            for (String line : new String(raw, StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank()) continue;
                ObjectNode row = (ObjectNode) json.readTree(line);
                row.remove("period_id");
                data.append(json.writeValueAsString(row)).append('\n');
                rows++;
            }
            byte[] bytes = data.toString().getBytes(StandardCharsets.UTF_8);
            entries.put("data/" + table + ".ndjson", bytes);
            for (JsonNode entry : tables) {
                if (!table.equals(entry.get("name").asString())) continue;
                ((ObjectNode) entry).put("rows", rows);
                ((ObjectNode) entry).put("sha256", BackupEngine.hex(MessageDigest.getInstance("SHA-256").digest(bytes)));
            }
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
