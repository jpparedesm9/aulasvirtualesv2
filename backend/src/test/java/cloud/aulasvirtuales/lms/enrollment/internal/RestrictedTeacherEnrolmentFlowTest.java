package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import javax.sql.DataSource;
import net.minidev.json.JSONArray;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Un docente restringido a su paralelo (curso en modo SEPARATE) no matricula, no edita matrículas, no da de baja, no importa y no busca
 * personas para matricular: con cualquiera de esas escrituras alcanzaría a estudiantes de otros paralelos o se levantaría la restricción
 * con una segunda cuenta. El docente sin paralelo, el de un curso en NONE o VISIBLE y el administrador siguen como antes.
 */
class RestrictedTeacherEnrolmentFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired Permissions permissions;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin, courseId, groupA, groupB, a1, b1, profeA, profeLibre, complice, tokenA, tokenLibre;

    @BeforeEach
    void seed() {
        t = fixtures.provision("rte");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"RTE1\",\"fullName\":\"Curso RTE1\"}"), "$.id");
        groupA = group("A");
        groupB = group("B");
        a1 = enrolled("alumnoa1", "student");
        b1 = enrolled("alumnob1", "student");
        profeA = enrolled("profea", "teacher");          // «Profesor»: enrol:manage, group:manage, course:update
        profeLibre = enrolled("profelibre", "teacher");  // «Profesor» sin paralelo: no restringido
        complice = api.createUser(admin, "complice");    // cuenta de la institución, sin matrícula en el curso
        add(groupA, a1, profeA);
        add(groupB, b1);
        mode("SEPARATE");
        tokenA = api.login("profea", "ClaveUser123");
        tokenLibre = api.login("profelibre", "ClaveUser123");
        // punto de partida: restringida, no ve a b1
        assertThat(studentIds(tokenA)).contains(a1).doesNotContain(b1);
        assertThat(TenantApi.<Boolean>json(api.get(tokenA, course() + "/groups/access"), "$.restricted")).isTrue();
    }

    private String course() { return "/api/tenant/courses/" + courseId; }
    private String group(String name) { return TenantApi.json(api.post(admin, course() + "/groups", "{\"name\":\"%s\"}".formatted(name)), "$.id"); }
    private String enrolled(String login, String role) {
        String id = api.createUser(admin, login);
        assertThat(api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(id, role))).hasStatus(201);
        return id;
    }
    private void add(String group, String... ids) {
        assertThat(api.post(admin, course() + "/groups/" + group + "/members", "{\"userIds\":[\"" + String.join("\",\"", ids) + "\"]}")).hasStatusOk();
    }
    private void mode(String mode) {
        assertThat(api.put(admin, course() + "/groups/mode", "{\"mode\":\"%s\"}".formatted(mode))).hasStatusOk();
    }
    private List<String> studentIds(String token) {
        JSONArray ids = TenantApi.json(api.get(token, course() + "/participants?size=200"), "$.content[*].user.id");
        return ids.stream().map(Object::toString).toList();
    }
    private String field(String userId, String field) {
        JSONArray s = TenantApi.json(api.get(admin, course() + "/participants?size=200"), "$.content[?(@.user.id=='" + userId + "')]." + field);
        return s.isEmpty() ? "ABSENT" : s.get(0).toString();
    }
    private String statusOf(String userId) { return field(userId, "status"); }
    private String enrolmentOf(String userId) { return field(userId, "enrollmentId"); }

    // ================================================================== la restringida no escribe matrículas

    @Test
    void enrollableUsersIsForbiddenToARestrictedTeacher() {
        var r = api.get(tokenA, course() + "/enrollable-users?query=alumnob1");
        assertThat(r).hasStatus(403);
        assertThat(TenantApi.body(r)).doesNotContain(b1).doesNotContain("alumnob1");
    }

    @Test
    void aRestrictedTeacherCannotSuspendAStudentOfAnotherSection() {
        assertThat(api.post(tokenA, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"suspended\":true}".formatted(b1))).hasStatus(403);
        assertThat(statusOf(b1)).isEqualTo("ACTIVE");
    }

    @Test
    void aRestrictedTeacherCannotUnenrolAStudentOfAnotherSection() {
        assertThat(api.post(tokenA, course() + "/enrollments", "{\"userIds\":[\"%s\"]}".formatted(b1))).hasStatus(403);
        assertThat(api.delete(tokenA, course() + "/enrollments/" + enrolmentOf(b1))).hasStatus(403);
        JSONArray membersB = TenantApi.json(api.get(admin, course() + "/groups/" + groupB + "/members"), "$[*].user.id");
        assertThat(statusOf(b1)).isEqualTo("ACTIVE");
        assertThat(membersB.stream().map(Object::toString).toList()).contains(b1);
    }

    @Test
    void aRestrictedTeacherCannotChangeTheRoleOfAStudentOfAnotherSection() {
        assertThat(api.post(tokenA, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(b1))).hasStatus(403);
        assertThat(field(b1, "roleCode")).isEqualTo("student");
    }

    @Test
    void aRestrictedTeacherCannotLiftHerRestrictionThroughASecondAccount() {
        assertThat(api.post(tokenA, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(complice))).hasStatus(403);
        assertThat(statusOf(complice)).isEqualTo("ABSENT");
        assertThat(TenantApi.<Boolean>json(api.get(tokenA, course() + "/groups/access"), "$.restricted")).isTrue();
        assertThat(studentIds(tokenA)).doesNotContain(b1);
    }

    @Test
    void aRestrictedTeacherCannotEnrolANewStudentSheWouldNotSee() {
        String nuevo = api.createUser(admin, "nuevo");
        assertThat(api.post(tokenA, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"student\"}".formatted(nuevo))).hasStatus(403);
        assertThat(api.post(tokenA, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"groupId\":\"%s\"}".formatted(nuevo, groupA))).hasStatus(403);
        assertThat(statusOf(nuevo)).isEqualTo("ABSENT");
    }

    @Test
    void patchWithOrWithoutASectionFieldIsForbiddenToARestrictedTeacher() {
        // también sobre una estudiante de su propio paralelo: ninguna escritura de matrícula
        assertThat(api.patch(tokenA, course() + "/enrollments/" + enrolmentOf(b1), "{\"suspended\":true}")).hasStatus(403);
        assertThat(api.patch(tokenA, course() + "/enrollments/" + enrolmentOf(a1), "{\"suspended\":true}")).hasStatus(403);
        assertThat(api.patch(tokenA, course() + "/enrollments/" + enrolmentOf(a1), "{\"groupId\":\"%s\"}".formatted(groupA))).hasStatus(403);
        assertThat(statusOf(b1)).isEqualTo("ACTIVE");
        assertThat(statusOf(a1)).isEqualTo("ACTIVE");
    }

    @Test
    void importAndItsDryRunAreForbiddenToARestrictedTeacherWithOrWithoutASectionColumn() {
        String plain = "{\"rows\":[{\"login\":\"alumnob1\",\"role\":\"teacher\"}]}";
        String withGroup = "{\"rows\":[{\"login\":\"alumnob1\",\"group\":\"A\"}]}";
        assertThat(api.post(tokenA, course() + "/enrollments/import", plain)).hasStatus(403);
        assertThat(api.post(tokenA, course() + "/enrollments/import", withGroup)).hasStatus(403);
        assertThat(api.post(tokenA, course() + "/enrollments/import?dryRun=true", plain)).hasStatus(403);
        assertThat(api.post(tokenA, course() + "/enrollments/import?dryRun=true", withGroup)).hasStatus(403);
        assertThat(api.postCsv(tokenA, course() + "/enrollments/import", "login,role\nalumnob1,teacher\n")).hasStatus(403);
        assertThat(api.postCsv(tokenA, course() + "/enrollments/import?dryRun=true", "login\nalumnob1\n")).hasStatus(403);
        assertThat(field(b1, "roleCode")).isEqualTo("student");
    }

    // ================================================================== N-1: la auto-matrícula con paralelo de destino

    private String selfMethodTargeting(String group) {
        String self = TenantApi.<JSONArray>json(api.get(admin, course() + "/enrol-methods"), "$[?(@.type=='SELF')].id").get(0).toString();
        assertThat(api.patch(admin, course() + "/enrol-methods/" + self, "{\"enabled\":true,\"groupId\":\"%s\"}".formatted(group))).hasStatusOk();
        return self;
    }
    private List<String> membersOf(String group) {
        JSONArray ids = TenantApi.json(api.get(admin, course() + "/groups/" + group + "/members"), "$[*].user.id");
        return ids.stream().map(Object::toString).toList();
    }

    @Test
    void aRestrictedTeacherCannotJoinAnotherSectionThroughSelfEnrolment() {
        String self = selfMethodTargeting(groupB);
        assertThat(api.post(tokenA, course() + "/self-enrol", "{}")).hasStatus(403);
        assertThat(api.post(tokenA, course() + "/self-enrol", "{\"methodId\":\"%s\"}".formatted(self))).hasStatus(403);
        assertThat(membersOf(groupB)).doesNotContain(profeA);
        assertThat(TenantApi.<Boolean>json(api.get(tokenA, course() + "/groups/access"), "$.restricted")).isTrue();
        assertThat(studentIds(tokenA)).contains(a1).doesNotContain(b1);
    }

    @Test
    void selfEnrolmentWithATargetStillWorksForWhoeverIsNotRestricted() {
        selfMethodTargeting(groupB);
        // una docente sin paralelo ya ve todo el curso: nada que ampliar
        assertThat(api.post(tokenLibre, course() + "/self-enrol", "{}")).hasStatusOk();
        assertThat(membersOf(groupB)).contains(profeLibre);
        // una cuenta sin matrícula entra por el método y cae en su paralelo, como antes
        String token = api.login("complice", "ClaveUser123");
        assertThat(api.post(token, course() + "/self-enrol", "{}")).hasStatusOk();
        assertThat(membersOf(groupB)).contains(complice);
    }

    @Test
    void aRestrictedTeacherStillSelfEnrolsThroughAMethodWithoutTarget() {
        String self = TenantApi.<JSONArray>json(api.get(admin, course() + "/enrol-methods"), "$[?(@.type=='SELF')].id").get(0).toString();
        assertThat(api.patch(admin, course() + "/enrol-methods/" + self, "{\"enabled\":true}")).hasStatusOk();
        assertThat(api.post(tokenA, course() + "/self-enrol", "{}")).hasStatusOk();
        assertThat(membersOf(groupB)).doesNotContain(profeA);
        assertThat(studentIds(tokenA)).contains(a1).doesNotContain(b1);
    }

    // ================================================================== quien no está restringido, como antes

    @Test
    void anUnassignedTeacherStillManagesEnrolments() {
        String nuevo = api.createUser(admin, "nuevo");
        assertThat(api.get(tokenLibre, course() + "/enrollable-users?query=nuevo")).hasStatusOk();
        assertThat(api.post(tokenLibre, course() + "/enrollments", "{\"userIds\":[\"%s\"]}".formatted(nuevo))).hasStatus(201);
        assertThat(api.patch(tokenLibre, course() + "/enrollments/" + enrolmentOf(nuevo), "{\"suspended\":true}")).hasStatusOk();
        assertThat(statusOf(nuevo)).isEqualTo("SUSPENDED");
        assertThat(api.post(tokenLibre, course() + "/enrollments/import?dryRun=true", "{\"rows\":[{\"login\":\"nuevo\"}]}")).hasStatusOk();
        assertThat(api.post(tokenLibre, course() + "/enrollments/import", "{\"rows\":[{\"login\":\"nuevo\"}]}")).hasStatusOk();
        assertThat(api.delete(tokenLibre, course() + "/enrollments/" + enrolmentOf(nuevo))).hasStatus(204);
        assertThat(statusOf(nuevo)).isEqualTo("ABSENT");
    }

    @Test
    void theAdminStillManagesEnrolments() {
        assertThat(api.get(admin, course() + "/enrollable-users?query=alumnob1")).hasStatusOk();
        assertThat(api.patch(admin, course() + "/enrollments/" + enrolmentOf(b1), "{\"suspended\":true}")).hasStatusOk();
        assertThat(api.post(admin, course() + "/enrollments/import?dryRun=true", "{\"rows\":[{\"login\":\"alumnob1\",\"group\":\"B\"}]}")).hasStatusOk();
        assertThat(api.delete(admin, course() + "/enrollments/" + enrolmentOf(b1))).hasStatus(204);
    }

    @Test
    void inModesNoneAndVisibleTheTeacherOfASectionStillManagesEnrolments() {
        for (String m : List.of("NONE", "VISIBLE")) {
            mode(m);
            String nuevo = api.createUser(admin, "nuevo" + m.toLowerCase());
            assertThat(api.get(tokenA, course() + "/enrollable-users?query=nuevo")).as(m).hasStatusOk();
            assertThat(api.post(tokenA, course() + "/enrollments", "{\"userIds\":[\"%s\"]}".formatted(nuevo))).as(m).hasStatus(201);
            assertThat(api.patch(tokenA, course() + "/enrollments/" + enrolmentOf(nuevo), "{\"suspended\":true}")).as(m).hasStatusOk();
            assertThat(api.post(tokenA, course() + "/enrollments/import?dryRun=true", "{\"rows\":[{\"login\":\"%s\"}]}".formatted("nuevo" + m.toLowerCase()))).as(m).hasStatusOk();
            assertThat(api.delete(tokenA, course() + "/enrollments/" + enrolmentOf(nuevo))).as(m).hasStatus(204);
        }
    }

    // ================================================================== M-3: el paralelo de destino de un método

    @Test
    void aRestrictedCallerWithEnrolConfigCannotSetOrClearTheTargetSectionOfAMethod() {
        grantToTeacherRole("enrol:config");
        assertThat(api.post(tokenA, course() + "/enrol-methods", "{\"type\":\"SELF\",\"groupId\":\"%s\"}".formatted(groupA))).hasStatus(403);
        String self = TenantApi.<JSONArray>json(api.get(admin, course() + "/enrol-methods"), "$[?(@.type=='SELF')].id").get(0).toString();
        assertThat(api.patch(tokenA, course() + "/enrol-methods/" + self, "{\"groupId\":\"%s\"}".formatted(groupA))).hasStatus(403);
        assertThat(api.patch(tokenA, course() + "/enrol-methods/" + self, "{\"clearGroup\":true}")).hasStatus(403);
        // sin tocar el paralelo, enrol:config basta (como antes)
        assertThat(api.patch(tokenA, course() + "/enrol-methods/" + self, "{\"name\":\"Autoservicio\"}")).hasStatusOk();
        // el administrador, como antes
        assertThat(api.patch(admin, course() + "/enrol-methods/" + self, "{\"groupId\":\"%s\"}".formatted(groupA))).hasStatusOk();
        assertThat(api.post(admin, course() + "/enrol-methods", "{\"type\":\"SELF\",\"name\":\"Otro\",\"groupId\":\"%s\"}".formatted(groupB))).hasStatus(201);
    }

    /** No hay editor de roles: el permiso se concede por SQL (con la RLS de la institución) y se vacía la caché de decisiones. */
    private void grantToTeacherRole(String capability) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            jdbc.update("""
                    INSERT INTO role_capability (id, tenant_id, role_id, capability_code, node_id, permission)
                    SELECT gen_random_uuid(), r.tenant_id, r.id, ?, n.id, 1 FROM role r JOIN scope_node n ON n.tenant_id = r.tenant_id AND n.level = 10
                    WHERE r.code = 'teacher'""", capability);
        });
        permissions.invalidateCaches();
    }
}
