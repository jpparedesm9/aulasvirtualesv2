package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import net.minidev.json.JSONArray;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * Un paralelo por estudiante también cuando alguien deja de ser docente: quien estaba en varios paralelos conserva uno (el puesto por un
 * método si lo hay; si no, el más antiguo) por cualquier camino que le quite la matrícula docente.
 */
class SectionRuleFlowTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin, courseId, groupA, groupB;

    @BeforeEach
    void seed() {
        t = fixtures.provision("srf");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"SRF1\",\"fullName\":\"Curso SRF1\"}"), "$.id");
        groupA = TenantApi.json(api.post(admin, c() + "/groups", "{\"name\":\"A\"}"), "$.id");
        groupB = TenantApi.json(api.post(admin, c() + "/groups", "{\"name\":\"B\"}"), "$.id");
    }

    private String c() { return "/api/tenant/courses/" + courseId; }
    private String enrolled(String login, String role) {
        String id = api.createUser(admin, login);
        enrol(id, role);
        return id;
    }
    private void enrol(String userId, String role) {
        assertThat(api.post(admin, c() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }
    private void add(String group, String... ids) {
        assertThat(api.post(admin, c() + "/groups/" + group + "/members", "{\"userIds\":[\"" + String.join("\",\"", ids) + "\"]}")).hasStatusOk();
    }
    private List<String> groupsOf(String userId) {
        JSONArray g = TenantApi.json(api.get(admin, c() + "/participants?size=200"), "$.content[?(@.user.id=='" + userId + "')].groups[*].name");
        return g.stream().map(Object::toString).distinct().toList();
    }
    private String manualEnrolment(String userId) {
        JSONArray ids = TenantApi.json(api.get(admin, c() + "/participants?size=200"),
                "$.content[?(@.user.id=='" + userId + "' && @.methodType=='MANUAL')].enrollmentId");
        return ids.get(0).toString();
    }
    private String cohortWith(String name, String userId) {
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"%s\"}".formatted(name)), "$.id");
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(userId))).hasStatus2xxSuccessful();
        return cohort;
    }
    private String cohortMethod(String cohort, String role) {
        var m = api.post(admin, c() + "/enrol-methods", "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"%s\"}".formatted(cohort, role));
        assertThat(m).hasStatus(201);
        return TenantApi.json(m, "$.id");
    }

    @Test
    void aTeacherOfTwoSectionsTurnedStudentKeepsOnlyTheOldest() {
        String ab = enrolled("profeab", "teacher");
        add(groupB, ab);
        add(groupA, ab);
        assertThat(groupsOf(ab)).containsExactlyInAnyOrder("A", "B");
        assertThat(api.patch(admin, c() + "/enrollments/" + manualEnrolment(ab), "{\"roleCode\":\"student\"}")).hasStatusOk();
        assertThat(groupsOf(ab)).containsExactly("B");
    }

    @Test
    void unenrollingTheTeachingEnrolmentLeavesTheRemainingStudentInOneSection() {
        String ab = enrolled("profeab", "teacher");
        cohortMethod(cohortWith("8A", ab), "student");         // además, estudiante por cohorte (sin paralelo de destino)
        add(groupA, ab);
        add(groupB, ab);
        assertThat(api.delete(admin, c() + "/enrollments/" + manualEnrolment(ab))).hasStatus(204);
        assertThat(groupsOf(ab)).containsExactly("A");
    }

    @Test
    void removingTheMethodThatMadeHerTeacherLeavesTheRemainingStudentInOneSection() {
        String ab = api.createUser(admin, "profeab");
        String method = cohortMethod(cohortWith("Docentes", ab), "teacher");
        enrol(ab, "student");
        add(groupA, ab);
        add(groupB, ab);
        assertThat(groupsOf(ab)).containsExactlyInAnyOrder("A", "B");
        assertThat(api.delete(admin, c() + "/enrol-methods/" + method)).hasStatus(204);
        assertThat(groupsOf(ab)).containsExactly("A");
    }

    @Test
    void theSectionSetByAMethodWinsOverTheManualOnes() {
        String ab = enrolled("profeab", "teacher");
        String cohort = cohortWith("8B", ab);
        var m = api.post(admin, c() + "/enrol-methods", "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"student\",\"groupId\":\"%s\"}".formatted(cohort, groupB));
        assertThat(m).hasStatus(201);
        add(groupA, ab);
        assertThat(groupsOf(ab)).containsExactlyInAnyOrder("A", "B");
        assertThat(api.patch(admin, c() + "/enrollments/" + manualEnrolment(ab), "{\"roleCode\":\"student\"}")).hasStatusOk();
        assertThat(groupsOf(ab)).containsExactly("B");
    }

    @Test
    void aTeacherWhoStaysATeacherKeepsEverySection() {
        String ab = enrolled("profeab", "teacher");
        add(groupA, ab);
        add(groupB, ab);
        assertThat(api.patch(admin, c() + "/enrollments/" + manualEnrolment(ab), "{\"roleCode\":\"assistant\"}")).hasStatusOk();
        assertThat(groupsOf(ab)).containsExactlyInAnyOrder("A", "B");
    }
}
