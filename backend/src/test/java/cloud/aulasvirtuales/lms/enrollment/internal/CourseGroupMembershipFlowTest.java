package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

class CourseGroupMembershipFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String courseId;

    @BeforeEach
    void seed() {
        t = fixtures.provision("gmb");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = newCourse("MAT101");
    }

    private String newCourse(String shortName) {
        return TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"%s\",\"fullName\":\"Curso %s\"}".formatted(shortName, shortName)), "$.id");
    }

    private String groups(String course) { return "/api/tenant/courses/" + course + "/groups"; }

    private String createGroup(String course, String name) {
        var r = api.post(admin, groups(course), "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String members(String group) { return groups(courseId) + "/" + group + "/members"; }

    /** Crea el usuario y lo matricula a mano; devuelve su id. */
    private String enrolled(String login, String role) {
        String id = api.createUser(admin, login);
        enrolAs(id, role);
        return id;
    }

    private String enrolAs(String userId, String role) {
        var r = api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$[0].id");
    }

    private String add(String group, String... userIds) {
        String ids = String.join("\",\"", userIds);
        var r = api.post(admin, members(group), "{\"userIds\":[\"%s\"]}".formatted(ids));
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$[0].outcome");
    }

    private int memberCount(String group) {
        return TenantApi.json(api.get(admin, members(group)), "$.length()");
    }

    private String methodId(String type) {
        net.minidev.json.JSONArray ids = TenantApi.json(api.get(admin, "/api/tenant/courses/" + courseId + "/enrol-methods"),
                "$[?(@.type=='%s')].id".formatted(type));
        return (String) ids.get(0);
    }

    private void sql(Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new DataSourceTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            work.accept(jdbc);
        });
    }

    private long rows(String where, Object... args) {
        long[] n = new long[1];
        sql(jdbc -> n[0] = jdbc.queryForObject("SELECT count(*) FROM course_group_member WHERE " + where, Long.class, args));
        return n[0];
    }

    /** Pone una pertenencia ENROL a mano en la base: esta tarea aún no la crea ningún método. */
    private void insertEnrolMembership(String group, String userId, String methodId) {
        sql(jdbc -> jdbc.update("INSERT INTO course_group_member(id, tenant_id, group_id, course_id, user_id, source_type, source_id)"
                + " VALUES (gen_random_uuid(), ?::uuid, ?::uuid, ?::uuid, ?::uuid, 'ENROL', ?::uuid)",
                t.tenantId().toString(), group, courseId, userId, methodId));
    }

    private String cohortMethod(String... userIds) {
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"Cohorte\",\"idNumber\":\"C-1\"}"), "$.id");
        String ids = String.join("\",\"", userIds);
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"" + ids + "\"]}")).hasStatusOk();
        var created = api.post(admin, "/api/tenant/courses/" + courseId + "/enrol-methods",
                "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"student\"}".formatted(cohort));
        assertThat(created).hasStatus(201);
        return TenantApi.json(created, "$.id");
    }

    @Test
    void aStudentBelongsToOneGroupAndAddingMovesHer() {
        String alumna = enrolled("alumna", "student");
        String a = createGroup(courseId, "A");
        String b = createGroup(courseId, "B");
        assertThat(add(a, alumna)).isEqualTo("ADDED");
        assertThat(add(b, alumna)).isEqualTo("MOVED");
        assertThat(memberCount(a)).isZero();
        assertThat(api.get(admin, members(b))).hasStatusOk().bodyJson().extractingPath("$[0].user.id").isEqualTo(alumna);
        assertThat(api.get(admin, members(b))).bodyJson().extractingPath("$[0].teaching").isEqualTo(false);
        assertThat(api.get(admin, members(b))).bodyJson().extractingPath("$[0].source").isEqualTo("MANUAL");
    }

    @Test
    void aTeacherCanBelongToSeveralGroups() {
        String profe = enrolled("profe", "teacher");
        String a = createGroup(courseId, "A");
        String b = createGroup(courseId, "B");
        assertThat(add(a, profe)).isEqualTo("ADDED");
        assertThat(add(b, profe)).isEqualTo("ADDED");
        assertThat(api.get(admin, members(a))).bodyJson().extractingPath("$[0].teaching").isEqualTo(true);
        assertThat(api.get(admin, members(b))).bodyJson().extractingPath("$[0].teaching").isEqualTo(true);
    }

    @Test
    void onlyEnrolledPeopleCanBeAdded() {
        String ghost = api.createUser(admin, "fantasma");
        String a = createGroup(courseId, "A");
        assertThat(add(a, ghost)).isEqualTo("NOT_ENROLLED");
        assertThat(rows("group_id = ?::uuid", a)).isZero();
    }

    @Test
    void aSuspendedPersonCanBePlaced() {
        String alumna = api.createUser(admin, "alumna");
        String enrolment = enrolAs(alumna, "student");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrolment, "{\"suspended\":true}")).hasStatusOk();
        String a = createGroup(courseId, "A");
        assertThat(add(a, alumna)).isEqualTo("ADDED");
    }

    @Test
    void addingTwiceIsANoOp() {
        String alumna = enrolled("alumna", "student");
        String a = createGroup(courseId, "A");
        assertThat(add(a, alumna)).isEqualTo("ADDED");
        assertThat(add(a, alumna)).isEqualTo("ALREADY");
        assertThat(memberCount(a)).isEqualTo(1);
    }

    @Test
    void removingAManualMembership() {
        String alumna = enrolled("alumna", "student");
        String a = createGroup(courseId, "A");
        add(a, alumna);
        assertThat(api.delete(admin, members(a) + "/" + alumna)).hasStatus(204);
        assertThat(memberCount(a)).isZero();
        assertThat(api.delete(admin, members(a) + "/" + alumna)).hasStatus(404);
    }

    @Test
    void anEnrolMembershipIsProtected() {
        String alumna = enrolled("alumna", "student");
        String a = createGroup(courseId, "A");
        String b = createGroup(courseId, "B");
        insertEnrolMembership(a, alumna, methodId("MANUAL"));
        assertThat(api.get(admin, members(a))).bodyJson().extractingPath("$[0].source").isEqualTo("ENROL");
        // no se puede quitar a mano
        assertThat(api.delete(admin, members(a) + "/" + alumna)).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("GROUP_MEMBERSHIP_PROTECTED");
        // ni mover a otro paralelo: no cambia nada
        assertThat(add(b, alumna)).isEqualTo("PROTECTED");
        assertThat(memberCount(a)).isEqualTo(1);
        assertThat(memberCount(b)).isZero();
    }

    @Test
    void onlyGroupManageChangesMembersAndEnrolViewReads() {
        String alumnaId = enrolled("alumna", "student");
        enrolled("ayudante", "assistant");
        String assistant = api.login("ayudante", "ClaveUser123");
        String student = api.login("alumna", "ClaveUser123");
        String a = createGroup(courseId, "A");
        assertThat(api.get(assistant, members(a))).hasStatusOk();
        assertThat(api.post(assistant, members(a), "{\"userIds\":[\"%s\"]}".formatted(alumnaId))).hasStatus(403);
        add(a, alumnaId);
        assertThat(api.delete(assistant, members(a) + "/" + alumnaId)).hasStatus(403);
        assertThat(api.get(student, members(a))).hasStatus(403);
    }

    @Test
    void groupsOfAnotherCourseAreNotFoundThroughThisOne() {
        String other = newCourse("FIS101");
        String foreign = createGroup(other, "X");
        String alumna = enrolled("alumna", "student");
        assertThat(api.get(admin, members(foreign))).hasStatus(404);
        assertThat(api.post(admin, members(foreign), "{\"userIds\":[\"%s\"]}".formatted(alumna))).hasStatus(404);
        assertThat(api.delete(admin, members(foreign) + "/" + alumna)).hasStatus(404);
    }

    @Test
    void suspendingAnEnrolmentKeepsTheMembershipButNotTheCount() {
        String alumna = api.createUser(admin, "alumna");
        String enrolment = enrolAs(alumna, "student");
        String a = createGroup(courseId, "A");
        add(a, alumna);
        assertThat(api.get(admin, groups(courseId))).bodyJson().extractingPath("$[0].students").isEqualTo(1);

        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrolment, "{\"suspended\":true}")).hasStatusOk();
        assertThat(rows("group_id = ?::uuid", a)).isEqualTo(1);
        assertThat(api.get(admin, groups(courseId))).bodyJson().extractingPath("$[0].students").isEqualTo(0);

        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrolment, "{\"suspended\":false}")).hasStatusOk();
        assertThat(api.get(admin, groups(courseId))).bodyJson().extractingPath("$[0].students").isEqualTo(1);
    }

    @Test
    void removingTheLastEnrolmentRemovesTheMembership() {
        String alumna = api.createUser(admin, "alumna");
        String enrolment = enrolAs(alumna, "student");
        String a = createGroup(courseId, "A");
        add(a, alumna);
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrolment)).hasStatus(204);
        assertThat(rows("group_id = ?::uuid", a)).isZero();
    }

    @Test
    void removingOneOfTwoEnrolmentsKeepsTheMembership() {
        String alumna = api.createUser(admin, "alumna");
        String manual = enrolAs(alumna, "student");
        cohortMethod(alumna);
        String a = createGroup(courseId, "A");
        add(a, alumna);
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + manual)).hasStatus(204);
        assertThat(rows("group_id = ?::uuid", a)).isEqualTo(1);
        assertThat(api.get(admin, members(a))).bodyJson().extractingPath("$[0].user.id").isEqualTo(alumna);
    }

    @Test
    void deletingAnEnrolMethodCleansMembershipsOfThoseLeftWithoutEnrolment() {
        String solo = api.createUser(admin, "solo");          // solo por cohorte
        String both = api.createUser(admin, "ambas");         // por cohorte y a mano
        enrolAs(both, "student");
        String method = cohortMethod(solo, both);
        String a = createGroup(courseId, "A");
        String b = createGroup(courseId, "B");
        add(a, solo);
        add(b, both);

        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId + "/enrol-methods/" + method)).hasStatus(204);
        assertThat(rows("group_id = ?::uuid", a)).isZero();
        assertThat(rows("group_id = ?::uuid", b)).isEqualTo(1);
    }

    @Test
    void deletingAMethodDropsItsEnrolMemberships() {
        String alumna = api.createUser(admin, "alumna");
        enrolAs(alumna, "student");
        String method = cohortMethod(alumna);
        String a = createGroup(courseId, "A");
        insertEnrolMembership(a, alumna, method);
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId + "/enrol-methods/" + method)).hasStatus(204);
        // la pertenencia ENROL cae por la clave foránea; la matrícula manual sigue
        assertThat(rows("group_id = ?::uuid", a)).isZero();
    }

    @Test
    void deletingTheUserOrTheGroupCascades() {
        String u1 = enrolled("uno", "student");
        String u2 = enrolled("dos", "student");
        String a = createGroup(courseId, "A");
        String b = createGroup(courseId, "B");
        add(a, u1);
        add(b, u2);
        sql(jdbc -> jdbc.update("DELETE FROM app_user WHERE id = ?::uuid", u1));
        assertThat(rows("user_id = ?::uuid", u1)).isZero();
        assertThat(api.delete(admin, groups(courseId) + "/" + b)).hasStatus(204);
        assertThat(rows("user_id = ?::uuid", u2)).isZero();
    }

    @Test
    void deletingTheCourseCascades() {
        String u1 = enrolled("uno", "student");
        String a = createGroup(courseId, "A");
        add(a, u1);
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId)).hasStatus(204);
        assertThat(rows("user_id = ?::uuid", u1)).isZero();
    }

    @Test
    void countsSeparateStudentsFromTeachers() {
        String s1 = enrolled("uno", "student");
        String s2 = enrolled("dos", "student");
        String profe = enrolled("profe", "teacher");
        String a = createGroup(courseId, "A");
        add(a, s1);
        add(a, s2);
        add(a, profe);
        var list = api.get(admin, groups(courseId));
        assertThat(list).bodyJson().extractingPath("$[0].students").isEqualTo(2);
        assertThat(list).bodyJson().extractingPath("$[0].teachers").isEqualTo(1);
        assertThat(api.patch(admin, groups(courseId) + "/" + a, "{\"description\":\"x\"}")).bodyJson().extractingPath("$.students").isEqualTo(2);
    }

    @Test
    void aTeacherWithAlsoAStudentEnrolmentIsTreatedAsTeacher() {
        String persona = api.createUser(admin, "doble");
        enrolAs(persona, "teacher");
        cohortMethod(persona);   // segunda matrícula, de estudiante, por cohorte
        String a = createGroup(courseId, "A");
        String b = createGroup(courseId, "B");
        assertThat(add(a, persona)).isEqualTo("ADDED");
        assertThat(add(b, persona)).isEqualTo("ADDED");
        assertThat(rows("user_id = ?::uuid", persona)).isEqualTo(2);
    }

    @Test
    void aSuspendedTeacherStillAppearsAsTeaching() {
        String profe = api.createUser(admin, "profe");
        String enrolment = enrolAs(profe, "teacher");
        String a = createGroup(courseId, "A");
        add(a, profe);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrolment, "{\"suspended\":true}")).hasStatusOk();

        assertThat(api.get(admin, members(a))).bodyJson().extractingPath("$[0].teaching").isEqualTo(true);
        // los contadores siguen contando solo matrículas vigentes
        assertThat(api.get(admin, groups(courseId))).bodyJson().extractingPath("$[0].teachers").isEqualTo(0);
    }

    // ---- pendientes de la revisión de la tarea 2

    @Test
    void renamingToABlankNameIsAValidationError() {
        String a = createGroup(courseId, "A");
        assertThat(api.patch(admin, groups(courseId) + "/" + a, "{\"name\":\"   \"}")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(api.get(admin, groups(courseId))).bodyJson().extractingPath("$[0].name").isEqualTo("A");
    }

    @Test
    void aGroupOfAnotherCourseIsNotFoundForPatchAndDelete() {
        String other = newCourse("FIS101");
        String foreign = createGroup(other, "X");
        assertThat(api.patch(admin, groups(courseId) + "/" + foreign, "{\"name\":\"Y\"}")).hasStatus(404);
        assertThat(api.delete(admin, groups(courseId) + "/" + foreign)).hasStatus(404);
        assertThat(api.get(admin, groups(other))).bodyJson().extractingPath("$[0].name").isEqualTo("X");
    }

    @Test
    void patchingTheCourseWithoutGroupModeKeepsIt() {
        assertThat(api.put(admin, "/api/tenant/courses/" + courseId + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"fullName\":\"Otro nombre\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.groupMode").isEqualTo("SEPARATE");
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId)).bodyJson().extractingPath("$.groupMode").isEqualTo("SEPARATE");
    }
}
