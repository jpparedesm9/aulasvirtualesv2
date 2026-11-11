package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Un curso de un periodo cerrado es una foto fija también para las tareas automáticas: ni el repaso de matrículas, ni la sincronización
 * de cohortes, ni la de membresías, ni la reparación de paralelos de destino lo tocan. Al reabrir, el siguiente repaso aplica lo pendiente.
 */
class ReadOnlyCourseJobsTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired EnrollmentJobs jobs;
    @Autowired MembershipEnrollmentSync membershipSync;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin, closed, open, period;

    @BeforeEach
    void seed() {
        t = fixtures.provision("rcj");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        closed = createCourse("CERRADO");
        open = createCourse("ABIERTO");
        period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Periodo 2026\"}"), "$.id");
        assertThat(api.patch(admin, course(closed), "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
    }

    // ================================================================== ayudas

    private String createCourse(String shortName) {
        var r = api.post(admin, "/api/tenant/courses", "{\"shortName\":\"%s\",\"fullName\":\"Curso %s\",\"visible\":true}".formatted(shortName, shortName));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private static String course(String id) { return "/api/tenant/courses/" + id; }

    private void close() { status("CLOSED"); }
    private void reopen() { status("ACTIVE"); }
    private void status(String s) {
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"%s\"}".formatted(s))).hasStatusOk();
    }

    private void reconcile() { TenantContext.runAs(t.tenantId(), () -> jobs.reconcile(true)); }

    private String createGroup(String courseId, String name) {
        var r = api.post(admin, course(courseId) + "/groups", "{\"name\":\"%s\"}".formatted(name));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String cohortWith(String name, String... userIds) {
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"%s\",\"idNumber\":\"%s\"}".formatted(name, name)), "$.id");
        if (userIds.length > 0) addToCohort(cohort, userIds);
        return cohort;
    }

    private void addToCohort(String cohort, String... userIds) {
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"" + String.join("\",\"", userIds) + "\"]}")).hasStatusOk();
    }

    private void cohortMethod(String courseId, String cohort, String groupId) {
        String target = groupId == null ? "" : ",\"groupId\":\"%s\"".formatted(groupId);
        assertThat(api.post(admin, course(courseId) + "/enrol-methods",
                "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"student\"%s}".formatted(cohort, target))).hasStatus(201);
    }

    private String methodId(String courseId, String type) {
        net.minidev.json.JSONArray ids = TenantApi.json(api.get(admin, course(courseId) + "/enrol-methods"), "$[?(@.type=='" + type + "')].id");
        return (String) ids.get(0);
    }

    private void sql(Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new DataSourceTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            work.accept(jdbc);
        });
    }

    private <T> T query(Function<JdbcTemplate, T> work) {
        Object[] out = new Object[1];
        sql(jdbc -> out[0] = work.apply(jdbc));
        @SuppressWarnings("unchecked") T result = (T) out[0];
        return result;
    }

    private int enrolments(String courseId, String userId) {
        return query(jdbc -> jdbc.queryForObject("SELECT count(*) FROM enrollment WHERE course_id = ?::uuid AND user_id = ?::uuid",
                Integer.class, courseId, userId));
    }

    private boolean effective(String courseId, String userId) {
        return query(jdbc -> jdbc.queryForObject("SELECT bool_and(effective) FROM enrollment WHERE course_id = ?::uuid AND user_id = ?::uuid",
                Boolean.class, courseId, userId));
    }

    private long inGroup(String groupId, String userId) {
        return query(jdbc -> jdbc.queryForObject("SELECT count(*) FROM course_group_member WHERE group_id = ?::uuid AND user_id = ?::uuid",
                Long.class, groupId, userId));
    }

    private long inAnyGroupOf(String courseId, String userId) {
        return query(jdbc -> jdbc.queryForObject("SELECT count(*) FROM course_group_member WHERE course_id = ?::uuid AND user_id = ?::uuid",
                Long.class, courseId, userId));
    }

    /**
     * Lo que las tareas automáticas tendrían pendiente en {@code courseId}: «sale» deja la cohorte, «entra» se une a ella (la cohorte
     * también matricula en el curso abierto) y la matrícula manual de «vence» (método que da de baja al vencer) caduca.
     */
    private record Scenario(String cohort, String group, String leaves, String joins, String expires) { }

    private Scenario scenario(String courseId) {
        String leaves = api.createUser(admin, "sale");
        String joins = api.createUser(admin, "entra");
        String expires = api.createUser(admin, "vence");
        String group = createGroup(courseId, "A");
        String cohort = cohortWith("C1", leaves);
        cohortMethod(courseId, cohort, group);
        cohortMethod(open, cohort, null);
        assertThat(api.patch(admin, course(courseId) + "/enrol-methods/" + methodId(courseId, "MANUAL"), "{\"expiryAction\":\"UNENROL\"}")).hasStatusOk();
        assertThat(api.post(admin, course(courseId) + "/enrollments", "{\"userIds\":[\"%s\"],\"endsAt\":\"%s\"}"
                .formatted(expires, Instant.now().plus(1, ChronoUnit.DAYS)))).hasStatus(201);
        assertThat(enrolments(courseId, leaves)).isOne();
        assertThat(inGroup(group, leaves)).isOne();
        assertThat(effective(courseId, expires)).isTrue();
        return new Scenario(cohort, group, leaves, joins, expires);
    }

    /** Ocurre lo que deja trabajo pendiente: salir de la cohorte y entrar (síncrono) y el vencimiento (lo recoge el repaso). */
    private void happen(Scenario s, String courseId) {
        assertThat(api.delete(admin, "/api/tenant/cohorts/" + s.cohort() + "/members/" + s.leaves())).hasStatus(204);
        addToCohort(s.cohort(), s.joins());
        sql(jdbc -> jdbc.update("UPDATE enrollment SET ends_at = now() - interval '1 hour' WHERE course_id = ?::uuid AND user_id = ?::uuid",
                courseId, s.expires()));
    }

    // ================================================================== cohortes

    @Test
    void whoLeavesTheCohortStaysInTheClosedCourse() {
        Scenario s = scenario(closed);
        close();
        happen(s, closed);
        assertThat(enrolments(closed, s.leaves())).isOne();
        assertThat(inGroup(s.group(), s.leaves())).isOne();
        reconcile();
        assertThat(enrolments(closed, s.leaves())).as("la sincronización de cohortes tampoco la da de baja").isOne();
        assertThat(effective(closed, s.leaves())).isTrue();
        assertThat(inGroup(s.group(), s.leaves())).isOne();
        assertThat(enrolments(open, s.leaves())).as("en el curso abierto sí sale").isZero();
    }

    @Test
    void whoJoinsTheCohortIsNotEnrolledInTheClosedCourse() {
        Scenario s = scenario(closed);
        close();
        happen(s, closed);
        assertThat(enrolments(closed, s.joins())).isZero();
        assertThat(inAnyGroupOf(closed, s.joins())).isZero();
        assertThat(enrolments(open, s.joins())).isOne();
        reconcile();
        assertThat(enrolments(closed, s.joins())).as("la sincronización de cohortes tampoco la matricula").isZero();
        assertThat(inAnyGroupOf(closed, s.joins())).isZero();
        assertThat(enrolments(open, s.joins())).isOne();
    }

    // ================================================================== repaso de matrículas

    @Test
    void anExpiredEnrolmentIsNotRemovedWhileClosed() {
        Scenario s = scenario(closed);
        close();
        happen(s, closed);
        reconcile();
        assertThat(enrolments(closed, s.expires())).isOne();
        assertThat(effective(closed, s.expires())).as("el repaso no cambia effective").isTrue();
    }

    @Test
    void reopeningAppliesWhatWasPending() {
        Scenario s = scenario(closed);
        close();
        happen(s, closed);
        reconcile();
        reopen();
        reconcile();
        assertThat(enrolments(closed, s.leaves())).isZero();
        assertThat(inAnyGroupOf(closed, s.leaves())).isZero();
        assertThat(enrolments(closed, s.joins())).isOne();
        assertThat(effective(closed, s.joins())).isTrue();
        assertThat(inGroup(s.group(), s.joins())).isOne();
        assertThat(enrolments(closed, s.expires())).isZero();
    }

    @Test
    void closedCoursesDoNotStarveTheBatch() {
        String manualClosed = methodId(closed, "MANUAL");
        String manualOpen = methodId(open, "MANUAL");
        close();
        // 201 matrículas activas de un método habilitado pero aún sin rol (effective = false): pendientes del repaso. Sus ids empiezan
        // por 00000000 y la del curso abierto por ffffffff: con ORDER BY id, la del abierto queda detrás de una tanda entera del cerrado.
        sql(jdbc -> {
            jdbc.update("""
                    INSERT INTO app_user (id, tenant_id, username, email, status, display_name)
                    SELECT gen_random_uuid(), ?::uuid, 'lote' || n, 'lote' || n || '@lote.test', 'ACTIVE', 'Lote ' || n
                      FROM generate_series(1, 202) n""", t.tenantId().toString());
            jdbc.update("""
                    INSERT INTO enrollment (id, tenant_id, method_id, course_id, user_id, role_code, status, effective)
                    SELECT ('00000000' || substr(gen_random_uuid()::text, 9))::uuid, ?::uuid, ?::uuid, ?::uuid, u.id, 'student', 'ACTIVE', false
                      FROM app_user u WHERE u.username LIKE 'lote%' AND u.username <> 'lote202'""",
                    t.tenantId().toString(), manualClosed, closed);
            jdbc.update("""
                    INSERT INTO enrollment (id, tenant_id, method_id, course_id, user_id, role_code, status, effective)
                    SELECT ('ffffffff' || substr(gen_random_uuid()::text, 9))::uuid, ?::uuid, ?::uuid, ?::uuid, u.id, 'student', 'ACTIVE', false
                      FROM app_user u WHERE u.username = 'lote202'""",
                    t.tenantId().toString(), manualOpen, open);
        });
        assertThat(this.<Integer>query(jdbc -> jdbc.queryForObject(
                "SELECT count(*) FROM enrollment WHERE course_id = ?::uuid AND NOT effective", Integer.class, closed))).isEqualTo(201);

        TenantContext.runAs(t.tenantId(), () -> jobs.reconcile(false));   // solo el repaso de matrículas, una pasada

        assertThat(this.<Boolean>query(jdbc -> jdbc.queryForObject(
                "SELECT effective FROM enrollment WHERE course_id = ?::uuid", Boolean.class, open))).as("la del curso abierto se procesa").isTrue();
        assertThat(this.<Integer>query(jdbc -> jdbc.queryForObject(
                "SELECT count(*) FROM enrollment WHERE course_id = ?::uuid AND NOT effective", Integer.class, closed)))
                .as("las del curso cerrado quedan como estaban").isEqualTo(201);
    }

    // ================================================================== paralelos de destino

    @Test
    void theTargetGroupRepairSkipsTheClosedCourse() {
        String u = api.createUser(admin, "uno");
        String group = createGroup(closed, "A");
        cohortMethod(closed, cohortWith("C1", u), group);
        assertThat(inGroup(group, u)).isOne();
        close();
        sql(jdbc -> jdbc.update("DELETE FROM course_group_member WHERE user_id = ?::uuid", u));
        reconcile();
        assertThat(inAnyGroupOf(closed, u)).as("la reparación de paralelos no escribe en el curso cerrado").isZero();
        reopen();
        reconcile();
        assertThat(inGroup(group, u)).isOne();
    }

    // ================================================================== membresía

    private void member(String userId) {
        sql(jdbc -> jdbc.update("""
                INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source, current_period_start)
                VALUES (gen_random_uuid(), ?::uuid, ?::uuid, 0, 'ACTIVE', 'FREE', now())""", t.tenantId().toString(), userId));
    }

    private void formerMember(String userId) {
        sql(jdbc -> jdbc.update("UPDATE member_subscription SET status = 'EXPIRED' WHERE user_id = ?::uuid", userId));
    }

    /** Estados de las matrículas MEMBERSHIP de la persona en el curso. */
    private List<String> membershipEnrolments(String courseId, String userId) {
        return query(jdbc -> jdbc.queryForList("""
                SELECT e.status FROM enrollment e JOIN enrol_method m ON m.id = e.method_id
                 WHERE m.type = 'MEMBERSHIP' AND e.course_id = ?::uuid AND e.user_id = ?::uuid""", String.class, courseId, userId));
    }

    private void membershipChanged(String userId) {
        TenantContext.runAs(t.tenantId(), () -> membershipSync.syncMember(t.tenantId(), UUID.fromString(userId)));
    }

    @Test
    void membershipSyncSkipsClosedCourses() {
        String before = api.createUser(admin, "socio1");
        member(before);
        reconcile();
        assertThat(membershipEnrolments(closed, before)).containsExactly("ACTIVE");
        assertThat(membershipEnrolments(open, before)).containsExactly("ACTIVE");
        close();

        String after = api.createUser(admin, "socio2");
        member(after);
        membershipChanged(after);
        formerMember(before);
        membershipChanged(before);
        assertThat(membershipEnrolments(closed, after)).as("el alta no entra en el curso cerrado").isEmpty();
        assertThat(membershipEnrolments(open, after)).containsExactly("ACTIVE");
        assertThat(membershipEnrolments(closed, before)).as("la baja no suspende en el curso cerrado").containsExactly("ACTIVE");
        assertThat(membershipEnrolments(open, before)).containsExactly("SUSPENDED");

        reconcile();   // la reparación periódica tampoco
        assertThat(membershipEnrolments(closed, after)).isEmpty();
        assertThat(membershipEnrolments(closed, before)).containsExactly("ACTIVE");

        reopen();
        reconcile();
        assertThat(membershipEnrolments(closed, after)).containsExactly("ACTIVE");
        assertThat(membershipEnrolments(closed, before)).containsExactly("SUSPENDED");
    }

    // ================================================================== regresión

    @Test
    void aCourseWithoutPeriodReconcilesAsBefore() {
        String free = createCourse("SINPERIODO");
        Scenario s = scenario(free);
        happen(s, free);
        assertThat(enrolments(free, s.leaves())).isZero();
        assertThat(enrolments(free, s.joins())).isOne();
        assertThat(inGroup(s.group(), s.joins())).isOne();
        reconcile();
        assertThat(enrolments(free, s.expires())).isZero();

        String socio = api.createUser(admin, "socio");
        member(socio);
        membershipChanged(socio);
        assertThat(membershipEnrolments(free, socio)).containsExactly("ACTIVE");
        formerMember(socio);
        membershipChanged(socio);
        assertThat(membershipEnrolments(free, socio)).containsExactly("SUSPENDED");
    }
}
