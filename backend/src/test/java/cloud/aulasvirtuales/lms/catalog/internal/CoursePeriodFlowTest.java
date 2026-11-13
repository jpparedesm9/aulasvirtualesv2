package cloud.aulasvirtuales.lms.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** El periodo de un curso y el curso de solo lectura cuando su periodo está cerrado. */
class CoursePeriodFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String courseId;

    @BeforeEach
    void seed() {
        t = fixtures.provision("cper");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = course("PER101");
    }

    private String course(String code) {
        var r = api.post(admin, "/api/tenant/courses", "{\"shortName\":\"%s\",\"fullName\":\"Curso %s\"}".formatted(code, code));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String period(String name) {
        var r = api.post(admin, "/api/tenant/periods", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private void status(String periodId, String status) {
        assertThat(api.put(admin, "/api/tenant/periods/" + periodId + "/status", "{\"status\":\"%s\"}".formatted(status))).hasStatusOk();
    }

    private void assign(String course, String periodId) {
        assertThat(api.patch(admin, "/api/tenant/courses/" + course, "{\"periodId\":\"%s\"}".formatted(periodId))).hasStatusOk();
    }

    private String closedCourse() {
        String p = period("Cerrado");
        assign(courseId, p);
        status(p, "CLOSED");
        return p;
    }

    private String enrolled(String username, String role) {
        String id = api.createUser(admin, username);
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(id, role))).hasStatus(201);
        return api.login(username, "ClaveUser123");
    }

    private Object readOnly(String token, String course) {
        var r = api.get(token, "/api/tenant/courses/" + course);
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.readOnly");
    }

    private static void assertReadOnly(MvcTestResult r) {
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
    }

    @Test
    void aCourseStartsWithoutPeriodAndWritable() {
        var r = api.get(admin, "/api/tenant/courses/" + courseId);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.periodId").isNull();
        assertThat(r).bodyJson().extractingPath("$.readOnly").isEqualTo(false);

        var access = api.get(admin, "/api/tenant/courses/" + courseId + "/access");
        assertThat(access).hasStatusOk().bodyJson().extractingPath("$.readOnly").isEqualTo(false);
        assertThat(access).bodyJson().extractingPath("$.canUpdate").isEqualTo(true);
        assertThat(access).bodyJson().extractingPath("$.canViewAsEditor").isEqualTo(true);
        assertThat(access).bodyJson().extractingPath("$.canDelete").isEqualTo(true);
        assertThat(access).bodyJson().extractingPath("$.canViewEnrolments").isEqualTo(true);
        assertThat(access).bodyJson().extractingPath("$.canManageEnrolments").isEqualTo(true);
        assertThat(access).bodyJson().extractingPath("$.canConfigureEnrolments").isEqualTo(true);
        assertThat(access).bodyJson().extractingPath("$.canManageGroups").isEqualTo(true);

        // la lista también lleva los dos campos
        var list = api.get(admin, "/api/tenant/courses?period=all"); // la lista por defecto esconde cerrados y planificados
        assertThat(list).hasStatusOk().bodyJson().extractingPath("$.content[0].periodId").isNull();
        assertThat(list).bodyJson().extractingPath("$.content[0].readOnly").isEqualTo(false);
    }

    @Test
    void assignAndClearThePeriodFromTheCourseSettings() {
        String p = period("Año 2026");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(p))).hasStatusOk()
                .bodyJson().extractingPath("$.periodId").isEqualTo(p);
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId)).hasStatusOk().bodyJson().extractingPath("$.periodId").isEqualTo(p);
        assertThat(api.get(admin, "/api/tenant/periods")).hasStatusOk().bodyJson().extractingPath("$[0].courseCount").isEqualTo(1);

        // un PATCH sin periodo no lo toca
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"fullName\":\"Renombrado\"}")).hasStatusOk()
                .bodyJson().extractingPath("$.periodId").isEqualTo(p);

        // clearPeriod gana sobre periodId
        String otro = period("Otro");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId,
                "{\"periodId\":\"%s\",\"clearPeriod\":true}".formatted(otro))).hasStatusOk()
                .bodyJson().extractingPath("$.periodId").isNull();
        assertThat(api.get(admin, "/api/tenant/periods")).hasStatusOk()
                .bodyJson().extractingPath("$[*].courseCount").asArray().containsExactly(0, 0);

        // un periodo que no existe: 404
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId,
                "{\"periodId\":\"00000000-0000-0000-0000-000000000001\"}")).hasStatus(404);
    }

    @Test
    void closingThePeriodMakesItsCoursesReadOnlyAndReopeningUndoesIt() {
        String p = period("Semestre 1");
        String q = period("Semestre 2");
        String otro = course("PER202");
        assign(courseId, p);
        assign(otro, q);

        status(p, "CLOSED");
        assertThat(readOnly(admin, courseId)).isEqualTo(true);
        assertThat(readOnly(admin, otro)).isEqualTo(false);
        var list = api.get(admin, "/api/tenant/courses?period=all"); // la lista por defecto esconde cerrados y planificados
        assertThat(list).hasStatusOk().bodyJson().extractingPath("$.content[?(@.shortName=='PER101')].readOnly").asArray().containsExactly(true);
        assertThat(list).bodyJson().extractingPath("$.content[?(@.shortName=='PER202')].readOnly").asArray().containsExactly(false);
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/access")).hasStatusOk()
                .bodyJson().extractingPath("$.readOnly").isEqualTo(true);

        status(p, "ACTIVE");
        assertThat(readOnly(admin, courseId)).isEqualTo(false);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"fullName\":\"De nuevo editable\"}")).hasStatusOk();
    }

    @Test
    void aPlannedOrActivePeriodDoesNotRestrictAnything() {
        String p = period("Planificado");
        assign(courseId, p);
        assertThat(readOnly(admin, courseId)).isEqualTo(false);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"fullName\":\"Editado en planificado\"}")).hasStatusOk();
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/access")).hasStatusOk()
                .bodyJson().extractingPath("$.canUpdate").isEqualTo(true);

        status(p, "ACTIVE");
        assertThat(readOnly(admin, courseId)).isEqualTo(false);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"fullName\":\"Editado en activo\"}")).hasStatusOk();
        String otro = period("Activo 2");
        status(otro, "ACTIVE");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(otro))).hasStatusOk();
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/move", "{\"categoryId\":null}")).hasStatusOk();
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId)).hasStatus(204);
    }

    @Test
    void aReadOnlyCourseCannotBeEditedMovedDeletedOrTakenOutOfItsPeriod() {
        closedCourse();
        String otro = period("Abierto");
        String category = TenantApi.json(api.post(admin, "/api/tenant/categories", "{\"name\":\"Destino\"}"), "$.id");

        assertReadOnly(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"fullName\":\"Cambio\"}"));
        assertReadOnly(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"clearPeriod\":true}"));
        assertReadOnly(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(otro)));
        assertReadOnly(api.post(admin, "/api/tenant/courses/" + courseId + "/move", "{\"categoryId\":\"%s\"}".formatted(category)));
        assertReadOnly(api.delete(admin, "/api/tenant/courses/" + courseId));

        // nada cambió
        var r = api.get(admin, "/api/tenant/courses/" + courseId);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.fullName").isEqualTo("Curso PER101");
        assertThat(r).bodyJson().extractingPath("$.categoryId").isNull();
        assertThat(r).bodyJson().extractingPath("$.readOnly").isEqualTo(true);
    }

    @Test
    void aCourseCannotBeAssignedToAClosedPeriod() {
        String p = period("Ya cerrado");
        status(p, "CLOSED");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(p))).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("PERIOD_CLOSED");
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId)).hasStatusOk().bodyJson().extractingPath("$.periodId").isNull();
    }

    @Test
    void withoutCourseUpdateTheAnswerIsStill403() {
        String student = enrolled("alumno", "student");
        closedCourse();
        assertThat(api.patch(student, "/api/tenant/courses/" + courseId, "{\"fullName\":\"Cambio\"}")).hasStatus(403);
        assertThat(api.patch(student, "/api/tenant/courses/" + courseId, "{\"clearPeriod\":true}")).hasStatus(403);
        assertThat(api.post(student, "/api/tenant/courses/" + courseId + "/move", "{\"categoryId\":null}")).hasStatus(403);
        assertThat(api.delete(student, "/api/tenant/courses/" + courseId)).hasStatus(403);
    }

    @Test
    void courseAccessDropsWritePermissionsWhileReadOnly() {
        String teacher = enrolled("profe", "teacher");
        String student = enrolled("alumno", "student");
        String uri = "/api/tenant/courses/" + courseId + "/access";
        var before = api.get(teacher, uri);
        assertThat(before).hasStatusOk().bodyJson().extractingPath("$.canUpdate").isEqualTo(true);
        // Sin periodo cerrado, ver como editor coincide con editar.
        assertThat(before).bodyJson().extractingPath("$.canViewAsEditor").isEqualTo(true);
        assertThat(api.get(student, uri)).hasStatusOk().bodyJson().extractingPath("$.canViewAsEditor").isEqualTo(false);
        assertThat(before).bodyJson().extractingPath("$.canManageEnrolments").isEqualTo(true);
        assertThat(before).bodyJson().extractingPath("$.canManageGroups").isEqualTo(true);

        closedCourse();
        var after = api.get(teacher, uri);
        assertThat(after).hasStatusOk().bodyJson().extractingPath("$.readOnly").isEqualTo(true);
        assertThat(after).bodyJson().extractingPath("$.canUpdate").isEqualTo(false);
        assertThat(after).bodyJson().extractingPath("$.canDelete").isEqualTo(false);
        assertThat(after).bodyJson().extractingPath("$.canManageEnrolments").isEqualTo(false);
        assertThat(after).bodyJson().extractingPath("$.canConfigureEnrolments").isEqualTo(false);
        assertThat(after).bodyJson().extractingPath("$.canManageGroups").isEqualTo(false);
        assertThat(after).bodyJson().extractingPath("$.canViewEnrolments").isEqualTo(true);
        // Leer como editor (borradores, vista de editor) no baja con el periodo: no concede ninguna escritura.
        assertThat(after).bodyJson().extractingPath("$.canViewAsEditor").isEqualTo(true);
        var adminAfter = api.get(admin, uri);
        assertThat(adminAfter).hasStatusOk().bodyJson().extractingPath("$.canUpdate").isEqualTo(false);
        assertThat(adminAfter).bodyJson().extractingPath("$.canViewAsEditor").isEqualTo(true);
        var studentAfter = api.get(student, uri);
        assertThat(studentAfter).hasStatusOk().bodyJson().extractingPath("$.canViewAsEditor").isEqualTo(false);
        assertThat(studentAfter).bodyJson().extractingPath("$.canUpdate").isEqualTo(false);
    }

    /**
     * Calificar ({@code assignment:grade}) y ver todo el libro ({@code grades:viewall}) llegan en el acceso al curso para la entrada
     * «Calificaciones»; son lecturas del libro (la cuadrícula) y, como emitir certificados, no bajan con el periodo cerrado: las celdas las
     * bloquea el servidor con COURSE_READ_ONLY.
     */
    @Test
    void courseAccessCarriesGradebookPermissionsAndKeepsThemWhileReadOnly() {
        String teacher = enrolled("profe", "teacher");
        String student = enrolled("alumno", "student");
        String uri = "/api/tenant/courses/" + courseId + "/access";
        var t1 = api.get(teacher, uri);
        assertThat(t1).hasStatusOk().bodyJson().extractingPath("$.canGrade").isEqualTo(true);
        assertThat(t1).bodyJson().extractingPath("$.canViewAllGrades").isEqualTo(false);
        var s1 = api.get(student, uri);
        assertThat(s1).hasStatusOk().bodyJson().extractingPath("$.canGrade").isEqualTo(false);
        assertThat(s1).bodyJson().extractingPath("$.canViewAllGrades").isEqualTo(false);
        // El administrador (arquetipo MANAGER) tiene grades:viewall.
        var a1 = api.get(admin, uri);
        assertThat(a1).hasStatusOk().bodyJson().extractingPath("$.canGrade").isEqualTo(true);
        assertThat(a1).bodyJson().extractingPath("$.canViewAllGrades").isEqualTo(true);

        closedCourse();
        assertThat(api.get(teacher, uri)).hasStatusOk().bodyJson().extractingPath("$.canGrade").isEqualTo(true);
        assertThat(api.get(admin, uri)).hasStatusOk().bodyJson().extractingPath("$.canViewAllGrades").isEqualTo(true);
        assertThat(api.get(student, uri)).hasStatusOk().bodyJson().extractingPath("$.canGrade").isEqualTo(false);
    }

    @Test
    void aPeriodWithCoursesCannotBeDeleted() {
        String p = period("Con cursos");
        assign(courseId, p);
        assertThat(api.delete(admin, "/api/tenant/periods/" + p)).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("PERIOD_IN_USE");
        status(p, "CLOSED");
        assertThat(api.delete(admin, "/api/tenant/periods/" + p)).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("PERIOD_IN_USE");
    }

    @Test
    void myCoursesCarryThePeriodAndTheReadOnlyFlag() {
        String student = enrolled("matriculada", "student");
        var before = api.get(student, "/api/tenant/me/courses");
        assertThat(before).hasStatusOk().bodyJson().extractingPath("$[0].course.periodId").isNull();
        assertThat(before).bodyJson().extractingPath("$[0].course.readOnly").isEqualTo(false);

        String p = closedCourse();
        var after = api.get(student, "/api/tenant/me/courses");
        assertThat(after).hasStatusOk().bodyJson().extractingPath("$[0].course.periodId").isEqualTo(p);
        assertThat(after).bodyJson().extractingPath("$[0].course.readOnly").isEqualTo(true);
    }
}
