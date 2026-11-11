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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Respaldo y paralelos: el viaje de ida y vuelta conserva pertenencias (manuales y de método), el paralelo de destino de un método y la
 * audiencia de un evento; y restaurar un paquete anterior a los paralelos devuelve a cada rol los permisos por defecto de su arquetipo que
 * el paquete no traía (con un aviso), mientras que uno de la versión actual se restaura tal cual.
 */
@Import(BackupGroupsFlowTest.MemoryStorage.class)
class BackupGroupsFlowTest extends AbstractIntegrationTest {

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
    String admin, course, groupA, groupB, teacher, manualStudent, cohortStudent, cohort, method, event, item;

    @BeforeEach
    void seed() {
        t = fixtures.provision("bkg");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        course = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"BKG1\",\"fullName\":\"Curso BKG1\"}"), "$.id");
        groupA = TenantApi.json(api.post(admin, c() + "/groups", "{\"name\":\"A\"}"), "$.id");
        groupB = TenantApi.json(api.post(admin, c() + "/groups", "{\"name\":\"B\"}"), "$.id");
        teacher = api.createUser(admin, "profesor");
        manualStudent = api.createUser(admin, "manual");
        cohortStudent = api.createUser(admin, "decohorte");
        assertThat(api.post(admin, c() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(teacher))).hasStatus(201);
        assertThat(api.post(admin, c() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"student\",\"groupId\":\"%s\"}".formatted(manualStudent, groupA))).hasStatus(201);
        assertThat(api.post(admin, c() + "/groups/" + groupA + "/members", "{\"userIds\":[\"%s\"]}".formatted(teacher))).hasStatusOk();
        cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"8B\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(cohortStudent))).hasStatus2xxSuccessful();
        var m = api.post(admin, c() + "/enrol-methods", "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"groupId\":\"%s\"}".formatted(cohort, groupB));
        assertThat(m).hasStatus(201);
        method = TenantApi.json(m, "$.id");
        var ev = api.post(admin, c() + "/events", """
                {"title":"Clase de B","startsAt":"2027-03-03T15:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
                 "locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123","audience":{"cohortId":null,"groupId":"%s"}}""".formatted(groupB));
        assertThat(ev).hasStatus(201);
        event = TenantApi.json(ev, "$.id");
        assertThat(api.put(admin, c() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        String teacherToken = api.login("profesor", "ClaveUser123");
        String section = TenantApi.json(api.post(teacherToken, c() + "/sections", "{\"title\":\"U1\"}"), "$.id");
        var a = api.post(teacherToken, c() + "/assignments/sections/" + section,
                "{\"title\":\"Ensayo\",\"instructions\":\"Escribe.\",\"acceptFiles\":true,\"acceptText\":true,\"acceptLink\":true,\"maxPoints\":10}");
        assertThat(a).hasStatus(201);
        item = TenantApi.json(a, "$.itemId");
        assertThat(api.get(teacherToken, c() + "/assignments/" + item + "/submissions")).hasStatusOk();
    }

    private String c() { return "/api/tenant/courses/" + course; }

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

    private List<String> capabilities() {
        return tenantSql(j -> j.queryForList("""
                SELECT r.code || ' ' || rc.capability_code || ' ' || rc.permission FROM role_capability rc JOIN role r ON r.id = rc.role_id
                ORDER BY 1""", String.class));
    }

    // ================================================================== M-6: ida y vuelta

    @Test
    void roundTripBringsBackMembershipsMethodTargetAndEventAudience() {
        byte[] zip = backupBytes();
        assertThat(api.delete(admin, c() + "/groups/" + groupA)).hasStatus(204);
        assertThat(api.delete(admin, c() + "/groups/" + groupB)).hasStatus(204);
        restore(importPackage(zip));
        String after = api.login(t.adminEmail(), t.adminPassword());
        String a = TenantApi.body(api.get(after, c() + "/groups/" + groupA + "/members"));
        String b = TenantApi.body(api.get(after, c() + "/groups/" + groupB + "/members"));
        assertThat(a).contains(manualStudent).contains(teacher).contains("MANUAL");
        assertThat(b).contains(cohortStudent).contains("ENROL");
        assertThat(TenantApi.<JSONArray>json(api.get(after, c() + "/enrol-methods"), "$[?(@.id=='" + method + "')].groupId")).containsExactly(groupB);
        assertThat(TenantApi.<String>json(api.get(after, "/api/tenant/events/" + event), "$.group.id")).isEqualTo(groupB);
        assertThat(TenantApi.<String>json(api.get(after, c()), "$.groupMode")).isEqualTo("SEPARATE");
    }

    // ================================================================== I-1: permisos al restaurar

    /** Un paquete hecho antes de V46–V48: sin las dos tablas, sin las columnas nuevas y sin los tres permisos nuevos en role_capability. */
    @Test
    void restoringAPackageOlderThanThisDeliveryKeepsGradingAndSectionManagementWorking() throws Exception {
        List<String> warnings = restore(importPackage(older(backupBytes())));
        String adminAfter = api.login(t.adminEmail(), t.adminPassword());
        String teacherAfter = api.login("profesor", "ClaveUser123");
        assertThat(api.get(teacherAfter, c() + "/assignments/" + item + "/submissions")).hasStatusOk();
        assertThat(api.get(adminAfter, c() + "/assignments/" + item + "/submissions")).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(api.get(adminAfter, c() + "/groups/access"), "$.canManage")).isTrue();
        assertThat(api.post(adminAfter, c() + "/groups", "{\"name\":\"Nuevo\"}")).hasStatus(201);
        // un solo aviso, que dice qué se concedió
        List<String> granted = warnings.stream().filter(w -> w.contains("permission")).toList();
        assertThat(granted).hasSize(1);
        assertThat(granted.get(0)).contains("teacher assignment:grade").contains("teacher group:manage").contains("assistant assignment:grade")
                .contains("admin group:access_all").doesNotContain("student assignment:grade");
        // en la base: los de V46–V47 están, y una sola vez
        assertThat(capabilities()).contains("teacher group:manage 1", "assistant assignment:grade 1", "admin group:access_all 1")
                .doesNotHaveDuplicates();
    }

    @Test
    void restoringAPackageOfTheCurrentVersionAddsNoPermissionsAndNoWarning() {
        // la institución quitó a propósito un permiso por defecto: un paquete de la versión actual lo respeta
        tenantSql(j -> j.update("DELETE FROM role_capability WHERE capability_code = 'forum:announce' AND role_id = (SELECT id FROM role WHERE code = 'assistant')"));
        List<String> before = capabilities();
        List<String> warnings = restore(importPackage(backupBytes()));
        assertThat(capabilities()).isEqualTo(before);
        assertThat(warnings).noneMatch(w -> w.contains("permission"));
    }

    private static final Set<String> NEW_CAPS = Set.of("assignment:grade", "group:manage", "group:access_all");

    private static byte[] older(byte[] zipBytes) throws Exception {
        ObjectMapper json = new ObjectMapper();
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) entries.put(e.getName(), in.readAllBytes());
        }
        entries.remove("data/course_group.ndjson");
        entries.remove("data/course_group_member.ndjson");
        ObjectNode manifest = (ObjectNode) json.readTree(entries.get("manifest.json"));
        ArrayNode tables = (ArrayNode) manifest.get("tables");
        for (int i = tables.size() - 1; i >= 0; i--) {
            String n = tables.get(i).get("name").asString();
            if (n.equals("course_group") || n.equals("course_group_member")) tables.remove(i);
        }
        manifest.put("schemaVersion", "45");
        for (String table : new String[] {"role_capability", "course", "enrol_method", "event", "event_series"}) {
            byte[] raw = entries.get("data/" + table + ".ndjson");
            if (raw == null) continue;
            StringBuilder data = new StringBuilder();
            long rows = 0;
            for (String line : new String(raw, StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank()) continue;
                ObjectNode row = (ObjectNode) json.readTree(line);
                if (table.equals("role_capability") && NEW_CAPS.contains(row.get("capability_code").asString())) continue;
                row.remove("group_mode");
                row.remove("group_id");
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
