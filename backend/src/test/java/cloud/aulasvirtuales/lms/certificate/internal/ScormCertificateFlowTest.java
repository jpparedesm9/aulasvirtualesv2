package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.ScormFixtures;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Certificados con un paquete SCORM real (spec §5 y §10): terminar un intento con nota encola a la persona y aprueba con él; un cambio de
 * su nota la encola otra vez.
 */
class ScormCertificateFlowTest extends ScormFixtures {

    @Autowired CertificateJobs jobs;

    @Test
    void approvalWithAScormPackage() {
        String item = playableActivity("Módulo", "una-12-sin-maestria");
        assertThat(configure(settings(70))).hasStatusOk();
        clearQueue();

        var r = launched(student, item);
        committed(student, item, TenantApi.json(r, "$.attemptId"), TenantApi.json(r, "$.startScoId"), 1,
                "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"85\"}");
        assertThat(queuedUsers()).containsExactly(studentId.toString());      // ScormAttemptFinished y ScormGradeChanged
        assertThat(process()).isEqualTo(1);
        assertThat(certificates()).containsExactly("APPROVAL");
        assertThat(api.get(student, certificate() + "/me")).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"approval":"QUALIFIED","requiredDone":1,"requiredTotal":1,"grade":{"percent":85}}""");
    }

    @Test
    void gradeChangeRequeues() {
        String item = playableActivity("Módulo", "una-12-sin-maestria");
        tenantSql(j -> j.update("UPDATE scorm_activity SET max_attempts = NULL WHERE item_id = ?::uuid", item));
        assertThat(configure(settings(70))).hasStatusOk();
        var first = launched(student, item);
        committed(student, item, TenantApi.json(first, "$.attemptId"), TenantApi.json(first, "$.startScoId"), 1,
                "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"50\"}");
        assertThat(queuedUsers()).containsExactly(studentId.toString());
        assertThat(process()).isZero();                                        // 50 % no alcanza: nada que emitir, la cola queda vacía
        assertThat(queuedUsers()).isEmpty();

        // un segundo intento mejora la nota (HIGHEST): cambia la nota y la persona vuelve a la cola
        var second = launch(student, item, true);
        assertThat(second).as(TenantApi.body(second)).hasStatusOk();
        committed(student, item, TenantApi.json(second, "$.attemptId"), TenantApi.json(second, "$.startScoId"), 1,
                "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"90\"}");
        assertThat(queuedUsers()).containsExactly(studentId.toString());
        assertThat(process()).isEqualTo(1);
        assertThat(certificates()).containsExactly("APPROVAL");
    }

    // ---- ayudas

    private String certificate() { return "/api/tenant/courses/" + courseId + "/certificate"; }

    private org.springframework.test.web.servlet.assertj.MvcTestResult configure(String json) { return api.put(teacher, certificate(), json); }

    private static String settings(int minGrade) {
        return "{\"participation\":false,\"approval\":true,\"minAttendancePercent\":null,\"minGradePercent\":%d,\"requireEndorsement\":false}"
                .formatted(minGrade);
    }

    private int process() { return TenantContext.runAs(t.tenantId(), () -> jobs.processChecks(100)); }

    private List<String> queuedUsers() { return tenantList("SELECT user_id::text FROM certificate_check ORDER BY user_id"); }

    private void clearQueue() { tenantSql(j -> j.update("DELETE FROM certificate_check")); }

    private List<String> certificates() {
        return tenantList("SELECT type FROM certificate WHERE user_id = ?::uuid ORDER BY issued_at", studentId.toString());
    }
}
