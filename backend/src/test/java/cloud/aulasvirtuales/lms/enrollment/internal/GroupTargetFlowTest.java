package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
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

/** Paralelo de destino de los métodos de matrícula de cohorte y de auto-matrícula. */
class GroupTargetFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired EnrollmentJobs jobs;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String courseId;

    @BeforeEach
    void seed() {
        t = fixtures.provision("gtf");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT101\",\"fullName\":\"Curso MAT101\"}"), "$.id");
    }

    private String course() { return "/api/tenant/courses/" + courseId; }
    private String groups() { return course() + "/groups"; }
    private String methods() { return course() + "/enrol-methods"; }

    private String createGroup(String name) {
        var r = api.post(admin, groups(), "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String cohortWith(String name, String... userIds) {
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"%s\",\"idNumber\":\"%s\"}".formatted(name, name)), "$.id");
        if (userIds.length > 0) {
            assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"" + String.join("\",\"", userIds) + "\"]}")).hasStatusOk();
        }
        return cohort;
    }

    /** Crea un método de cohorte con el cuerpo extra dado (por ejemplo {@code "groupId":"..."}). */
    private String cohortMethod(String cohort, String extra) {
        var r = api.post(admin, methods(), "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"student\"%s}".formatted(cohort, extra.isEmpty() ? "" : "," + extra));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private static String target(String group) { return "\"groupId\":\"" + group + "\""; }

    private String manualMethod() {
        net.minidev.json.JSONArray ids = TenantApi.json(api.get(admin, methods()), "$[?(@.type=='MANUAL')].id");
        return (String) ids.get(0);
    }

    private String selfMethod() {
        net.minidev.json.JSONArray ids = TenantApi.json(api.get(admin, methods()), "$[?(@.type=='SELF')].id");
        return (String) ids.get(0);
    }

    private String enrolManual(String userId, String role) {
        var r = api.post(admin, course() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$[0].id");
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

    /** Pertenencias de la persona al paralelo con ese origen. */
    private long in(String group, String userId, String source) {
        return rows("group_id = ?::uuid AND user_id = ?::uuid AND source_type = ?", group, userId, source);
    }

    private long inAnyGroup(String userId) { return rows("user_id = ?::uuid", userId); }

    private int enrolments(String userId) {
        int[] n = new int[1];
        sql(jdbc -> n[0] = jdbc.queryForObject("SELECT count(*) FROM enrollment WHERE user_id = ?::uuid", Integer.class, userId));
        return n[0];
    }

    private void members(String group, String... expectedUserIds) {
        assertThat(rows("group_id = ?::uuid", group)).isEqualTo(expectedUserIds.length);
        for (String u : expectedUserIds) assertThat(in(group, u, "ENROL")).isEqualTo(1);
    }

    @Test
    void aCohortMethodWithATargetPutsItsMembersInThatGroup() {
        String u1 = api.createUser(admin, "uno");
        String u2 = api.createUser(admin, "dos");
        String a = createGroup("A");
        String method = cohortMethod(cohortWith("C1", u1, u2), target(a));

        members(a, u1, u2);
        assertThat(api.get(admin, methods())).bodyJson().extractingPath("$[?(@.id=='%s')].groupId".formatted(method)).asList().containsExactly(a);
        sql(jdbc -> assertThat(jdbc.queryForObject("SELECT count(*) FROM course_group_member WHERE source_id = ?::uuid", Long.class, method)).isEqualTo(2));
    }

    @Test
    void joiningAndLeavingTheCohortJoinsAndLeavesTheGroup() {
        String u1 = api.createUser(admin, "uno");
        String a = createGroup("A");
        String cohort = cohortWith("C1");
        cohortMethod(cohort, target(a));
        assertThat(rows("group_id = ?::uuid", a)).isZero();

        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(u1))).hasStatusOk();
        members(a, u1);

        assertThat(api.delete(admin, "/api/tenant/cohorts/" + cohort + "/members/" + u1)).hasStatus(204);
        assertThat(enrolments(u1)).isZero();
        assertThat(inAnyGroup(u1)).isZero();
    }

    @Test
    void leavingTheCohortWithAnotherEnrolmentLeavesNoGroup() {
        String u1 = api.createUser(admin, "uno");
        enrolManual(u1, "student");
        String a = createGroup("A");
        String cohort = cohortWith("C1", u1);
        cohortMethod(cohort, target(a));
        members(a, u1);

        assertThat(api.delete(admin, "/api/tenant/cohorts/" + cohort + "/members/" + u1)).hasStatus(204);
        assertThat(enrolments(u1)).isEqualTo(1);          // sigue en el curso por la matrícula manual
        assertThat(inAnyGroup(u1)).isZero();              // pero ninguna matrícula suya apunta ya a un paralelo
    }

    @Test
    void selfEnrolmentWithATargetLandsInTheGroup() {
        String u1 = api.createUser(admin, "uno");
        String token = api.login("uno", "ClaveUser123");
        String a = createGroup("A");
        assertThat(api.patch(admin, methods() + "/" + selfMethod(), "{\"enabled\":true,%s}".formatted(target(a)))).hasStatusOk();

        assertThat(api.post(token, course() + "/self-enrol", "{}")).hasStatusOk();
        members(a, u1);

        assertThat(api.delete(token, course() + "/self-enrol")).hasStatus(204);
        assertThat(inAnyGroup(u1)).isZero();
    }

    @Test
    void changingTheTargetMovesEveryone() {
        String u1 = api.createUser(admin, "uno");
        String u2 = api.createUser(admin, "dos");
        String a = createGroup("A");
        String b = createGroup("B");
        String method = cohortMethod(cohortWith("C1", u1, u2), target(a));
        members(a, u1, u2);

        assertThat(api.patch(admin, methods() + "/" + method, "{%s}".formatted(target(b)))).hasStatusOk()
                .bodyJson().extractingPath("$.groupId").isEqualTo(b);
        members(b, u1, u2);
        assertThat(rows("group_id = ?::uuid", a)).isZero();

        assertThat(api.patch(admin, methods() + "/" + method, "{\"clearGroup\":true}")).hasStatusOk()
                .bodyJson().extractingPath("$.groupId").isNull();
        assertThat(rows("course_id = ?::uuid", courseId)).isZero();
        assertThat(enrolments(u1)).isEqualTo(1);
    }

    @Test
    void clearingTheTargetLetsTheNextMethodWithATargetApply() {
        String u1 = api.createUser(admin, "uno");
        String a = createGroup("A");
        String b = createGroup("B");
        String first = cohortMethod(cohortWith("C1", u1), target(a));
        cohortMethod(cohortWith("C2", u1), target(b));
        members(a, u1);

        assertThat(api.patch(admin, methods() + "/" + first, "{\"clearGroup\":true}")).hasStatusOk();
        members(b, u1);
    }

    @Test
    void withTwoMethodsTheLowerSortOrderWins() {
        String u1 = api.createUser(admin, "uno");
        String a = createGroup("A");
        String b = createGroup("B");
        String c1 = cohortWith("C1", u1);
        String c2 = cohortWith("C2", u1);
        cohortMethod(c1, target(a));
        String second = cohortMethod(c2, target(b));
        members(a, u1);                                   // empate de sort_order: gana el más antiguo

        sql(jdbc -> jdbc.update("UPDATE enrol_method SET sort_order = -1 WHERE id = ?::uuid", second));
        TenantContext.runAs(t.tenantId(), () -> jobs.reconcile(true));
        members(b, u1);                                   // el de menor sort_order manda
        assertThat(in(b, u1, "ENROL")).isEqualTo(1);
        sql(jdbc -> assertThat(jdbc.queryForObject("SELECT source_id::text FROM course_group_member WHERE user_id = ?::uuid", String.class, u1)).isEqualTo(second));
    }

    @Test
    void deletingTheWinningMethodHandsTheMembershipToTheNextOne() {
        String u1 = api.createUser(admin, "uno");
        String a = createGroup("A");
        String b = createGroup("B");
        String first = cohortMethod(cohortWith("C1", u1), target(a));
        cohortMethod(cohortWith("C2", u1), target(b));
        members(a, u1);

        assertThat(api.delete(admin, methods() + "/" + first)).hasStatus(204);
        members(b, u1);
    }

    @Test
    void aMethodTargetReplacesAManualMembershipOfAStudent() {
        String u1 = api.createUser(admin, "uno");
        enrolManual(u1, "student");
        String a = createGroup("A");
        String b = createGroup("B");
        assertThat(api.post(admin, groups() + "/" + b + "/members", "{\"userIds\":[\"%s\"]}".formatted(u1))).hasStatusOk();
        assertThat(in(b, u1, "MANUAL")).isEqualTo(1);

        cohortMethod(cohortWith("C1", u1), target(a));
        members(a, u1);
        assertThat(in(b, u1, "MANUAL")).isZero();
    }

    @Test
    void aTeacherKeepsHerManualGroupsAndAddsTheTargetOne() {
        String profe = api.createUser(admin, "profe");
        enrolManual(profe, "teacher");
        String a = createGroup("A");
        String b = createGroup("B");
        assertThat(api.post(admin, groups() + "/" + b + "/members", "{\"userIds\":[\"%s\"]}".formatted(profe))).hasStatusOk();

        var created = api.post(admin, methods(), "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"teacher\",%s}".formatted(cohortWith("C1", profe), target(a)));
        assertThat(created).hasStatus(201);
        assertThat(in(a, profe, "ENROL")).isEqualTo(1);
        assertThat(in(b, profe, "MANUAL")).isEqualTo(1);
    }

    @Test
    void anEnrolSourcedMembershipCannotBeEditedByHand() {
        String u1 = api.createUser(admin, "uno");
        String a = createGroup("A");
        String b = createGroup("B");
        cohortMethod(cohortWith("C1", u1), target(a));

        assertThat(api.post(admin, groups() + "/" + b + "/members", "{\"userIds\":[\"%s\"]}".formatted(u1))).hasStatusOk()
                .bodyJson().extractingPath("$[0].outcome").isEqualTo("PROTECTED");
        assertThat(api.delete(admin, groups() + "/" + a + "/members/" + u1)).hasStatus(409);
        members(a, u1);
    }

    @Test
    void theTargetMustBeAGroupOfTheSameCourseAndOfAnAllowedType() {
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FIS101\",\"fullName\":\"Curso FIS101\"}"), "$.id");
        String foreign = TenantApi.json(api.post(admin, "/api/tenant/courses/" + otherCourse + "/groups", "{\"name\":\"X\"}"), "$.id");
        String own = createGroup("A");
        String cohort = cohortWith("C1");

        // paralelo de otro curso, al crear y al editar
        assertThat(api.post(admin, methods(), "{\"type\":\"COHORT\",\"cohortId\":\"%s\",%s}".formatted(cohort, target(foreign)))).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(api.patch(admin, methods() + "/" + selfMethod(), "{%s}".formatted(target(foreign)))).hasStatus(422);
        // el método manual no admite destino
        assertThat(api.patch(admin, methods() + "/" + manualMethod(), "{%s}".formatted(target(own)))).hasStatus(422);
        // nada quedó guardado
        assertThat(api.get(admin, methods())).bodyJson().extractingPath("$[?(@.groupId != null)]").asList().isEmpty();
        assertThat(api.get(admin, methods())).bodyJson().extractingPath("$.length()").isEqualTo(2);
    }

    @Test
    void deletingTheGroupLeavesTheMethodWithoutTarget() {
        String u1 = api.createUser(admin, "uno");
        String a = createGroup("A");
        String method = cohortMethod(cohortWith("C1", u1), target(a));

        assertThat(api.delete(admin, groups() + "/" + a)).hasStatus(204);
        assertThat(api.get(admin, methods())).bodyJson().extractingPath("$[?(@.id=='%s')].groupId".formatted(method)).asList().containsExactly((Object) null);
        assertThat(enrolments(u1)).isEqualTo(1);
        assertThat(inAnyGroup(u1)).isZero();
    }

    @Test
    void thePeriodicReconciliationRepairsADriftedMembership() {
        String u1 = api.createUser(admin, "uno");
        String a = createGroup("A");
        cohortMethod(cohortWith("C1", u1), target(a));
        members(a, u1);

        sql(jdbc -> jdbc.update("DELETE FROM course_group_member WHERE user_id = ?::uuid", u1));
        assertThat(inAnyGroup(u1)).isZero();

        TenantContext.runAs(t.tenantId(), () -> jobs.reconcile(true));
        members(a, u1);
    }

    @Test
    void thePeriodicReconciliationDoesNotWalkCoursesWithoutAnyTarget() {
        String u1 = api.createUser(admin, "uno");
        String a = createGroup("A");
        String method = cohortMethod(cohortWith("C1", u1), target(a));
        sql(jdbc -> jdbc.update("UPDATE enrol_method SET group_id = NULL WHERE id = ?::uuid", method));
        assertThat(inAnyGroup(u1)).isEqualTo(1);

        // sin ningún método con destino la reparación no recorre el curso: el resto queda como estaba
        TenantContext.runAs(t.tenantId(), () -> jobs.reconcile(true));
        assertThat(inAnyGroup(u1)).isEqualTo(1);
    }

    @Test
    void aSuspendedEnrolmentKeepsItsTargetGroup() {
        String u1 = api.createUser(admin, "uno");
        String a = createGroup("A");
        cohortMethod(cohortWith("C1", u1), target(a));
        String enrolment = TenantApi.json(api.get(admin, course() + "/participants"), "$.content[0].enrollmentId");

        assertThat(api.patch(admin, course() + "/enrollments/" + enrolment, "{\"suspended\":true}")).hasStatusOk();
        members(a, u1);
    }

    @Test
    void aTeacherTurnedStudentCollapsesToTheTargetGroupOnly() {
        String u1 = api.createUser(admin, "uno");
        String a = createGroup("A");
        String b = createGroup("B");
        String enrolment = enrolManual(u1, "teacher");
        assertThat(api.post(admin, groups() + "/" + b + "/members", "{\"userIds\":[\"%s\"]}".formatted(u1))).hasStatusOk();
        cohortMethod(cohortWith("C1", u1), target(a));
        assertThat(in(a, u1, "ENROL")).isEqualTo(1);
        assertThat(in(b, u1, "MANUAL")).isEqualTo(1);

        // la matrícula manual deja de ser docente, y la de cohorte es de estudiante: ya es estudiante y sobra la pertenencia manual
        assertThat(api.patch(admin, course() + "/enrollments/" + enrolment, "{\"roleCode\":\"student\"}")).hasStatusOk();
        members(a, u1);
    }

    @Test
    void deletingTheWinningTargetGroupHandsTheStudentToTheOtherMethodAtOnce() {
        String u1 = api.createUser(admin, "uno");
        String g1 = createGroup("G1");
        String g2 = createGroup("G2");
        cohortMethod(cohortWith("C1", u1), target(g1));
        String second = cohortMethod(cohortWith("C2", u1), target(g2));
        members(g1, u1);

        assertThat(api.delete(admin, groups() + "/" + g1)).hasStatus(204);

        members(g2, u1);
        sql(jdbc -> assertThat(jdbc.queryForObject("SELECT source_id::text FROM course_group_member WHERE user_id = ?::uuid", String.class, u1)).isEqualTo(second));
    }

    @Test
    void groupIdTogetherWithClearGroupClearsTheTarget() {
        String u1 = api.createUser(admin, "uno");
        String a = createGroup("A");
        String b = createGroup("B");
        String method = cohortMethod(cohortWith("C1", u1), target(a));

        assertThat(api.patch(admin, methods() + "/" + method, "{%s,\"clearGroup\":true}".formatted(target(b)))).hasStatusOk()
                .bodyJson().extractingPath("$.groupId").isNull();
        assertThat(rows("course_id = ?::uuid", courseId)).isZero();
    }

    @Test
    void deletingTheMethodThatReplacedAManualMembershipLeavesTheStudentWithoutGroup() {
        String u1 = api.createUser(admin, "uno");
        enrolManual(u1, "student");
        String a = createGroup("A");
        String b = createGroup("B");
        assertThat(api.post(admin, groups() + "/" + b + "/members", "{\"userIds\":[\"%s\"]}".formatted(u1))).hasStatusOk();
        String method = cohortMethod(cohortWith("C1", u1), target(a));
        members(a, u1);

        assertThat(api.delete(admin, methods() + "/" + method)).hasStatus(204);
        assertThat(inAnyGroup(u1)).isZero();
        assertThat(enrolments(u1)).isEqualTo(1);
    }

    @Test
    void leavingACohortWhoseMethodSuspendsKeepsThePersonInTheGroup() {
        String u1 = api.createUser(admin, "uno");
        String a = createGroup("A");
        String cohort = cohortWith("C1", u1);
        cohortMethod(cohort, target(a) + ",\"removedAction\":\"SUSPEND\"");
        members(a, u1);

        assertThat(api.delete(admin, "/api/tenant/cohorts/" + cohort + "/members/" + u1)).hasStatus(204);
        assertThat(enrolments(u1)).isEqualTo(1);
        members(a, u1);
    }
}
