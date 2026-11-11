package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import javax.sql.DataSource;
import net.minidev.json.JSONArray;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Un curso de un periodo cerrado es de solo lectura: ninguna puerta de escritura de matrículas, métodos de matrícula ni paralelos
 * responde (409 {@code COURSE_READ_ONLY}, después del permiso), las lecturas siguen igual y reabrir el periodo devuelve las escrituras.
 */
class ReadOnlyCourseEnrolmentFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired Permissions permissions;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin, courseId, groupA, groupB, a1, b1, nuevo, enrolmentA1, selfUser, selfToken, cohortId, cohortMethod, manualMethod, selfMethod;

    @BeforeEach
    void seed() {
        t = fixtures.provision("roe");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"ROE1\",\"fullName\":\"Curso ROE1\"}"), "$.id");
        groupA = group("A");
        groupB = group("B");
        a1 = enrolled("alumnoa1", "student");
        b1 = enrolled("alumnob1", "student");
        nuevo = api.createUser(admin, "nuevo");
        assertThat(api.post(admin, course() + "/groups/" + groupA + "/members", "{\"userIds\":[\"%s\"]}".formatted(a1))).hasStatusOk();
        assertThat(api.post(admin, course() + "/groups/" + groupB + "/members", "{\"userIds\":[\"%s\"]}".formatted(b1))).hasStatusOk();
        enrolmentA1 = enrolmentOf(a1);
        manualMethod = methodId("MANUAL");
        selfMethod = methodId("SELF");
        // un estudiante ya matriculado por autoservicio y otro que todavía no
        assertThat(api.patch(admin, course() + "/enrol-methods/" + selfMethod, "{\"enabled\":true}")).hasStatusOk();
        selfUser = api.createUser(admin, "autoservicio");
        selfToken = api.login("autoservicio", "ClaveUser123");
        assertThat(api.post(selfToken, course() + "/self-enrol", "{}")).hasStatusOk();
        // una cohorte conectada al curso
        cohortId = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"C1\",\"idNumber\":\"C1\"}"), "$.id");
        var created = api.post(admin, course() + "/enrol-methods", "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"student\"}".formatted(cohortId));
        assertThat(created).hasStatus(201);
        cohortMethod = TenantApi.json(created, "$.id");
    }

    private String course() { return "/api/tenant/courses/" + courseId; }
    private String group(String name) { return TenantApi.json(api.post(admin, course() + "/groups", "{\"name\":\"%s\"}".formatted(name)), "$.id"); }
    private String enrolled(String login, String role) {
        String id = api.createUser(admin, login);
        assertThat(api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(id, role))).hasStatus(201);
        return id;
    }
    private String enrolmentOf(String userId) {
        JSONArray s = TenantApi.json(api.get(admin, course() + "/participants?size=200"), "$.content[?(@.user.id=='" + userId + "')].enrollmentId");
        return s.get(0).toString();
    }
    private String methodId(String type) {
        JSONArray ids = TenantApi.json(api.get(admin, course() + "/enrol-methods"), "$[?(@.type=='" + type + "')].id");
        return (String) ids.get(0);
    }
    private String closedPeriod;
    private void close() {
        closedPeriod = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, course(), "{\"periodId\":\"%s\"}".formatted(closedPeriod))).hasStatusOk();
        status("CLOSED");
    }
    private void status(String s) {
        assertThat(api.put(admin, "/api/tenant/periods/" + closedPeriod + "/status", "{\"status\":\"%s\"}".formatted(s))).hasStatusOk();
    }
    private static void refused(MvcTestResult r) {
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
    }

    // ================================================================== escrituras bloqueadas

    @Test
    void noEnrolmentWriteWorksInAReadOnlyCourse() {
        close();
        refused(api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"]}".formatted(nuevo)));
        refused(api.patch(admin, course() + "/enrollments/" + enrolmentA1, "{\"suspended\":true}"));
        refused(api.delete(admin, course() + "/enrollments/" + enrolmentA1));
        refused(api.post(admin, course() + "/enrollments/import", "{\"rows\":[{\"login\":\"nuevo\"}]}"));
        refused(api.post(admin, course() + "/enrollments/import?dryRun=true", "{\"rows\":[{\"login\":\"nuevo\"}]}"));
        refused(api.postCsv(admin, course() + "/enrollments/import", "login\nnuevo\n"));
        refused(api.postCsv(admin, course() + "/enrollments/import?dryRun=true", "login\nnuevo\n"));
        refused(api.post(admin, course() + "/enrol-methods", "{\"type\":\"SELF\"}"));
        refused(api.patch(admin, course() + "/enrol-methods/" + selfMethod, "{\"enabled\":false}"));
        refused(api.delete(admin, course() + "/enrol-methods/" + cohortMethod));
        // nada cambió
        assertThat(participants()).contains(a1, b1, selfUser).doesNotContain(nuevo);
        assertThat(TenantApi.<JSONArray>json(api.get(admin, course() + "/enrol-methods"), "$[?(@.id=='" + cohortMethod + "')]")).hasSize(1);
    }

    @Test
    void noSectionWriteWorksInAReadOnlyCourse() {
        close();
        refused(api.post(admin, course() + "/groups", "{\"name\":\"C\"}"));
        refused(api.patch(admin, course() + "/groups/" + groupA, "{\"name\":\"Z\"}"));
        refused(api.delete(admin, course() + "/groups/" + groupB));
        refused(api.post(admin, course() + "/groups/" + groupA + "/members", "{\"userIds\":[\"%s\"]}".formatted(b1)));
        refused(api.delete(admin, course() + "/groups/" + groupA + "/members/" + a1));
        refused(api.put(admin, course() + "/groups/mode", "{\"mode\":\"SEPARATE\"}"));
        // nada cambió
        assertThat(TenantApi.<JSONArray>json(api.get(admin, course() + "/groups/" + groupA + "/members"), "$[*].user.id")).contains(a1);
        assertThat(TenantApi.<JSONArray>json(api.get(admin, course() + "/groups"), "$[*].id")).contains(groupA, groupB);
    }

    @Test
    void selfEnrolAndSelfUnenrolAreRefused() {
        String otro = api.createUser(admin, "otro");
        String otroToken = api.login("otro", "ClaveUser123");
        close();
        refused(api.post(otroToken, course() + "/self-enrol", "{}"));
        refused(api.delete(selfToken, course() + "/self-enrol"));
        assertThat(participants()).contains(selfUser).doesNotContain(otro);
    }

    // ================================================================== el permiso secundario manda sobre el 409

    @Test
    void withoutGroupManageTheAnswerIsStill403InAClosedCourse() {
        grantToUserRole("enrol:manage");
        grantToUserRole("enrol:config");
        String token = api.login("nuevo", "ClaveUser123");
        // sanidad: en un curso abierto ya es 403 (falta group:manage)
        assertThat(api.post(token, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"groupId\":\"%s\"}".formatted(b1, groupA))).hasStatus(403);
        close();
        assertThat(api.post(token, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"groupId\":\"%s\"}".formatted(b1, groupA))).hasStatus(403);
        assertThat(api.patch(token, course() + "/enrollments/" + enrolmentA1, "{\"groupId\":\"%s\"}".formatted(groupB))).hasStatus(403);
        assertThat(api.patch(token, course() + "/enrollments/" + enrolmentA1, "{\"clearGroup\":true}")).hasStatus(403);
        assertThat(api.post(token, course() + "/enrollments/import", "{\"rows\":[{\"login\":\"nuevo\",\"group\":\"A\"}]}")).hasStatus(403);
        assertThat(api.post(token, course() + "/enrol-methods", "{\"type\":\"SELF\",\"groupId\":\"%s\"}".formatted(groupA))).hasStatus(403);
        assertThat(api.patch(token, course() + "/enrol-methods/" + selfMethod, "{\"groupId\":\"%s\"}".formatted(groupA))).hasStatus(403);
        assertThat(api.patch(token, course() + "/enrol-methods/" + selfMethod, "{\"clearGroup\":true}")).hasStatus(403);
        // con el permiso completo, el cierre responde 409
        refused(api.patch(token, course() + "/enrol-methods/" + selfMethod, "{\"name\":\"X\"}"));
    }

    /** No hay editor de roles: el permiso se concede por SQL (con la RLS de la institución) al rol de todo usuario. */
    private void grantToUserRole(String capability) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            jdbc.update("""
                    INSERT INTO role_capability (id, tenant_id, role_id, capability_code, node_id, permission)
                    SELECT gen_random_uuid(), r.tenant_id, r.id, ?, n.id, 1 FROM role r JOIN scope_node n ON n.tenant_id = r.tenant_id AND n.level = 10
                    WHERE r.code = 'user'""", capability);
        });
        permissions.invalidateCaches();
    }

    // ================================================================== lecturas y permisos

    @Test
    void readsKeepWorking() {
        close();
        assertThat(participants()).contains(a1, b1, selfUser);
        assertThat(api.get(admin, course() + "/enrol-methods")).hasStatusOk();
        assertThat(api.get(admin, course() + "/groups")).hasStatusOk();
        assertThat(api.get(admin, course() + "/groups/" + groupA + "/members")).hasStatusOk();
        assertThat(api.get(admin, course() + "/groups/access")).hasStatusOk();
        assertThat(api.get(selfToken, course() + "/self-enrol")).hasStatusOk();
        assertThat(api.get(selfToken, "/api/tenant/me/courses")).hasStatusOk();
    }

    @Test
    void withoutThePermissionTheAnswerIsStill403() {
        String token = api.login("alumnoa1", "ClaveUser123");
        close();
        assertThat(api.post(token, course() + "/enrollments", "{\"userIds\":[\"%s\"]}".formatted(nuevo))).hasStatus(403);
        assertThat(api.post(token, course() + "/groups", "{\"name\":\"C\"}")).hasStatus(403);
        assertThat(api.post(token, course() + "/enrol-methods", "{\"type\":\"SELF\"}")).hasStatus(403);
    }

    @Test
    void reopeningThePeriodRestoresEveryWrite() {
        close();
        refused(api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"]}".formatted(nuevo)));
        status("ACTIVE");
        assertThat(api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"]}".formatted(nuevo))).hasStatus(201);
        assertThat(api.patch(admin, course() + "/enrollments/" + enrolmentA1, "{\"suspended\":true}")).hasStatusOk();
        assertThat(api.post(admin, course() + "/groups", "{\"name\":\"C\"}")).hasStatus(201);
        assertThat(api.put(admin, course() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        assertThat(api.post(admin, course() + "/enrol-methods", "{\"type\":\"SELF\"}")).hasStatus(201);
        assertThat(api.delete(selfToken, course() + "/self-enrol")).hasStatus(204);
    }

    @Test
    void aCohortConnectedToAReadOnlyCourseCannotBeDeleted() {
        close();
        refused(api.delete(admin, "/api/tenant/cohorts/" + cohortId));
        assertThat(api.get(admin, "/api/tenant/cohorts/" + cohortId)).hasStatusOk();
        status("ACTIVE");
        assertThat(api.delete(admin, "/api/tenant/cohorts/" + cohortId)).hasStatus(204);
    }

    @Test
    void aCohortWithoutReadOnlyCoursesIsDeletedAsBefore() {
        String libre = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"C2\",\"idNumber\":\"C2\"}"), "$.id");
        assertThat(api.delete(admin, "/api/tenant/cohorts/" + libre)).hasStatus(204);
    }

    // ================================================================== regresión: sin periodo y con periodo no cerrado

    @Test
    void aCourseWithoutPeriodIsUntouched() {
        assertThat(api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"]}".formatted(nuevo))).hasStatus(201);
        assertThat(api.patch(admin, course() + "/enrollments/" + enrolmentA1, "{\"suspended\":true}")).hasStatusOk();
        assertThat(api.post(admin, course() + "/enrollments/import?dryRun=true", "{\"rows\":[{\"login\":\"nuevo\"}]}")).hasStatusOk();
        assertThat(api.post(admin, course() + "/groups", "{\"name\":\"C\"}")).hasStatus(201);
        assertThat(api.patch(admin, course() + "/groups/" + groupA, "{\"name\":\"Z\"}")).hasStatusOk();
        assertThat(api.post(admin, course() + "/groups/" + groupA + "/members", "{\"userIds\":[\"%s\"]}".formatted(b1))).hasStatusOk();
        assertThat(api.delete(admin, course() + "/groups/" + groupA + "/members/" + b1)).hasStatus(204);
        assertThat(api.put(admin, course() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        assertThat(api.patch(admin, course() + "/enrol-methods/" + selfMethod, "{\"enabled\":false}")).hasStatusOk();
        assertThat(api.delete(admin, course() + "/enrollments/" + enrolmentA1)).hasStatus(204);
        assertThat(api.delete(selfToken, course() + "/self-enrol")).hasStatus(204);
        assertThat(api.delete(admin, course() + "/groups/" + groupB)).hasStatus(204);
        assertThat(api.delete(admin, "/api/tenant/cohorts/" + cohortId)).hasStatus(204);
    }

    @Test
    void aCourseOfAnActiveOrPlannedPeriodIsWrittenAsBefore() {
        close();
        for (String s : new String[] {"ACTIVE", "PLANNED"}) {
            status(s);
            assertThat(api.patch(admin, course() + "/groups/" + groupA, "{\"name\":\"" + s + "\"}")).hasStatusOk();
            assertThat(api.patch(admin, course() + "/enrollments/" + enrolmentA1, "{\"suspended\":false}")).hasStatusOk();
        }
    }

    private java.util.List<String> participants() {
        JSONArray ids = TenantApi.json(api.get(admin, course() + "/participants?size=200"), "$.content[*].user.id");
        return ids.stream().map(Object::toString).toList();
    }
}
