package cloud.aulasvirtuales.lms.assignment.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.assignment.AssignmentFlowSupport;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** El respaldo conserva la configuración de la tarea, las entregas con su nota y sus archivos. */
class AssignmentBackupTest extends AssignmentFlowSupport {

    private long count(String table) {
        long[] n = new long[1];
        tenantSql(j -> n[0] = j.queryForObject("SELECT count(*) FROM " + table, Long.class));
        return n[0];
    }

    private String backup(boolean includeFiles) {
        var created = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":%s}".formatted(includeFiles));
        assertThat(created).hasStatus(202);
        return TenantApi.json(created, "$.id");
    }

    /** Restaura y comprueba que el trabajo termina bien. Devuelve el id del trabajo de restauración. */
    private String restore(String backupId) {
        var restored = api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()));
        assertThat(restored).hasStatus(202);
        String jobId = TenantApi.json(restored, "$.id");
        assertThat(api.get(admin, "/api/tenant/backups/" + jobId)).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        return jobId;
    }

    private String grade(String item, double points, String feedback) {
        var r = api.put(teacher, assignment(item) + "/submissions/" + studentId + "/grade",
                "{\"points\":%s,\"feedback\":\"%s\"}".formatted(points, feedback));
        assertThat(r).hasStatusOk();
        return TenantApi.body(r);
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
    void restoreKeepsTheConfigurationOfTheAssignment() {
        Map<String, Object> body = cfg();
        body.put("instructions", "Lee el capítulo 3");
        body.put("maxPoints", 7.5);
        body.put("maxWords", 250);
        body.put("dueAt", Instant.now().plus(10, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS).toString());
        String item = published(body);
        String backupId = backup(false);

        // la configuración se destroza después del respaldo
        assertThat(api.patch(teacher, assignment(item), json(Map.of("maxPoints", 3)))).hasStatusOk();

        restore(backupId);

        String teacherAfter = api.login("profe", "ClaveUser123");
        String studentAfter = api.login("alumna", "ClaveUser123");
        var view = api.get(teacherAfter, assignment(item));
        assertThat(view).hasStatusOk();
        assertThat(new BigDecimal(String.valueOf(TenantApi.<Object>json(view, "$.maxPoints")))).isEqualByComparingTo("7.5");
        assertThat(TenantApi.<String>json(view, "$.instructions")).isEqualTo("Lee el capítulo 3");
        assertThat(TenantApi.<Integer>json(view, "$.maxWords")).isEqualTo(250);
        assertThat(api.get(studentAfter, assignment(item))).hasStatusOk();              // el ítem restaurado sigue siendo abrible
        assertThat(count("assignment_activity")).isEqualTo(1);
    }

    @Test
    void restoreBringsBackSubmissionsWithTheirGradeAndFiles() {
        String item = published(cfg());
        String file = uploadFile(student, item, "informe.pdf");
        assertThat(submit(student, item, "mi entrega", null, List.of(file))).hasStatusOk();
        grade(item, 8.5, "Buen trabajo");
        String backupId = backup(false);

        // la nota se destroza después del respaldo
        grade(item, 2, "x");

        restore(backupId);

        String teacherAfter = api.login("profe", "ClaveUser123");
        var detail = api.get(teacherAfter, assignment(item) + "/submissions/" + studentId);
        assertThat(detail).hasStatusOk();
        assertThat(new BigDecimal(String.valueOf(TenantApi.<Object>json(detail, "$.submission.points")))).isEqualByComparingTo("8.5");
        assertThat(TenantApi.<String>json(detail, "$.submission.feedback")).isEqualTo("Buen trabajo");
        assertThat(TenantApi.<String>json(detail, "$.submission.text")).isEqualTo("mi entrega");
        assertThat(TenantApi.<List<String>>json(detail, "$.files[*].assetId")).containsExactly(file);
        assertThat(count("assignment_submission")).isEqualTo(1);
        assertThat(count("assignment_submission_file")).isEqualTo(1);
        assertThat(count("asset WHERE purpose = 'ASSIGNMENT_SUBMISSION'")).isEqualTo(1);
    }

    @Test
    void backupWithFilesCarriesSubmissionFilesToo() throws Exception {
        String item = published(cfg());
        String submissionAsset = uploadFile(student, item, "informe.pdf");
        assertThat(submit(student, item, null, null, List.of(submissionAsset))).hasStatusOk();
        String material = directAsset(teacherId, "guia.pdf", AssetPurpose.COURSE_MATERIAL).toString();

        String backupId = backup(true);
        Map<String, String> zip = zipEntries(backupId);

        assertThat(zip.get("data/asset.ndjson")).contains(material).contains(submissionAsset);
        assertThat(zip).containsKey("files/" + material).containsKey("files/" + submissionAsset);
        assertThat(zip.get("data/assignment_submission.ndjson")).contains(studentId.toString());
        assertThat(zip.get("data/assignment_submission_file.ndjson")).contains(submissionAsset);

        restore(backupId);

        assertThat(count("asset WHERE purpose = 'ASSIGNMENT_SUBMISSION'")).isEqualTo(1);
        assertThat(count("asset WHERE purpose = 'COURSE_MATERIAL'")).isEqualTo(1);
        assertThat(count("assignment_submission_file")).isEqualTo(1);
    }

    @Test
    void aGradeWhoseGraderWasDeletedBeforeTheBackupIsRestoredWithoutGrader() {
        String item = published(cfg());
        assertThat(submitText(student, item, "mi entrega")).hasStatusOk();
        grade(item, 6, "Bien");
        // quien calificó deja de existir antes del respaldo: graded_by es ON DELETE SET NULL
        tenantSql(j -> assertThat(j.update("DELETE FROM app_user WHERE id = ?", teacherId)).isEqualTo(1));
        String backupId = backup(false);

        restore(backupId);

        assertThat(count("assignment_submission WHERE points = 6 AND feedback = 'Bien' AND graded_by IS NULL AND graded_at IS NOT NULL"))
                .isEqualTo(1);
    }
}
