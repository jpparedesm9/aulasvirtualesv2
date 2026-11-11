package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import net.minidev.json.JSONArray;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Poner a alguien en un paralelo al matricularlo a mano, al editar su matrícula y al importar el CSV. */
class EnrolWithGroupFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String courseId;
    String groupA;
    String groupB;

    @BeforeEach
    void seed() {
        t = fixtures.provision("ewg");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT101\",\"fullName\":\"Curso\"}"), "$.id");
        groupA = createGroup("A", "PAR-A");
        groupB = createGroup("B", "PAR-B");
    }

    private String course() { return "/api/tenant/courses/" + courseId; }

    private String createGroup(String name, String idNumber) {
        var r = api.post(admin, course() + "/groups", "{\"name\":\"%s\",\"idNumber\":\"%s\"}".formatted(name, idNumber));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String enrolWith(String userId, String extra) {
        var r = api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"]%s}".formatted(userId, extra));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$[0].id");
    }

    private JSONArray memberIds(String group) {
        return TenantApi.json(api.get(admin, course() + "/groups/" + group + "/members"), "$[*].user.id");
    }

    private int participants() {
        return TenantApi.json(api.get(admin, course() + "/participants?size=200"), "$.totalElements");
    }

    private String csv(String body) {
        var r = api.postCsv(admin, course() + "/enrollments/import", body);
        assertThat(r).hasStatusOk();
        return TenantApi.body(r);
    }

    private String outcome(String json, int i) { return com.jayway.jsonpath.JsonPath.read(json, "$[" + i + "].outcome"); }

    private String message(String json, int i) { return com.jayway.jsonpath.JsonPath.read(json, "$[" + i + "].message"); }

    /** Pone a la persona en el paralelo A por un método de cohorte con destino: una pertenencia ENROL, protegida. */
    private void protectedInA(String userId) {
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"Cohorte\",\"idNumber\":\"C-1\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(userId))).hasStatusOk();
        var created = api.post(admin, course() + "/enrol-methods",
                "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"student\",\"groupId\":\"%s\"}".formatted(cohort, groupA));
        assertThat(created).hasStatus(201);
        assertThat(memberIds(groupA)).contains(userId);
    }

    @Test
    void manualEnrolmentCanPlaceThePersonInAGroup() {
        String ana = api.createUser(admin, "ana");
        enrolWith(ana, ",\"groupId\":\"" + groupB + "\"");
        assertThat(memberIds(groupB)).containsExactly(ana);
        assertThat(memberIds(groupA)).isEmpty();
    }

    @Test
    void editingAnEnrolmentMovesOrClearsTheGroup() {
        String ana = api.createUser(admin, "ana");
        String enrolment = enrolWith(ana, ",\"groupId\":\"" + groupA + "\"");
        String uri = course() + "/enrollments/" + enrolment;
        assertThat(api.patch(admin, uri, "{\"groupId\":\"%s\"}".formatted(groupB))).hasStatusOk();
        assertThat(memberIds(groupA)).isEmpty();
        assertThat(memberIds(groupB)).containsExactly(ana);
        assertThat(api.patch(admin, uri, "{\"clearGroup\":true}")).hasStatusOk();
        assertThat(memberIds(groupB)).isEmpty();
        // las dos cosas a la vez: gana quitar
        assertThat(api.patch(admin, uri, "{\"groupId\":\"%s\"}".formatted(groupA))).hasStatusOk();
        assertThat(api.patch(admin, uri, "{\"groupId\":\"%s\",\"clearGroup\":true}".formatted(groupB))).hasStatusOk();
        assertThat(memberIds(groupA)).isEmpty();
        assertThat(memberIds(groupB)).isEmpty();
    }

    @Test
    void aGroupOfAnotherCourseIsNotFound() {
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FIS\",\"fullName\":\"Otro\"}"), "$.id");
        String foreign = TenantApi.json(api.post(admin, "/api/tenant/courses/" + other + "/groups", "{\"name\":\"X\"}"), "$.id");
        String ana = api.createUser(admin, "ana");
        assertThat(api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"groupId\":\"%s\"}".formatted(ana, foreign))).hasStatus(404);
        assertThat(participants()).isZero();
    }

    @Test
    void aProtectedMembershipMakesTheWholeRequestFailWithoutChangingTheEnrolment() {
        String ana = api.createUser(admin, "ana");
        protectedInA(ana);
        int before = participants();
        var r = api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"groupId\":\"%s\"}".formatted(ana, groupB));
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GROUP_MEMBERSHIP_PROTECTED");
        assertThat(participants()).isEqualTo(before);                      // la matrícula manual no se creó
        assertThat(memberIds(groupA)).containsExactly(ana);

        String manual = enrolWith(ana, "");                                  // sin paralelo, sí se puede
        var p = api.patch(admin, course() + "/enrollments/" + manual, "{\"groupId\":\"%s\",\"suspended\":true}".formatted(groupB));
        assertThat(p).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GROUP_MEMBERSHIP_PROTECTED");
        assertThat(TenantApi.json(api.get(admin, course() + "/participants?size=200"), "$.content[?(@.enrollmentId=='%s')].status".formatted(manual)).toString())
                .contains("ACTIVE");                                         // la suspensión no se aplicó
        assertThat(api.patch(admin, course() + "/enrollments/" + manual, "{\"clearGroup\":true}")).hasStatus(409);
        assertThat(memberIds(groupA)).containsExactly(ana);
        // el mismo paralelo que ya tiene por el método no es un cambio
        assertThat(api.patch(admin, course() + "/enrollments/" + manual, "{\"groupId\":\"%s\"}".formatted(groupA))).hasStatusOk();
    }

    @Test
    void placingSomeoneInAGroupNeedsGroupManageAndNoRestriction() {
        assertThat(api.put(admin, course() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        String profe = api.createUser(admin, "profe");
        enrolWith(profe, ",\"roleCode\":\"teacher\"");
        assertThat(api.post(admin, course() + "/groups/" + groupA + "/members", "{\"userIds\":[\"%s\"]}".formatted(profe))).hasStatusOk();
        String token = api.login("profe", "ClaveUser123");
        String ana = api.createUser(admin, "ana");
        int before = participants();
        assertThat(api.post(token, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"groupId\":\"%s\"}".formatted(ana, groupA))).hasStatus(403);
        assertThat(api.postCsv(token, course() + "/enrollments/import", "login,paralelo\nana,A\n")).hasStatus(403);
        assertThat(participants()).isEqualTo(before);
        // sin tocar paralelos tampoco: una docente restringida no escribe matrículas (RestrictedTeacherEnrolmentFlowTest)
        assertThat(api.post(token, course() + "/enrollments", "{\"userIds\":[\"%s\"]}".formatted(ana))).hasStatus(403);
        assertThat(participants()).isEqualTo(before);
    }

    @Test
    void theCsvPlacesEachRowInItsGroupByIdNumberOrName() {
        String ana = api.createUser(admin, "ana");
        String luis = api.createUser(admin, "luis");
        String eva = api.createUser(admin, "eva");
        String out = csv("login,role,start,end,Paralelo\nana,student,,,PAR-A\nluis,student,,,b\neva,student,,,\n");
        assertThat(outcome(out, 0)).isEqualTo("CREATED");
        assertThat(outcome(out, 1)).isEqualTo("CREATED");
        assertThat(outcome(out, 2)).isEqualTo("CREATED");
        assertThat(memberIds(groupA)).containsExactly(ana);
        assertThat(memberIds(groupB)).containsExactly(luis);
        // vacío = sin cambio: eva queda sin paralelo, y reimportar con vacío no saca a ana del suyo
        csv("login,paralelo\nana,\n");
        assertThat(memberIds(groupA)).containsExactly(ana);
        assertThat(memberIds(groupA)).doesNotContain(eva);
        // sin cabecera, quinta columna; y un cambio de paralelo mueve
        csv("ana,student,,,B\n");
        assertThat(memberIds(groupB)).containsExactlyInAnyOrder(ana, luis);
        assertThat(memberIds(groupA)).isEmpty();
    }

    @Test
    void theJsonRowsCanCarryTheGroup() {
        String ana = api.createUser(admin, "ana");
        var r = api.post(admin, course() + "/enrollments/import", "{\"rows\":[{\"login\":\"ana\",\"group\":\"PAR-B\"},{\"login\":\"x\",\"group\":\"\"}]}");
        assertThat(r).hasStatusOk();
        assertThat(memberIds(groupB)).containsExactly(ana);
    }

    @Test
    void anUnknownGroupIsAnErrorOnThatRowOnly() {
        String ana = api.createUser(admin, "ana");
        api.createUser(admin, "luis");
        String out = csv("login,paralelo\nana,A\nluis,Z9\n");
        assertThat(outcome(out, 0)).isEqualTo("CREATED");
        assertThat(outcome(out, 1)).isEqualTo("ERROR");
        assertThat(message(out, 1)).isEqualTo("group-not-found");
        assertThat(participants()).isEqualTo(1);
        assertThat(memberIds(groupA)).containsExactly(ana);
    }

    @Test
    void aProtectedMembershipIsAnErrorOnThatRowOnly() {
        String ana = api.createUser(admin, "ana");
        api.createUser(admin, "luis");
        protectedInA(ana);
        int before = participants();
        String out = csv("login,paralelo\nana,B\nluis,B\nana,A\n");
        assertThat(outcome(out, 0)).isEqualTo("ERROR");
        assertThat(message(out, 0)).isEqualTo("group-membership-protected");
        assertThat(outcome(out, 1)).isEqualTo("CREATED");
        assertThat(outcome(out, 2)).isEqualTo("CREATED");                   // su propio paralelo no es un cambio
        assertThat(participants()).isEqualTo(before + 2);                   // luis y la matrícula manual de ana (fila 3)
        assertThat(memberIds(groupA)).containsExactly(ana);
        assertThat(memberIds(groupB)).hasSize(1);
    }

    @Test
    void theDryRunReportsTheSameErrorsWithoutWriting() {
        String ana = api.createUser(admin, "ana");
        api.createUser(admin, "luis");
        api.createUser(admin, "eva");
        protectedInA(ana);
        int before = participants();
        String body = "login,paralelo\nluis,B\neva,Z9\nana,B\n";
        var dry = api.postCsv(admin, course() + "/enrollments/import?dryRun=true", body);
        assertThat(dry).hasStatusOk();
        String out = TenantApi.body(dry);
        assertThat(outcome(out, 0)).isEqualTo("CREATED");
        assertThat(message(out, 1)).isEqualTo("group-not-found");
        assertThat(message(out, 2)).isEqualTo("group-membership-protected");
        assertThat(participants()).isEqualTo(before);
        assertThat(memberIds(groupB)).isEmpty();
        String real = csv(body);
        for (int i = 0; i < 3; i++) assertThat(outcome(real, i)).isEqualTo(outcome(out, i));
    }

    @Test
    void aFileWithoutTheColumnImportsAsBefore() {
        api.createUser(admin, "ana");
        api.createUser(admin, "luis");
        String out = csv("login,role\nana,student\nluis,teacher\n");
        assertThat(outcome(out, 0)).isEqualTo("CREATED");
        assertThat(outcome(out, 1)).isEqualTo("CREATED");
        assertThat(memberIds(groupA)).isEmpty();
        assertThat(memberIds(groupB)).isEmpty();
        var json = api.post(admin, course() + "/enrollments/import", "{\"rows\":[{\"login\":\"ana\",\"role\":\"student\"}]}");
        assertThat(json).hasStatusOk().bodyJson().extractingPath("$[0].outcome").isEqualTo("UPDATED");
    }
}
