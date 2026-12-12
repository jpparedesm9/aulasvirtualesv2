package cloud.aulasvirtuales.lms.designer;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: DesignerTestSupport
 *
 * Base of the class designer integration tests. Each test gets a provisioned institution with the designer switch on (turned on through
 * the platform console, as in production), a course with one unit created through the API, a teacher and a student enrolled in it.
 * {@link #institution} builds the same setup in another institution for isolation tests.
 */
public abstract class DesignerTestSupport extends AbstractIntegrationTest {

    protected static final String PLATFORM_HOST = "aulasvirtuales.cloud";

    /**
     * Class: Institution
     *
     * A provisioned institution with its API client, the admin, teacher and student tokens, one course and one unit of that course.
     */
    protected record Institution(TestFixtures.ProvisionedTenant tenant, TenantApi api, String admin, String teacher, String student,
                                 String courseId, String sectionId) { }

    @Autowired protected MockMvcTester mvc;
    @Autowired protected TestFixtures fixtures;
    @Autowired protected DataSource dataSource;

    protected Institution main;
    protected TenantApi api;
    protected String admin;
    protected String teacher;
    protected String student;
    protected String courseId;
    protected String sectionId;

    @BeforeEach
    void seedDesignerCourse() {
        main = institution("dsg");
        api = main.api();
        admin = main.admin();
        teacher = main.teacher();
        student = main.student();
        courseId = main.courseId();
        sectionId = main.sectionId();
    }

    /**
     * Function: institution
     *
     * Provisions an institution with the designer on, a course, one unit, and a teacher and a student enrolled in the course.
     *
     * Parameters:
     *
     *    prefix - Slug prefix of the new institution.
     *
     * Returns:
     *
     *    The new institution and its tokens and ids.
     */
    protected Institution institution(String prefix) {
        TestFixtures.ProvisionedTenant t = fixtures.provision(prefix);
        TenantApi a = new TenantApi(mvc, t.host());
        String adm = a.login(t.adminEmail(), t.adminPassword());
        String course = course(a, adm, "DSG1", "Ciencias Naturales");
        UUID teacherId = UUID.fromString(a.createUser(adm, "profe"));
        UUID studentId = UUID.fromString(a.createUser(adm, "alumna"));
        enrol(a, adm, course, teacherId, "teacher");
        enrol(a, adm, course, studentId, "student");
        String tch = a.login("profe", "ClaveUser123");
        String std = a.login("alumna", "ClaveUser123");
        switchDesigner(t.tenantId(), true);
        return new Institution(t, a, adm, tch, std, course, section(a, tch, course));
    }

    /** Creates a course of the institution as its admin; returns its id. */
    protected static String course(TenantApi a, String adminToken, String shortName, String fullName) {
        var r = a.post(adminToken, "/api/tenant/courses", "{\"shortName\":\"%s\",\"fullName\":\"%s\"}".formatted(shortName, fullName));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    /** Enrols the user in the course with the given role code. */
    protected static void enrol(TenantApi a, String adminToken, String course, UUID userId, String role) {
        assertThat(a.post(adminToken, "/api/tenant/courses/" + course + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    /** Creates a unit of the course as {@code token}; returns its id. */
    protected static String section(TenantApi a, String token, String course) {
        var s = a.post(token, "/api/tenant/courses/" + course + "/sections", "{\"title\":\"Unidad\"}");
        assertThat(s).hasStatus(201);
        return TenantApi.json(s, "$.id");
    }

    /**
     * Function: teacherOfAnotherCourse
     *
     * Creates a second course in the main institution and a teacher who is enrolled only in that course.
     *
     * Returns:
     *
     *    The access token of that teacher, who has no role in the main course.
     */
    protected String teacherOfAnotherCourse() {
        String other = course(api, admin, "DSG9", "Otro curso del colegio");
        UUID otherTeacher = UUID.fromString(api.createUser(admin, "profe-otro"));
        enrol(api, admin, other, otherTeacher, "teacher");
        return api.login("profe-otro", "ClaveUser123");
    }

    /** Creates another unit of the main course as the main teacher; returns its id. */
    protected String newUnit() { return section(api, teacher, courseId); }

    /** Turns the designer on or off for the institution through the platform console. */
    protected void switchDesigner(UUID tenantId, boolean enabled) {
        String root = TenantApi.json(mvc.post().uri("/api/auth/login").header("Host", PLATFORM_HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange(), "$.accessToken");
        assertThat(mvc.put().uri("/api/platform/tenants/" + tenantId + "/designer").header("Host", PLATFORM_HOST)
                .header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":" + enabled + "}")).hasStatusOk();
    }

    /** Closes the period of the main course: it becomes read-only. */
    protected void closeCoursePeriod() {
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
    }

    /** The draft route of a unit. */
    protected static String design(String section) { return "/api/tenant/sections/" + section + "/design"; }

    /** {@code GET} of the unit's draft as {@code token} in the main institution. */
    protected MvcTestResult getDesign(String token, String section) { return api.get(token, design(section)); }

    /** {@code PUT} of the unit's draft as {@code token} in the main institution. */
    protected MvcTestResult putDesign(String token, String section, String json) { return api.put(token, design(section), json); }

    /** A draft body with the given fields and the five blocks. */
    protected static String brief(String objective, int weeks, String level, String language, String tone) {
        return "{\"objective\":\"%s\",\"durationWeeks\":%d,\"level\":\"%s\",\"language\":\"%s\",\"tone\":\"%s\",\"blocks\":%s}"
                .formatted(objective, weeks, level, language, tone, "[\"RESOURCES\",\"ACTIVITIES\",\"ASSESSMENT\",\"PROJECT\",\"LIVE\"]");
    }

    /** Direct SQL with the application role and the main institution set (honours RLS). */
    protected void tenantSql(Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, main.tenant().tenantId().toString());
            work.accept(jdbc);
        });
    }
}
