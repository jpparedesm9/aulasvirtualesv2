package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Informe de participación del foro y su CSV por paralelo. Paralelos A y B; alumna y alumno2 en A, b1 en B, s0 sin paralelo;
 * profeA (asistente, con {@code forum:moderate}) en A, restringida cuando el curso está en SEPARATE; la docente del soporte no tiene
 * paralelo y ve todo.
 */
class ParticipationByGroupFlowTest extends ForumFlowSupport {

    String groupA, groupB, profeA, sp;

    @BeforeEach
    void population() {
        groupA = createGroup("A");
        groupB = createGroup("B");
        UUID b1 = UUID.fromString(api.createUser(admin, "alumnob1"));
        UUID s0 = UUID.fromString(api.createUser(admin, "alumnos0"));
        enrol(b1, "student");
        enrol(s0, "student");
        UUID profeAId = UUID.fromString(api.createUser(admin, "profea"));
        enrol(profeAId, "assistant");
        profeA = api.login("profea", "ClaveUser123");
        add(groupA, studentId.toString(), student2Id.toString(), profeAId.toString());
        add(groupB, b1.toString());
        sp = activitySpace("Debate").toString();
    }

    private String course() { return "/api/tenant/courses/" + courseId; }

    private String report() { return forum() + "/activities/" + sp + "/participation"; }

    private String createGroup(String name) {
        var r = api.post(admin, course() + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private void add(String group, String... userIds) {
        assertThat(api.post(admin, course() + "/groups/" + group + "/members", "{\"userIds\":[\"" + String.join("\",\"", userIds) + "\"]}")).hasStatusOk();
    }

    private void separate() {
        assertThat(api.put(admin, course() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
    }

    private List<String> reported(String token, String query) {
        List<String> all = new ArrayList<>();
        String cursor = null;
        do {
            var r = api.get(token, report() + "?limit=1" + query + (cursor == null ? "" : "&cursor=" + cursor));
            assertThat(r).hasStatusOk();
            all.addAll(TenantApi.<List<String>>json(r, "$.items[*].username"));
            cursor = TenantApi.json(r, "$.nextCursor");
        } while (cursor != null);
        return all.stream().sorted().toList();
    }

    private List<String> csvUsers(String token, String query) {
        var r = api.get(token, report() + ".csv" + query);
        assertThat(r).hasStatusOk();
        String text = new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        return text.lines().skip(1).filter(l -> !l.isBlank()).map(l -> l.split(",")[1].replace("\"", "")).sorted().toList();
    }

    @Test
    void theParticipationReportOfARestrictedTeacherListsOnlyHerStudents() {
        separate();
        assertThat(reported(profeA, "")).containsExactly("alumna", "alumno2");
        assertThat(reported(profeA, "&group=" + groupA)).containsExactly("alumna", "alumno2");
        assertThat(reported(profeA, "&group=" + groupB)).isEmpty();
        assertThat(reported(profeA, "&group=none")).isEmpty();
        assertThat(reported(teacher, "")).containsExactly("alumna", "alumno2", "alumnob1", "alumnos0");
        assertThat(api.get(profeA, report() + "?group=nope")).hasStatus(422);
    }

    @Test
    void theCsvRespectsTheRestrictionAndTheFilter() {
        separate();
        assertThat(csvUsers(profeA, "")).containsExactly("alumna", "alumno2").isEqualTo(reported(profeA, ""));
        assertThat(csvUsers(profeA, "?group=" + groupB)).isEmpty();
        assertThat(csvUsers(admin, "?group=" + groupB)).containsExactly("alumnob1").isEqualTo(reported(admin, "&group=" + groupB));
        assertThat(csvUsers(admin, "?group=none")).containsExactly("alumnos0");
        assertThat(csvUsers(admin, "")).containsExactly("alumna", "alumno2", "alumnob1", "alumnos0");
        assertThat(api.get(admin, report() + ".csv?group=nope")).hasStatus(422);
        var r = api.get(profeA, report() + ".csv?group=" + groupA);
        assertThat(r.getResponse().getHeader("Content-Disposition")).doesNotContain("alumnob1").doesNotContain(groupB);
    }

    @Test
    void withoutGroupsTheReportAndTheCsvAreUnchanged() {
        // sin SEPARATE nadie está restringido, aunque existan paralelos y la asistente pertenezca a uno
        List<String> everyone = List.of("alumna", "alumno2", "alumnob1", "alumnos0");
        assertThat(reported(profeA, "")).isEqualTo(everyone);
        assertThat(csvUsers(profeA, "")).isEqualTo(everyone);
    }
}
