package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.HashProbe;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class EnrollmentFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired org.springframework.context.ApplicationContext context;
    @Autowired EnrollmentJobs jobs;
    @Autowired cloud.aulasvirtuales.lms.enrollment.Enrollments enrollmentsApi;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String courseId;

    @BeforeEach
    void seed() {
        t = fixtures.provision("enr");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT101\",\"fullName\":\"Matemática 101\"}"), "$.id");
    }

    private String user(String name) { return api.createUser(admin, name); }

    private String enrol(String userId, String role) {
        var r = api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$[0].id");
    }

    private String methodId(String type) {
        net.minidev.json.JSONArray ids = TenantApi.json(api.get(admin, "/api/tenant/courses/" + courseId + "/enrol-methods"),
                "$[?(@.type=='%s')].id".formatted(type));
        return (String) ids.get(0);
    }

    private boolean inMyCourses(String token) {
        var r = api.get(token, "/api/tenant/me/courses");
        assertThat(r).hasStatusOk();
        net.minidev.json.JSONArray ids = TenantApi.json(r, "$[*].course.id");
        return ids.contains(courseId);
    }

    @Test
    void newCoursesGetManualAndDisabledSelfMethods() {
        var r = api.get(admin, "/api/tenant/courses/" + courseId + "/enrol-methods");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(2);
        assertThat(r).bodyJson().extractingPath("$[?(@.type=='MANUAL')].enabled").asArray().containsExactly(true);
        assertThat(r).bodyJson().extractingPath("$[?(@.type=='SELF')].enabled").asArray().containsExactly(false);
    }

    @Test
    void manualEnrolmentGrantsCourseRoleAndUnenrolmentRevokesIt() {
        String alumnaId = user("alumna");
        String alumna = api.login("alumna", "ClaveUser123");
        assertThat(inMyCourses(alumna)).isFalse();

        String enrollmentId = enrol(alumnaId, "student");
        assertThat(inMyCourses(alumna)).isTrue();
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/participants")).hasStatusOk()
                .bodyJson().extractingPath("$.content[0].roleCode").isEqualTo("student");
        // un estudiante ve el curso pero no gestiona matrículas
        assertThat(api.get(alumna, "/api/tenant/courses/" + courseId + "/participants")).hasStatus(403);
        assertThat(api.post(alumna, "/api/tenant/courses/" + courseId + "/enrollments", "{\"userIds\":[\"%s\"]}".formatted(alumnaId))).hasStatus(403);

        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrollmentId)).hasStatus(204);
        assertThat(inMyCourses(alumna)).isFalse();
    }

    @Test
    void courseAccessReflectsTheCapabilitiesOnThatCourse() {
        String teacherId = user("docacc");
        String studentId = user("estacc");
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        String uri = "/api/tenant/courses/" + courseId + "/access";
        assertThat(api.get(admin, uri)).hasStatusOk().bodyJson().extractingPath("$.canConfigureEnrolments").isEqualTo(true);
        var teacher = api.get(api.login("docacc", "ClaveUser123"), uri);
        assertThat(teacher).hasStatusOk().bodyJson().extractingPath("$.canManageEnrolments").isEqualTo(true);
        assertThat(teacher).bodyJson().extractingPath("$.canConfigureEnrolments").isEqualTo(false);
        var student = api.get(api.login("estacc", "ClaveUser123"), uri);
        assertThat(student).hasStatusOk().bodyJson().extractingPath("$.canViewEnrolments").isEqualTo(false);
    }

    @Test
    void enrollingTwiceUpdatesInsteadOfDuplicating() {
        String id = user("repite");
        String first = enrol(id, "student");
        String second = enrol(id, "assistant");
        assertThat(second).isEqualTo(first);
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/participants")).hasStatusOk()
                .bodyJson().extractingPath("$.totalElements").isEqualTo(1);
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/participants?role=assistant")).hasStatusOk()
                .bodyJson().extractingPath("$.totalElements").isEqualTo(1);
    }

    @Test
    void teacherManagesEnrolmentsOfHisCourseButNotOthers() {
        String teacherId = user("profe");
        String studentId = user("estu");
        enrol(teacherId, "teacher");
        String profe = api.login("profe", "ClaveUser123");
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"OTRO\",\"fullName\":\"Otro\"}"), "$.id");

        assertThat(api.post(profe, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"student\"}".formatted(studentId))).hasStatus(201);
        assertThat(api.get(profe, "/api/tenant/courses/" + courseId + "/participants")).hasStatusOk()
                .bodyJson().extractingPath("$.totalElements").isEqualTo(2);
        assertThat(api.post(profe, "/api/tenant/courses/" + otherCourse + "/enrollments",
                "{\"userIds\":[\"%s\"]}".formatted(studentId))).hasStatus(403);
        // el docente no configura métodos (enrol:config es del administrador)
        assertThat(api.post(profe, "/api/tenant/courses/" + courseId + "/enrol-methods", "{\"type\":\"SELF\"}")).hasStatus(403);
        // buscar usuarios para matricular
        assertThat(api.get(profe, "/api/tenant/courses/" + courseId + "/enrollable-users?query=estu")).hasStatusOk()
                .bodyJson().extractingPath("$[0].enrolled").isEqualTo(true);
    }

    @Test
    void suspendedAndNotYetStartedEnrolmentsGiveNoAccess() {
        String id = user("pausa");
        String token = api.login("pausa", "ClaveUser123");
        String enrollmentId = enrol(id, "student");
        assertThat(inMyCourses(token)).isTrue();

        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrollmentId, "{\"suspended\":true}"))
                .hasStatusOk().bodyJson().extractingPath("$.effective").isEqualTo(false);
        assertThat(inMyCourses(token)).isFalse();
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrollmentId, "{\"suspended\":false}")).hasStatusOk();
        assertThat(inMyCourses(token)).isTrue();

        String future = Instant.now().plus(2, ChronoUnit.DAYS).toString();
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrollmentId, "{\"startsAt\":\"%s\"}".formatted(future)))
                .hasStatusOk().bodyJson().extractingPath("$.effective").isEqualTo(false);
        assertThat(inMyCourses(token)).isFalse();
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrollmentId,
                "{\"startsAt\":\"%s\",\"endsAt\":\"%s\"}".formatted(future, Instant.now().minus(1, ChronoUnit.DAYS)))).hasStatus(422);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrollmentId, "{\"clearStart\":true}"))
                .hasStatusOk().bodyJson().extractingPath("$.effective").isEqualTo(true);
    }

    @Test
    void expiredEnrolmentsLoseAccessWhenTheReconcilerRuns() throws Exception {
        String id = user("vence");
        String token = api.login("vence", "ClaveUser123");
        String soon = Instant.now().plusSeconds(2).toString();
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"endsAt\":\"%s\"}".formatted(id, soon))).hasStatus(201);
        assertThat(inMyCourses(token)).isTrue();
        Thread.sleep(2500);
        TenantContext.runAs(t.tenantId(), () -> jobs.reconcile(false));
        assertThat(inMyCourses(token)).isFalse();
        // sigue figurando como participante (vencida) hasta que alguien la extienda
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/participants")).hasStatusOk()
                .bodyJson().extractingPath("$.content[0].effective").isEqualTo(false);
    }

    @Test
    void expiredEnrolmentsOfUnenrolMethodsAreRemoved() throws Exception {
        String id = user("sale");
        String manual = methodId("MANUAL");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrol-methods/" + manual, "{\"expiryAction\":\"UNENROL\"}")).hasStatusOk();
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"endsAt\":\"%s\"}".formatted(id, Instant.now().plusSeconds(1)))).hasStatus(201);
        Thread.sleep(1500);
        TenantContext.runAs(t.tenantId(), () -> jobs.reconcile(false));
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/participants")).hasStatusOk()
                .bodyJson().extractingPath("$.totalElements").isEqualTo(0);
    }

    @Test
    void methodPeriodSetsTheEndDateOfNewEnrolments() {
        String id = user("periodo");
        String manual = methodId("MANUAL");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrol-methods/" + manual, "{\"periodSeconds\":86400}")).hasStatusOk();
        var r = api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments", "{\"userIds\":[\"%s\"]}".formatted(id));
        assertThat(r).hasStatus(201);
        Instant ends = Instant.parse(TenantApi.json(r, "$[0].endsAt"));
        assertThat(ends).isBetween(Instant.now().plus(23, ChronoUnit.HOURS), Instant.now().plus(25, ChronoUnit.HOURS));
    }

    @Test
    void selfEnrolmentHonoursKeyCapacityAndAvailabilityWindow() {
        user("alu1");
        user("alu2");
        user("alu3");
        String t1 = api.login("alu1", "ClaveUser123");
        String t2 = api.login("alu2", "ClaveUser123");
        String t3 = api.login("alu3", "ClaveUser123");
        String self = methodId("SELF");
        String base = "/api/tenant/courses/" + courseId + "/self-enrol";

        // deshabilitado por defecto
        assertThat(api.post(t1, base, "{}")).hasStatus(409);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrol-methods/" + self,
                "{\"enabled\":true,\"key\":\"abre-sesamo\",\"maxEnrolled\":2}")).hasStatusOk().bodyJson().extractingPath("$.hasKey").isEqualTo(true);

        assertThat(api.get(t1, base)).hasStatusOk().bodyJson().extractingPath("$[0].requiresKey").isEqualTo(true);
        assertThat(api.post(t1, base, "{}")).hasStatus(403);
        assertThat(api.post(t1, base, "{\"key\":\"mala\"}")).hasStatus(403);
        assertThat(inMyCourses(t1)).isFalse();

        assertThat(api.post(t1, base, "{\"key\":\"abre-sesamo\"}")).hasStatusOk().bodyJson().extractingPath("$.roleCode").isEqualTo("student");
        assertThat(inMyCourses(t1)).isTrue();
        assertThat(api.post(t1, base, "{\"key\":\"x\"}")).hasStatusOk();               // idempotente: ya matriculada
        assertThat(api.post(t2, base, "{\"key\":\"abre-sesamo\"}")).hasStatusOk();
        assertThat(api.post(t3, base, "{\"key\":\"abre-sesamo\"}")).hasStatus(409);     // cupo lleno

        // darse de baja
        assertThat(api.delete(t2, base)).hasStatus(204);
        assertThat(inMyCourses(t2)).isFalse();
        assertThat(api.post(t3, base, "{\"key\":\"abre-sesamo\"}")).hasStatusOk();

        // ventana de disponibilidad cerrada
        user("alu4");
        String t4 = api.login("alu4", "ClaveUser123");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrol-methods/" + self,
                "{\"maxEnrolled\":0,\"availableFrom\":\"%s\"}".formatted(Instant.now().plus(1, ChronoUnit.DAYS)))).hasStatusOk();
        assertThat(api.post(t4, base, "{\"key\":\"abre-sesamo\"}")).hasStatus(409);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrol-methods/" + self, "{\"clearAvailability\":true,\"key\":\"\"}")).hasStatusOk();
        assertThat(api.post(t4, base, "{}")).hasStatusOk();                              // sin clave ya
    }

    private String enableSelf(String body) {
        String self = methodId("SELF");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrol-methods/" + self, body)).hasStatusOk();
        return self;
    }

    /** Darse de baja no borra una suspensión: si no, volver a automatricularse la levantaría. */
    @Test
    void suspendedSelfEnrolmentCannotBeLiftedByLeavingAndRejoining() {
        user("castigo");
        String token = api.login("castigo", "ClaveUser123");
        enableSelf("{\"enabled\":true}");
        String base = "/api/tenant/courses/" + courseId + "/self-enrol";
        String enrollmentId = TenantApi.json(api.post(token, base, "{}"), "$.id");
        String row = "/api/tenant/courses/" + courseId + "/enrollments/" + enrollmentId;
        assertThat(api.patch(admin, row, "{\"suspended\":true}")).hasStatusOk();

        assertThat(api.delete(token, base)).hasStatus(403);
        assertThat(api.post(token, base, "{}")).hasStatus(409);
        assertThat(inMyCourses(token)).isFalse();
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/participants?status=SUSPENDED")).hasStatusOk()
                .bodyJson().extractingPath("$.content[0].enrollmentId").isEqualTo(enrollmentId);

        // levantada por quien gestiona el curso, la baja voluntaria vuelve a funcionar
        assertThat(api.patch(admin, row, "{\"suspended\":false}")).hasStatusOk();
        assertThat(api.delete(token, base)).hasStatus(204);
        assertThat(api.delete(token, base)).hasStatus(404);
        assertThat(api.post(token, base, "{}")).hasStatusOk();
    }

    @Test
    void suspensionUnderAnotherMethodBlocksSelfEnrolment() {
        String id = user("manualsus");
        String token = api.login("manualsus", "ClaveUser123");
        enableSelf("{\"enabled\":true}");
        String base = "/api/tenant/courses/" + courseId + "/self-enrol";
        String manualEnrolment = enrol(id, "student");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + manualEnrolment, "{\"suspended\":true}")).hasStatusOk();

        assertThat(api.post(token, base, "{}")).hasStatus(409);
        assertThat(inMyCourses(token)).isFalse();
        assertThat(api.delete(token, base)).hasStatus(404);                              // no hay matrícula de autoservicio que dejar
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + manualEnrolment, "{\"suspended\":false}")).hasStatusOk();
        assertThat(api.post(token, base, "{}")).hasStatusOk();
    }

    /** Una matrícula vencida de un método que suspende al vencer tampoco se borra; sí la de uno que desmatricula, y la vigente con fecha de fin. */
    @Test
    void expiredSelfEnrolmentIsOnlyRemovableWhenTheMethodUnenrolsOnExpiry() {
        user("caduca");
        String token = api.login("caduca", "ClaveUser123");
        String self = enableSelf("{\"enabled\":true}");
        String base = "/api/tenant/courses/" + courseId + "/self-enrol";
        String row = "/api/tenant/courses/" + courseId + "/enrollments/" + TenantApi.json(api.post(token, base, "{}"), "$.id");

        assertThat(api.patch(admin, row, "{\"endsAt\":\"%s\"}".formatted(Instant.now().minus(1, ChronoUnit.DAYS)))).hasStatusOk();
        assertThat(api.delete(token, base)).hasStatus(403);
        assertThat(api.post(token, base, "{}")).hasStatusOk().bodyJson().extractingPath("$.effective").isEqualTo(false);   // idempotente: sigue vencida

        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrol-methods/" + self, "{\"expiryAction\":\"UNENROL\"}")).hasStatusOk();
        assertThat(api.delete(token, base)).hasStatus(204);

        // vigente con fecha de fin: la baja voluntaria no se restringe
        row = "/api/tenant/courses/" + courseId + "/enrollments/" + TenantApi.json(api.post(token, base, "{}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrol-methods/" + self, "{\"expiryAction\":\"SUSPEND\"}")).hasStatusOk();
        assertThat(api.patch(admin, row, "{\"endsAt\":\"%s\"}".formatted(Instant.now().plus(1, ChronoUnit.DAYS)))).hasStatusOk();
        assertThat(api.delete(token, base)).hasStatus(204);
    }

    /** Sin methodId solo se comprueba la clave contra los primeros métodos (una KDF cada uno); con methodId se llega a cualquiera. */
    @Test
    void selfEnrolmentChecksTheKeyAgainstABoundedNumberOfMethods() {
        user("llave1");
        user("llave2");
        String t1 = api.login("llave1", "ClaveUser123");
        String t2 = api.login("llave2", "ClaveUser123");
        String base = "/api/tenant/courses/" + courseId + "/self-enrol";
        int cap = EnrollmentService.MAX_KEY_CHECKS_PER_REQUEST;
        String initial = enableSelf("{\"enabled\":true,\"key\":\"clave-0\"}");            // sort_order 10: queda detrás de los creados después
        for (int i = 1; i <= cap; i++) {
            assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrol-methods",
                    "{\"type\":\"SELF\",\"name\":\"M%d\",\"key\":\"clave-%d\"}".formatted(i, i))).hasStatus(201);
        }
        // el último (cap + 1) queda fuera del tope: su clave no vale sin indicar el método...
        assertThat(api.post(t1, base, "{\"key\":\"clave-0\"}")).hasStatus(403);
        assertThat(inMyCourses(t1)).isFalse();
        // ...pero sí indicándolo, y la del último dentro del tope vale sin indicarlo
        assertThat(api.post(t1, base, "{\"methodId\":\"%s\",\"key\":\"clave-0\"}".formatted(initial))).hasStatusOk();
        assertThat(api.post(t2, base, "{\"key\":\"clave-%d\"}".formatted(cap))).hasStatusOk();
        assertThat(inMyCourses(t1)).isTrue();
        assertThat(inMyCourses(t2)).isTrue();
    }

    @Test
    void selfEnrolmentIsNotAvailableForHiddenCourses() {
        user("curioso");
        String token = api.login("curioso", "ClaveUser123");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrol-methods/" + methodId("SELF"), "{\"enabled\":true}")).hasStatusOk();
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"visible\":false}")).hasStatusOk();
        assertThat(api.post(token, "/api/tenant/courses/" + courseId + "/self-enrol", "{}")).hasStatus(404);
    }

    @Test
    void cohortMethodSynchronisesMembership() {
        String u1 = user("coh1");
        String u2 = user("coh2");
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"Cohorte 2026\",\"idNumber\":\"C-2026\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(u1))).hasStatusOk()
                .bodyJson().extractingPath("$.added.length()").isEqualTo(1);

        var created = api.post(admin, "/api/tenant/courses/" + courseId + "/enrol-methods",
                "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"student\"}".formatted(cohort));
        assertThat(created).hasStatus(201);
        String cohortMethod = TenantApi.json(created, "$.id");
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/participants")).hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(1);
        String t1 = api.login("coh1", "ClaveUser123");
        assertThat(inMyCourses(t1)).isTrue();

        // alta posterior en la cohorte -> matrícula automática
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"logins\":[\"coh2\",\"nadie\"]}")).hasStatusOk()
                .bodyJson().extractingPath("$.unknownLogins[0]").isEqualTo("nadie");
        String t2 = api.login("coh2", "ClaveUser123");
        assertThat(inMyCourses(t2)).isTrue();

        // las matrículas por cohorte son «protegidas»
        String enrollmentId = TenantApi.json(api.get(admin, "/api/tenant/courses/" + courseId + "/participants?query=coh2"), "$.content[0].enrollmentId");
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrollmentId)).hasStatus(409);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + enrollmentId, "{\"roleCode\":\"teacher\"}")).hasStatus(409);

        // baja de la cohorte -> desmatrícula
        assertThat(api.delete(admin, "/api/tenant/cohorts/" + cohort + "/members/" + u2)).hasStatus(204);
        assertThat(inMyCourses(t2)).isFalse();
        assertThat(inMyCourses(t1)).isTrue();

        // borrar el método revoca a quienes entraron por él
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId + "/enrol-methods/" + cohortMethod)).hasStatus(204);
        assertThat(inMyCourses(t1)).isFalse();
    }

    @Test
    void removedActionSuspendKeepsTheRowAndDeletingTheCohortCleansEverything() {
        String u1 = user("sus1");
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"Temporal\"}"), "$.id");
        api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(u1));
        api.post(admin, "/api/tenant/courses/" + courseId + "/enrol-methods",
                "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"removedAction\":\"SUSPEND\"}".formatted(cohort));
        String token = api.login("sus1", "ClaveUser123");
        assertThat(inMyCourses(token)).isTrue();

        api.delete(admin, "/api/tenant/cohorts/" + cohort + "/members/" + u1);
        assertThat(inMyCourses(token)).isFalse();
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/participants?status=SUSPENDED")).hasStatusOk()
                .bodyJson().extractingPath("$.totalElements").isEqualTo(1);
        // volver a la cohorte reactiva
        api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(u1));
        assertThat(inMyCourses(token)).isTrue();

        assertThat(api.delete(admin, "/api/tenant/cohorts/" + cohort)).hasStatus(204);
        assertThat(inMyCourses(token)).isFalse();
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/enrol-methods")).hasStatusOk()
                .bodyJson().extractingPath("$.length()").isEqualTo(2);
    }

    @Test
    void userWithTwoEnrolmentsKeepsAccessUntilTheLastOneGoes() {
        String id = user("doble");
        String token = api.login("doble", "ClaveUser123");
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"Doble\"}"), "$.id");
        api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(id));
        api.post(admin, "/api/tenant/courses/" + courseId + "/enrol-methods", "{\"type\":\"COHORT\",\"cohortId\":\"%s\"}".formatted(cohort));
        String manualEnrolment = enrol(id, "student");
        assertThat(inMyCourses(token)).isTrue();

        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + manualEnrolment)).hasStatus(204);
        assertThat(inMyCourses(token)).isTrue();                                          // aún la tiene por la cohorte
        api.delete(admin, "/api/tenant/cohorts/" + cohort + "/members/" + id);
        assertThat(inMyCourses(token)).isFalse();
    }

    @Test
    void csvImportReportsPerRowAndSupportsDryRun() {
        user("csv1");
        user("csv2");
        String csv = "login,role,start,end\ncsv1,student,,\ncsv2,teacher,2026-01-01,2027-01-01\nfantasma,student,,\ncsv1,rolfalso,,\n";
        String uri = "/api/tenant/courses/" + courseId + "/enrollments/import";

        var dry = api.postCsv(admin, uri + "?dryRun=true", csv);
        assertThat(dry).hasStatusOk().bodyJson().extractingPath("$[0].outcome").isEqualTo("CREATED");
        assertThat(dry).bodyJson().extractingPath("$[2].outcome").isEqualTo("ERROR");
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/participants")).hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(0);

        var real = api.postCsv(admin, uri, csv);
        assertThat(real).hasStatusOk().bodyJson().extractingPath("$[1].outcome").isEqualTo("CREATED");
        assertThat(real).bodyJson().extractingPath("$[3].outcome").isEqualTo("ERROR");
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/participants")).hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(2);
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/participants?role=teacher")).hasStatusOk()
                .bodyJson().extractingPath("$.content[0].user.username").isEqualTo("csv2");
        // reimportar actualiza en lugar de duplicar
        assertThat(api.postCsv(admin, uri, "csv1;student;;\n")).hasStatusOk().bodyJson().extractingPath("$[0].outcome").isEqualTo("UPDATED");
    }

    @Test
    void importBodiesAreBoundedBeforeTheyAreParsed() {
        user("tope1");
        String uri = "/api/tenant/courses/" + courseId + "/enrollments/import?dryRun=true";
        String header = "tope1,student,,\n";

        // CSV: justo en el tope entra; un carácter más, 422; vacío, 400 (como con @RequestBody)
        String atLimit = header + "\n".repeat(2_000_000 - header.length());
        assertThat(api.postCsv(admin, uri, atLimit)).hasStatusOk().bodyJson().extractingPath("$[0].outcome").isEqualTo("CREATED");
        assertThat(api.postCsv(admin, uri, atLimit + "\n")).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(api.postCsv(admin, uri, "")).hasStatus(400);
        assertThat(mvc.post().uri(uri).header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType("text/plain;charset=ISO-8859-1").content("tope1;student;;\n# año\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1))
                .exchange()).hasStatusOk();

        // JSON: cuerpo de más de 5 MB, 422 antes de construir las filas; uno normal sigue funcionando y validándose
        String big = "{\"rows\":[{\"login\":\"tope1\"}]" + " ".repeat(5_000_000) + "}";
        assertThat(api.post(admin, uri, big)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(api.post(admin, uri, "{\"rows\":[{\"login\":\"tope1\",\"role\":\"student\"}]}")).hasStatusOk()
                .bodyJson().extractingPath("$[0].outcome").isEqualTo("CREATED");
        assertThat(api.post(admin, uri, "{\"rows\":[]}")).hasStatus(422).bodyJson().extractingPath("$.errors[0].field").isEqualTo("rows");
        assertThat(api.post(admin, uri, "")).hasStatus(400);
    }

    @Test
    void theBodySizeCheckComesBeforeThePermissionCheck() {
        user("sinpermiso");
        String token = api.login("sinpermiso", "ClaveUser123");
        String uri = "/api/tenant/courses/" + courseId + "/enrollments/import";

        assertThat(api.postCsv(token, uri, "x".repeat(2_000_001))).hasStatus(422);
        assertThat(api.postCsv(token, uri, "sinpermiso,student,,\n").getResponse().getStatus()).isIn(403, 404);
    }

    @Test
    void apiDocsStillListEveryImportBodyFormat() {
        var docs = mvc.get().uri("/v3/api-docs").header("Host", "aulasvirtuales.cloud").exchange();
        String content = "$.paths['/api/tenant/courses/{courseId}/enrollments/import'].post.requestBody.content";

        assertThat(docs).hasStatusOk().bodyJson().extractingPath(content + "['text/csv'].schema.type").isEqualTo("string");
        assertThat(docs).bodyJson().extractingPath(content + "['text/plain'].schema.type").isEqualTo("string");
        assertThat(docs).bodyJson().extractingPath(content + "['application/json'].schema").isNotNull();
        assertThat(docs).bodyJson().extractingPath("$.paths['/api/tenant/courses/{courseId}/enrollments/import'].post.requestBody.required").isEqualTo(true);
    }

    @Test
    void deletingTheCourseRemovesEnrolmentsAndAccess() {
        String id = user("cae");
        String token = api.login("cae", "ClaveUser123");
        enrol(id, "student");
        assertThat(inMyCourses(token)).isTrue();
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId)).hasStatus(204);
        assertThat(api.get(token, "/api/tenant/me/courses")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(0);
        assertThat(api.get(admin, "/api/tenant/courses/" + courseId + "/participants")).hasStatus(404);
    }

    @Test
    void enrolmentsAreIsolatedBetweenTenants() {
        String id = user("local");
        enrol(id, "student");
        TestFixtures.ProvisionedTenant other = fixtures.provision("enr-o");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, "/api/tenant/courses/" + courseId + "/participants")).hasStatus(404);
        assertThat(otherApi.post(otherAdmin, "/api/tenant/courses/" + courseId + "/enrollments", "{\"userIds\":[\"%s\"]}".formatted(id))).hasStatus(404);
    }

    @Test
    void invalidRolesAndUnknownUsersAreRejected() {
        String id = user("raro");
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"admin\"}".formatted(id))).hasStatus(422);        // admin no es un rol de curso
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"]}".formatted(java.util.UUID.randomUUID()))).hasStatus(404);
        assertThat(api.get(admin, "/api/tenant/course-roles")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(3);
    }

    @Test
    void enrolledUserIdsReturnsOnlyEffectiveEnrolments() {
        String vigente = user("vigente");
        String suspendida = user("suspendida");
        String vencida = user("vencida");
        enrol(vigente, "student");
        String suspendedEnrollment = enrol(suspendida, "student");
        String expiredEnrollment = enrol(vencida, "student");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + suspendedEnrollment, "{\"suspended\":true}")).hasStatusOk();
        String past = Instant.now().minus(1, ChronoUnit.DAYS).toString();
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + expiredEnrollment, "{\"endsAt\":\"%s\"}".formatted(past)))
                .hasStatusOk().bodyJson().extractingPath("$.effective").isEqualTo(false);

        var ids = TenantContext.runAs(t.tenantId(), () -> enrollmentsApi.enrolledUserIds(java.util.UUID.fromString(courseId)));
        assertThat(ids).containsExactly(java.util.UUID.fromString(vigente));
    }

    /**
     * Comprobar la clave es un Argon2, caro a propósito: se calcula sin transacción abierta, para que un aula que se matricula a la
     * vez no retenga las conexiones del pool mientras dura (ni mientras espera turno para calcularlo).
     */
    @Test
    void theEnrolmentKeyIsCheckedWithNoConnectionHeld() {
        user("aluk");
        String token = api.login("aluk", "ClaveUser123");
        String base = "/api/tenant/courses/" + courseId + "/self-enrol";
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrol-methods/" + methodId("SELF"),
                "{\"enabled\":true,\"key\":\"abre-sesamo\"}")).hasStatusOk();

        try (HashProbe probe = HashProbe.install(context)) {
            assertThat(api.post(token, base, "{\"key\":\"mala\"}")).hasStatus(403);
            assertThat(api.post(token, base, "{\"key\":\"abre-sesamo\"}")).hasStatusOk();
            assertThat(probe.withConnection()).containsExactly(false, false);
        }
        assertThat(inMyCourses(token)).isTrue();
    }
}
