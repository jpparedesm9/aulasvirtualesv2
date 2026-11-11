package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

class CourseGroupFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String courseId;

    @BeforeEach
    void seed() {
        t = fixtures.provision("grp");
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

    private String enrolled(String login, String role) {
        String id = api.createUser(admin, login);
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(id, role))).hasStatus(201);
        return api.login(login, "ClaveUser123");
    }

    private long countGroups(java.util.UUID tenantId) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new DataSourceTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenantId.toString());
            return jdbc.queryForObject("SELECT count(*) FROM course_group", Long.class);
        });
    }

    @Test
    void aCourseStartsWithoutGroupsAndInModeNone() {
        assertThat(api.get(admin, groups(courseId))).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(0);
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId)).hasStatusOk().bodyJson().extractingPath("$.groupMode").isEqualTo("NONE");
    }

    @Test
    void createRenameAndDeleteAGroup() {
        var created = api.post(admin, groups(courseId), "{\"name\":\"Paralelo A\",\"idNumber\":\"PA\",\"description\":\"Mañana\"}");
        assertThat(created).hasStatus(201).bodyJson().extractingPath("$.students").isEqualTo(0);
        String id = TenantApi.json(created, "$.id");

        assertThat(api.patch(admin, groups(courseId) + "/" + id, "{\"name\":\"Paralelo B\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.name").isEqualTo("Paralelo B");
        var list = api.get(admin, groups(courseId));
        assertThat(list).hasStatusOk().bodyJson().extractingPath("$[0].name").isEqualTo("Paralelo B");
        assertThat(list).bodyJson().extractingPath("$[0].idNumber").isEqualTo("PA");
        assertThat(list).bodyJson().extractingPath("$[0].teachers").isEqualTo(0);

        assertThat(api.delete(admin, groups(courseId) + "/" + id)).hasStatus(204);
        assertThat(api.get(admin, groups(courseId))).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(0);
        assertThat(api.delete(admin, groups(courseId) + "/" + id)).hasStatus(404);
    }

    @Test
    void namesAreUniquePerCourseIgnoringCase() {
        createGroup(courseId, "A");
        var dup = api.post(admin, groups(courseId), "{\"name\":\"a\"}");
        assertThat(dup).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GROUP_NAME_TAKEN");
        String other = newCourse("FIS101");
        assertThat(api.post(admin, groups(other), "{\"name\":\"a\"}")).hasStatus(201);
        // renombrar a un nombre ocupado también choca
        String b = createGroup(courseId, "B");
        assertThat(api.patch(admin, groups(courseId) + "/" + b, "{\"name\":\"A\"}")).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("GROUP_NAME_TAKEN");
    }

    @Test
    void idNumberIsUniquePerCourse() {
        assertThat(api.post(admin, groups(courseId), "{\"name\":\"A\",\"idNumber\":\"X1\"}")).hasStatus(201);
        assertThat(api.post(admin, groups(courseId), "{\"name\":\"B\",\"idNumber\":\"X1\"}")).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("GROUP_ID_NUMBER_TAKEN");
        // sin código no choca: varios paralelos pueden no tener
        assertThat(api.post(admin, groups(courseId), "{\"name\":\"C\"}")).hasStatus(201);
        assertThat(api.post(admin, groups(courseId), "{\"name\":\"D\"}")).hasStatus(201);
        String other = newCourse("FIS101");
        assertThat(api.post(admin, groups(other), "{\"name\":\"A\",\"idNumber\":\"X1\"}")).hasStatus(201);
    }

    @Test
    void onlyGroupManageWritesAndEnrolViewReads() {
        String assistant = enrolled("ayudante", "assistant");
        String student = enrolled("alumna", "student");
        String groupId = createGroup(courseId, "A");
        assertThat(api.get(assistant, groups(courseId))).hasStatusOk();
        assertThat(api.post(assistant, groups(courseId), "{\"name\":\"Z\"}")).hasStatus(403);
        assertThat(api.patch(assistant, groups(courseId) + "/" + groupId, "{\"name\":\"Z\"}")).hasStatus(403);
        assertThat(api.delete(assistant, groups(courseId) + "/" + groupId)).hasStatus(403);
        assertThat(api.get(student, groups(courseId))).hasStatus(403);
    }

    @Test
    void theModeIsChangedWithTheCourseAndValidated() {
        assertThat(api.put(admin, "/api/tenant/courses/" + courseId + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.mode").isEqualTo("SEPARATE");
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId)).bodyJson().extractingPath("$.groupMode").isEqualTo("SEPARATE");
        assertThat(api.put(admin, "/api/tenant/courses/" + courseId + "/groups/mode", "{\"mode\":\"X\"}")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId)).bodyJson().extractingPath("$.groupMode").isEqualTo("SEPARATE");
        // el modo viaja en la vista de «mis cursos»
        String student = enrolled("alumna", "student");
        assertThat(api.get(student, "/api/tenant/me/courses")).hasStatusOk().bodyJson().extractingPath("$[0].course.groupMode").isEqualTo("SEPARATE");
    }

    @Test
    void courseAccessSaysWhoCanManageGroups() {
        String teacher = enrolled("profe", "teacher");
        String assistant = enrolled("ayudante", "assistant");
        assertThat(api.get(teacher, "/api/tenant/courses/" + courseId + "/access")).hasStatusOk().bodyJson().extractingPath("$.canManageGroups").isEqualTo(true);
        assertThat(api.get(assistant, "/api/tenant/courses/" + courseId + "/access")).hasStatusOk().bodyJson().extractingPath("$.canManageGroups").isEqualTo(false);
    }

    @Test
    void groupsOfOneInstitutionAreInvisibleToAnother() {
        createGroup(courseId, "A");
        TestFixtures.ProvisionedTenant other = fixtures.provision("grq");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(countGroups(t.tenantId())).isEqualTo(1);
        assertThat(countGroups(other.tenantId())).isZero();
        assertThat(otherApi.get(otherAdmin, groups(courseId))).hasStatus(404);
    }

    @Test
    void deletingTheCourseDeletesItsGroups() {
        createGroup(courseId, "A");
        createGroup(courseId, "B");
        assertThat(countGroups(t.tenantId())).isEqualTo(2);
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId)).hasStatus(204);
        assertThat(countGroups(t.tenantId())).isZero();
    }
}
