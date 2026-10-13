package cloud.aulasvirtuales.lms.assignment.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.assignment.AssignmentFlowSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
}
