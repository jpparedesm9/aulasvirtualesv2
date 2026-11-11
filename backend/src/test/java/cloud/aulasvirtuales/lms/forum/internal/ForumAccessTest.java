package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/** Regla de acceso por curso (R-c), solo lectura al terminar el curso y creación idempotente del espacio. */
class ForumAccessTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired ForumAccess access;
    @Autowired SpaceStore spaces;
    @Autowired Courses courses;
    @Autowired Permissions permissions;
    @Autowired Enrollments enrollments;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    UUID courseId;
    UUID teacherId;
    UUID studentId;
    UUID outsiderId;
    String studentEnrollmentId;

    @BeforeEach
    void seedCourse() {
        t = fixtures.provision("foro");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FOR1\",\"fullName\":\"Foro 1\"}"), "$.id"));
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        outsiderId = UUID.fromString(api.createUser(admin, "visita"));
        enrol(teacherId, "teacher");
        studentEnrollmentId = enrol(studentId, "student");
    }

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    @Test
    void studentEnrolledCanViewAndPost() {
        ForumAccess.Ctx ctx = as(studentId, () -> access.requireWrite(courseId));
        assertThat(ctx.userId()).isEqualTo(studentId);
        assertThat(ctx.course().id()).isEqualTo(courseId);
        assertThat(ctx.canPost()).isTrue();
        assertThat(ctx.space().courseId()).isEqualTo(courseId);
        assertThat(ctx.space().writable()).isTrue();
        assertThat(ctx.space().reopened()).isFalse();
    }

    @Test
    void outsiderGets404() {
        assertCode(() -> as(outsiderId, () -> access.requireView(courseId)), ErrorCode.NOT_FOUND);
        assertCode(() -> as(outsiderId, () -> access.requireView(UUID.randomUUID())), ErrorCode.NOT_FOUND);
        assertThat(spaceRows()).isZero();   // no se crea el espacio para quien no puede verlo
    }

    @Test
    void unenrolledAdminWithModerateCanView() {
        ForumAccess.Ctx ctx = as(t.adminUserId(), () -> access.requireView(courseId));
        assertThat(ctx.canModerate()).isTrue();
        assertThat(ctx.canReopen()).isTrue();
        assertThat(as(t.adminUserId(), () -> access.requireModerate(courseId)).userId()).isEqualTo(t.adminUserId());
    }

    @Test
    void hiddenCourseIs404ForStudent() {
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"visible\":false}")).hasStatusOk();
        assertCode(() -> as(studentId, () -> access.requireView(courseId)), ErrorCode.NOT_FOUND);
    }

    @Test
    void studentCannotAnnounceNorModerate() {
        ForumAccess.Ctx ctx = as(studentId, () -> access.requireView(courseId));
        assertThat(ctx.canAnnounce()).isFalse();
        assertThat(ctx.canModerate()).isFalse();
        assertThat(ctx.canReopen()).isFalse();
        assertCode(() -> as(studentId, () -> access.requireModerate(courseId)), ErrorCode.FORBIDDEN);
        assertCode(() -> as(studentId, () -> access.requireReopen(courseId)), ErrorCode.FORBIDDEN);

        ForumAccess.Ctx teacher = as(teacherId, () -> access.requireModerate(courseId));
        assertThat(teacher.canAnnounce()).isTrue();
        assertThat(teacher.canReopen()).isFalse();
    }

    @Test
    void ensureIsIdempotentUnderConcurrency() throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<SpaceView>> results = pool.invokeAll(List.of(ensureAfter(barrier), ensureAfter(barrier)));
            SpaceView a = results.get(0).get();
            SpaceView b = results.get(1).get();
            assertThat(a.id()).isEqualTo(b.id());
            assertThat(a.courseId()).isEqualTo(courseId);
        } finally {
            pool.shutdownNow();
        }
        assertThat(spaceRows()).isEqualTo(1);
        assertThat(TenantContext.runAs(t.tenantId(), () -> spaces.ensureWall(courseId, null, false, Instant.now())).id())
                .isEqualTo(TenantContext.runAs(t.tenantId(), () -> spaces.ensureWall(courseId, null, false, Instant.now())).id());
        assertThat(spaceRows()).isEqualTo(1);
    }

    @Test
    void courseEndedMakesWriteConflictButViewWorks() {
        Instant end = setCourseEnd(Instant.now().minus(1, ChronoUnit.DAYS));
        ForumAccess ended = accessAt(end.plus(1, ChronoUnit.HOURS));
        ForumAccess.Ctx ctx = as(studentId, () -> ended.requireView(courseId));
        assertThat(ctx.space().writable()).isFalse();
        assertCode(() -> as(studentId, () -> ended.requireWrite(courseId)), ErrorCode.FORUM_READ_ONLY);
        // antes del fin, la misma configuración acepta escrituras
        assertThat(as(studentId, () -> accessAt(end.minusSeconds(1)).requireWrite(courseId)).space().writable()).isTrue();
    }

    @Test
    void exactlyAtEndAtIsReadOnly() {
        Instant end = setCourseEnd(Instant.now().plus(1, ChronoUnit.DAYS));
        ForumAccess atEnd = accessAt(end);
        assertThat(as(studentId, () -> atEnd.requireView(courseId)).space().writable()).isFalse();
        assertCode(() -> as(studentId, () -> atEnd.requireWrite(courseId)), ErrorCode.FORUM_READ_ONLY);
    }

    @Test
    void reopenedSpaceAcceptsWritesAfterEnd() {
        Instant end = setCourseEnd(Instant.now().minus(1, ChronoUnit.DAYS));
        ForumAccess after = accessAt(end.plus(1, ChronoUnit.HOURS));
        ForumAccess.Ctx admin = as(t.adminUserId(), () -> after.requireReopen(courseId));
        assertThat(admin.space().writable()).isFalse();
        UUID wallId = admin.space().id();
        TenantContext.runAs(t.tenantId(), () -> spaces.setSpaceReopened(wallId, true));

        ForumAccess.Ctx ctx = as(studentId, () -> after.requireWrite(courseId));
        assertThat(ctx.space().writable()).isTrue();
        assertThat(ctx.space().reopened()).isTrue();

        TenantContext.runAs(t.tenantId(), () -> spaces.setSpaceReopened(wallId, false));
        assertCode(() -> as(studentId, () -> after.requireWrite(courseId)), ErrorCode.FORUM_READ_ONLY);
    }

    @Test
    void moderateAllowedInReadOnly() {
        Instant end = setCourseEnd(Instant.now().minus(1, ChronoUnit.DAYS));
        ForumAccess after = accessAt(end.plus(1, ChronoUnit.HOURS));
        ForumAccess.Ctx ctx = as(teacherId, () -> after.requireModerate(courseId));
        assertThat(ctx.space().writable()).isFalse();
        assertThat(ctx.canModerate()).isTrue();
    }

    @Test
    void suspendedEnrolmentCannotView() {
        assertThat(as(studentId, () -> access.requireView(courseId)).userId()).isEqualTo(studentId);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId + "/enrollments/" + studentEnrollmentId, "{\"suspended\":true}"))
                .hasStatusOk();
        assertCode(() -> as(studentId, () -> access.requireView(courseId)), ErrorCode.NOT_FOUND);
    }

    @Test
    void courseRoleWithoutEnrolmentCannotView() {
        // forum:view en el nodo del curso por un rol asignado fuera de la matrícula: sin matrícula vigente ni moderar, 404
        TenantContext.runAs(t.tenantId(), () -> permissions.assignRole(outsiderId, "student",
                courses.require(courseId).nodeId(), "test", "forum-access"));
        assertCode(() -> as(outsiderId, () -> access.requireView(courseId)), ErrorCode.NOT_FOUND);
    }

    // ---- utilidades

    private String enrol(UUID userId, String role) {
        var r = api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$[0].id");
    }

    /** Fija el fin del curso (truncado al segundo, como lo guarda la base) y lo devuelve. */
    private Instant setCourseEnd(Instant endAt) {
        Instant end = endAt.truncatedTo(ChronoUnit.SECONDS);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"endAt\":\"%s\"}".formatted(end))).hasStatusOk();
        return end;
    }

    private ForumAccess accessAt(Instant now) {
        return new ForumAccess(courses, permissions, enrollments, spaces, Clock.fixed(now, ZoneOffset.UTC));
    }

    private <T> T as(UUID userId, Supplier<T> action) {
        var principal = new AuthenticatedPrincipal(userId, t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        try {
            return TenantContext.runAs(t.tenantId(), action);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private Callable<SpaceView> ensureAfter(CyclicBarrier barrier) {
        return () -> {
            barrier.await();
            return TenantContext.runAs(t.tenantId(), () -> spaces.ensureWall(courseId, null, false, Instant.now()));
        };
    }

    private int spaceRows() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        Integer n = new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return jdbc.queryForObject("SELECT count(*) FROM forum_space WHERE course_id = ?", Integer.class, courseId);
        });
        return n == null ? 0 : n;
    }

    private static void assertCode(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
    }
}
