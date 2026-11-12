package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * {@link CourseGroups#visibleStudents}: solo estudiantes del curso, en cualquier estado de matrícula; un docente restringido solo ve a los
 * que comparten paralelo con él, sin la excepción de «personal» de {@link CourseGroups#visiblePeople} (Ruling 14).
 */
class VisibleStudentsTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired CourseGroups courseGroups;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin, courseId;
    UUID a1, aSuspended, b1Staff, s0, profeA, profeAB, profeLibre;
    final java.util.Map<UUID, String> enrolmentOf = new java.util.HashMap<>();

    @BeforeEach
    void seed() {
        t = fixtures.provision("vstu");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"VST1\",\"fullName\":\"Visibles\"}"), "$.id");
        String groupA = createGroup("A"), groupB = createGroup("B");
        a1 = enrolled("alumnoa1", "student", false);
        aSuspended = enrolled("alumnoa2", "student", true);
        b1Staff = enrolled("alumnob1", "student", false);
        s0 = enrolled("alumnos0", "student", false);
        profeA = enrolled("profea", "assistant", false);
        profeAB = enrolled("profeab", "assistant", false);
        profeLibre = enrolled("profelibre", "assistant", false);
        add(groupA, a1, aSuspended, profeA, profeAB);
        add(groupB, b1Staff, profeAB);
        // b1 también es «Profesor» del curso: segunda matrícula por una cohorte con ese rol
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"Docentes\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(b1Staff))).hasStatusOk();
        assertThat(api.post(admin, course() + "/enrol-methods", "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"teacher\"}".formatted(cohort)))
                .hasStatus(201);
        assertThat(api.put(admin, course() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
    }

    private String course() { return "/api/tenant/courses/" + courseId; }

    private String createGroup(String name) {
        var r = api.post(admin, course() + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private UUID enrolled(String login, String role, boolean suspended) {
        String id = api.createUser(admin, login);
        var r = api.post(admin, course() + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\",\"suspended\":%s}".formatted(id, role, suspended));
        assertThat(r).hasStatus(201);
        enrolmentOf.put(UUID.fromString(id), TenantApi.json(r, "$[0].id"));
        return UUID.fromString(id);
    }

    private void add(String group, UUID... userIds) {
        String ids = String.join("\",\"", Stream.of(userIds).map(UUID::toString).toList());
        assertThat(api.post(admin, course() + "/groups/" + group + "/members", "{\"userIds\":[\"" + ids + "\"]}")).hasStatusOk();
    }

    private <T> T asTenant(Supplier<T> work) { return TenantContext.runAs(t.tenantId(), work); }

    private List<UUID> everyone() { return List.of(a1, aSuspended, b1Staff, s0, profeA, profeAB, profeLibre, UUID.randomUUID()); }

    @Test
    void restrictedTeacherSeesOnlyStudentsOfHisGroupsWithoutTheStaffException() {
        UUID course = UUID.fromString(courseId);
        assertThat(asTenant(() -> courseGroups.isRestricted(profeA, course))).isTrue();
        // la lista de personas sí deja ver a b1 por su matrícula de «Profesor» (y a los demás docentes)
        assertThat(asTenant(() -> courseGroups.visiblePeople(profeA, course, everyone()))).contains(b1Staff, profeAB);

        Set<UUID> students = asTenant(() -> courseGroups.visibleStudents(profeA, course, everyone()));

        assertThat(students).containsExactlyInAnyOrder(a1, aSuspended);
        assertThat(asTenant(() -> courseGroups.visibleStudents(profeAB, course, everyone())))
                .containsExactlyInAnyOrder(a1, aSuspended, b1Staff);
    }

    @Test
    void unrestrictedViewerSeesEveryRequestedStudentAndNoOneElse() {
        UUID course = UUID.fromString(courseId);
        assertThat(asTenant(() -> courseGroups.isRestricted(profeLibre, course))).isFalse();

        assertThat(asTenant(() -> courseGroups.visibleStudents(profeLibre, course, everyone())))
                .containsExactlyInAnyOrder(a1, aSuspended, b1Staff, s0);
        assertThat(asTenant(() -> courseGroups.visibleStudents(t.adminUserId(), course, List.of(s0, profeLibre)))).containsExactly(s0);
        assertThat(asTenant(() -> courseGroups.visibleStudents(profeLibre, course, List.of()))).isEmpty();
    }

    @Test
    void anyEnrolmentStateCounts() {
        UUID course = UUID.fromString(courseId);
        // la matrícula suspendida sigue contando; borrada, no (ya no es estudiante del curso)
        assertThat(asTenant(() -> courseGroups.visibleStudents(profeLibre, course, List.of(aSuspended)))).containsExactly(aSuspended);
        assertThat(api.delete(admin, course() + "/enrollments/" + enrolmentOf.get(s0))).hasStatus(204);
        assertThat(asTenant(() -> courseGroups.visibleStudents(profeLibre, course, List.of(s0)))).isEmpty();
    }
}
