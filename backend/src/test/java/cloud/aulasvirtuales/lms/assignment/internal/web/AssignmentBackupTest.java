package cloud.aulasvirtuales.lms.assignment.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.assignment.AssignmentFlowSupport;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** El respaldo conserva la configuración de la tarea y deja fuera las entregas y sus archivos (dato de actividad). */
class AssignmentBackupTest extends AssignmentFlowSupport {

    private long count(String table) {
        long[] n = new long[1];
        tenantSql(j -> n[0] = j.queryForObject("SELECT count(*) FROM " + table, Long.class));
        return n[0];
    }

    @Test
    void restoreKeepsTheConfigurationAndDropsSubmissions() {
        Map<String, Object> body = cfg();
        body.put("instructions", "Lee el capítulo 3");
        body.put("maxPoints", 7.5);
        body.put("maxWords", 250);
        body.put("dueAt", Instant.now().plus(10, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS).toString());
        String item = published(body);
        String file = uploadFile(student, item, "informe.pdf");
        assertThat(submit(student, item, "mi entrega", null, List.of(file))).hasStatusOk();
        assertThat(count("assignment_submission")).isEqualTo(1);

        var created = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":false}");
        assertThat(created).hasStatus(202);
        String backupId = TenantApi.json(created, "$.id");

        // la entrega y la configuración se destrozan después del respaldo
        assertThat(api.patch(teacher, assignment(item), json(Map.of("maxPoints", 3)))).hasStatusOk();

        var restored = api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()));
        assertThat(restored).hasStatus(202);
        assertThat(api.get(admin, "/api/tenant/backups/" + TenantApi.json(restored, "$.id"))).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");

        String teacherAfter = api.login("profe", "ClaveUser123");
        String studentAfter = api.login("alumna", "ClaveUser123");
        var view = api.get(teacherAfter, assignment(item));
        assertThat(view).hasStatusOk();
        assertThat(new BigDecimal(String.valueOf(TenantApi.<Object>json(view, "$.maxPoints")))).isEqualByComparingTo("7.5");
        assertThat(TenantApi.<String>json(view, "$.instructions")).isEqualTo("Lee el capítulo 3");
        assertThat(TenantApi.<Integer>json(view, "$.maxWords")).isEqualTo(250);
        assertThat(api.get(studentAfter, assignment(item))).hasStatusOk();              // el ítem restaurado sigue siendo abrible
        assertThat(count("assignment_activity")).isEqualTo(1);
        assertThat(count("assignment_submission")).isZero();
        assertThat(count("assignment_submission_file")).isZero();
    }

    /** Entradas del ZIP del respaldo: nombre a contenido (solo texto relevante). */
    private Map<String, String> zipEntries(String backupId) throws java.io.IOException {
        byte[] zip = storage.bytes("t/" + t.tenantId() + "/prv/backups/" + backupId + ".zip");
        Map<String, String> out = new HashMap<>();
        try (var in = new java.util.zip.ZipInputStream(new ByteArrayInputStream(zip))) {
            java.util.zip.ZipEntry e;
            while ((e = in.getNextEntry()) != null) out.put(e.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        return out;
    }

    @Test
    void backupWithFilesExcludesSubmissionAssetRowsAndObjectsButKeepsTheRest() throws Exception {
        String item = published(cfg());
        String submissionAsset = uploadFile(student, item, "informe.pdf");
        assertThat(submit(student, item, null, null, List.of(submissionAsset))).hasStatusOk();
        String material = directAsset(teacherId, "guia.pdf", AssetPurpose.COURSE_MATERIAL).toString();

        var created = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":true}");
        assertThat(created).hasStatus(202);
        String backupId = TenantApi.json(created, "$.id");
        Map<String, String> zip = zipEntries(backupId);

        assertThat(zip.get("data/asset.ndjson")).contains(material).doesNotContain(submissionAsset).doesNotContain("ASSIGNMENT_SUBMISSION");
        assertThat(zip).containsKey("files/" + material).doesNotContainKey("files/" + submissionAsset);

        var restored = api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()));
        assertThat(restored).hasStatus(202);
        assertThat(api.get(admin, "/api/tenant/backups/" + TenantApi.json(restored, "$.id"))).bodyJson()
                .extractingPath("$.status").isEqualTo("COMPLETED");
        assertThat(count("asset WHERE purpose = 'ASSIGNMENT_SUBMISSION'")).isZero();
        assertThat(count("asset WHERE purpose = 'COURSE_MATERIAL'")).isEqualTo(1);
        assertThat(count("assignment_submission_file")).isZero();
    }
}
