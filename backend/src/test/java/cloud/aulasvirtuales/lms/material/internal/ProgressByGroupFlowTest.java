package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/**
 * Avance de participantes por paralelo. a1 (la alumna del soporte) en A, b1 en B; profeA (asistente con {@code enrol:view}) en A,
 * restringida cuando el curso está en SEPARATE; la docente del soporte no tiene paralelo y ve todo.
 */
@Import(MaterialFlowSupport.MemoryStorage.class)
class ProgressByGroupFlowTest extends MaterialFlowSupport {

    String b1, profeA, groupA, groupB;

    @BeforeEach
    void population() {
        String section = section("Unidad 1");
        publishSection(section);
        String link = link(section, "Lectura", "https://example.com");
        publishItem(link);
        b1 = api.createUser(admin, "alumnob1");
        enrol(b1, "student");
        String profeAId = api.createUser(admin, "profea");
        enrol(profeAId, "assistant");
        profeA = api.login("profea", "ClaveUser123");
        groupA = createGroup("A");
        groupB = createGroup("B");
        add(groupA, studentId, profeAId);
        add(groupB, b1);
        assertThat(api.post(student, base() + "/items/" + link + "/progress/complete", "{}")).hasStatusOk();
        assertThat(api.post(api.login("alumnob1", "ClaveUser123"), base() + "/items/" + link + "/progress/complete", "{}")).hasStatusOk();
    }

    private String base() { return "/api/tenant/courses/" + courseId; }

    private String createGroup(String name) {
        var r = api.post(admin, base() + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private void add(String group, String... userIds) {
        assertThat(api.post(admin, base() + "/groups/" + group + "/members", "{\"userIds\":[\"" + String.join("\",\"", userIds) + "\"]}")).hasStatusOk();
    }

    private void separate() {
        assertThat(api.put(admin, base() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
    }

    private List<String> asked(String token) {
        var r = api.get(token, base() + "/progress/participants?userIds=" + studentId + "," + b1 + "," + UUID.randomUUID());
        assertThat(r).hasStatusOk();
        return TenantApi.<List<String>>json(r, "$[*].userId").stream().sorted().toList();
    }

    @Test
    void progressOfAStudentOfAnotherGroupIsNotReturned() {
        separate();
        assertThat(asked(profeA)).containsExactly(studentId);
        assertThat(asked(teacher)).containsExactlyInAnyOrder(studentId, b1);
        assertThat(asked(admin)).containsExactlyInAnyOrder(studentId, b1);
        // pedir solo al ajeno: lista vacía, nunca un error que lo delate
        var only = api.get(profeA, base() + "/progress/participants?userIds=" + b1);
        assertThat(only).hasStatusOk();
        assertThat(TenantApi.body(only)).isEqualTo("[]");
    }

    @Test
    void withoutGroupsProgressIsUnchanged() {
        assertThat(asked(profeA)).containsExactlyInAnyOrder(studentId, b1);
        assertThat(asked(teacher)).containsExactlyInAnyOrder(studentId, b1);
    }
}
