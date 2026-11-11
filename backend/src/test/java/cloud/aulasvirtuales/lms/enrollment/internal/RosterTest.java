package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.CohortLookup;
import cloud.aulasvirtuales.lms.enrollment.GroupLookup;
import cloud.aulasvirtuales.lms.enrollment.Roster;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Puertas públicas de catálogo y matrícula para la carga masiva ({@link Courses#findByRef} y {@link Roster}): resuelven referencias
 * de un archivo y escriben con los permisos y las reglas de siempre, actuando como el usuario actual (como lo deja el trabajo de
 * carga: {@code TenantContext.runAs} y un {@code SecurityContext} con su {@code AuthenticatedPrincipal}).
 */
class RosterTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired Permissions permissions;
    @Autowired Courses courses;
    @Autowired Roster roster;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    UUID adminId;
    String courseId;

    @BeforeEach
    void seed() {
        t = fixtures.provision("rst");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        adminId = t.adminUserId();
        courseId = createCourse("MAT101", "M-2026");
    }

    // ================================================================== ayudas

    private String createCourse(String shortName, String idNumber) {
        String body = idNumber == null ? "{\"shortName\":\"%s\",\"fullName\":\"Curso %s\"}".formatted(shortName, shortName)
                : "{\"shortName\":\"%s\",\"fullName\":\"Curso %s\",\"idNumber\":\"%s\"}".formatted(shortName, shortName, idNumber);
        var r = api.post(admin, "/api/tenant/courses", body);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String course() { return "/api/tenant/courses/" + courseId; }

    private String createGroup(String course, String name, String idNumber) {
        String body = idNumber == null ? "{\"name\":\"%s\"}".formatted(name) : "{\"name\":\"%s\",\"idNumber\":\"%s\"}".formatted(name, idNumber);
        var r = api.post(admin, "/api/tenant/courses/" + course + "/groups", body);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String createCohort(String name, String idNumber) {
        String body = idNumber == null ? "{\"name\":\"%s\"}".formatted(name) : "{\"name\":\"%s\",\"idNumber\":\"%s\"}".formatted(name, idNumber);
        var r = api.post(admin, "/api/tenant/cohorts", body);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private void cohortMethod(String cohort, String groupOrNull) {
        String target = groupOrNull == null ? "" : ",\"groupId\":\"%s\"".formatted(groupOrNull);
        assertThat(api.post(admin, course() + "/enrol-methods",
                "{\"type\":\"COHORT\",\"cohortId\":\"%s\",\"roleCode\":\"student\"%s}".formatted(cohort, target))).hasStatus(201);
    }

    private UUID user(String login) { return UUID.fromString(api.createUser(admin, login)); }

    /** Ejecuta {@code work} en la institución y como {@code userId}, como lo hará el trabajo de carga. */
    private <T> T as(UUID userId, Supplier<T> work) {
        AuthenticatedPrincipal principal = new AuthenticatedPrincipal(userId, t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        SecurityContextHolder.setContext(context);
        try {
            return TenantContext.runAs(t.tenantId(), work);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    private void as(UUID userId, Runnable work) { as(userId, () -> { work.run(); return null; }); }

    private static void fails(ErrorCode code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(DomainException.class).extracting(e -> ((DomainException) e).code()).isEqualTo(code);
    }

    private <T> T sql(java.util.function.Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(jdbc);
        });
    }

    /** Matrículas de la persona en el curso, como «MÉTODO ESTADO rol». */
    private List<String> enrolments(String course, UUID userId) {
        return sql(jdbc -> jdbc.queryForList("""
                SELECT m.type || ' ' || e.status || ' ' || e.role_code FROM enrollment e JOIN enrol_method m ON m.id = e.method_id
                WHERE e.course_id = ?::uuid AND e.user_id = ? ORDER BY m.type""", String.class, course, userId));
    }

    /** Paralelos de la persona en el curso, como «id ORIGEN». */
    private List<String> groupsOf(String course, UUID userId) {
        return sql(jdbc -> jdbc.queryForList("SELECT group_id || ' ' || source_type FROM course_group_member WHERE course_id = ?::uuid AND user_id = ? ORDER BY group_id",
                String.class, course, userId));
    }

    private long cohortMembers(String cohort, UUID userId) {
        return sql(jdbc -> jdbc.queryForObject("SELECT count(*) FROM cohort_member WHERE cohort_id = ?::uuid AND user_id = ?", Long.class, cohort, userId));
    }

    /** No hay editor de roles: el permiso se concede por SQL (con la RLS de la institución) al rol de todo usuario. */
    private void grantToUserRole(String capability) {
        sql(jdbc -> jdbc.update("""
                INSERT INTO role_capability (id, tenant_id, role_id, capability_code, node_id, permission)
                SELECT gen_random_uuid(), r.tenant_id, r.id, ?, n.id, 1 FROM role r JOIN scope_node n ON n.tenant_id = r.tenant_id AND n.level = 10
                WHERE r.code = 'user'""", capability));
        permissions.invalidateCaches();
    }

    private void closePeriodOfCourse() {
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, course(), "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
    }

    // ================================================================== referencias

    @Test
    void courseByIdNumberAndByShortNameIgnoringCase() {
        // otro curso cuyo nombre corto es el id_number del primero: el id_number gana
        String other = createCourse("M-2026", null);

        Optional<CourseView> byIdNumber = as(adminId, () -> courses.findByRef("M-2026"));
        assertThat(byIdNumber).map(CourseView::id).contains(UUID.fromString(courseId));
        assertThat(byIdNumber.get().readOnly()).isFalse();
        assertThat(as(adminId, () -> courses.findByRef("mat101"))).map(CourseView::id).contains(UUID.fromString(courseId));
        assertThat(as(adminId, () -> courses.findByRef("  MAT101 "))).map(CourseView::id).contains(UUID.fromString(courseId));
        assertThat(as(adminId, () -> courses.findByRef("m-2026"))).map(CourseView::id).contains(UUID.fromString(other));      // id_number exacto
        assertThat(as(adminId, () -> courses.findByRef("NADA"))).isEmpty();
        assertThat(as(adminId, () -> courses.findByRef("  "))).isEmpty();
        assertThat(as(adminId, () -> courses.findByRef(null))).isEmpty();

        // el periodo cerrado se ve en la vista (la rellena el catálogo)
        closePeriodOfCourse();
        assertThat(as(adminId, () -> courses.findByRef("MAT101"))).map(CourseView::readOnly).contains(true);
    }

    @Test
    void cohortByIdNumberThenNameAndAmbiguousName() {
        String a = createCohort("8.º A", "8A");
        String b1 = createCohort("8.º B", "8B-1");
        createCohort("8.º B", null);
        createCohort("8A", "OTRO");      // su nombre es el id_number de la primera: el id_number gana

        assertThat(as(adminId, () -> roster.resolveCohort("8A"))).isEqualTo(new CohortLookup(UUID.fromString(a), null));
        assertThat(as(adminId, () -> roster.resolveCohort(" 8.º A "))).isEqualTo(new CohortLookup(UUID.fromString(a), null));
        assertThat(as(adminId, () -> roster.resolveCohort("8B-1"))).isEqualTo(new CohortLookup(UUID.fromString(b1), null));
        assertThat(as(adminId, () -> roster.resolveCohort("8.º B"))).isEqualTo(new CohortLookup(null, "cohort-ambiguous"));
        assertThat(as(adminId, () -> roster.resolveCohort("8.º a"))).isEqualTo(new CohortLookup(null, "cohort-not-found"));      // nombre exacto
        assertThat(as(adminId, () -> roster.resolveCohort("9.º A"))).isEqualTo(new CohortLookup(null, "cohort-not-found"));
        assertThat(as(adminId, () -> roster.resolveCohort(""))).isEqualTo(new CohortLookup(null, "cohort-not-found"));
    }

    @Test
    void groupByIdNumberThenName() {
        String a = createGroup(courseId, "A", "PAR-A");
        String b = createGroup(courseId, "B", null);
        String otherCourse = createCourse("FIS101", null);
        createGroup(otherCourse, "C", "PAR-C");

        UUID course = UUID.fromString(courseId);
        assertThat(as(adminId, () -> roster.resolveGroup(course, "PAR-A"))).isEqualTo(new GroupLookup(UUID.fromString(a), null));
        assertThat(as(adminId, () -> roster.resolveGroup(course, "a"))).isEqualTo(new GroupLookup(UUID.fromString(a), null));
        assertThat(as(adminId, () -> roster.resolveGroup(course, " b "))).isEqualTo(new GroupLookup(UUID.fromString(b), null));
        assertThat(as(adminId, () -> roster.resolveGroup(course, "Z"))).isEqualTo(new GroupLookup(null, "group-not-found"));
        assertThat(as(adminId, () -> roster.resolveGroup(course, "PAR-C"))).isEqualTo(new GroupLookup(null, "group-not-found"));      // de otro curso
        assertThat(as(adminId, () -> roster.resolveGroup(course, " "))).isEqualTo(new GroupLookup(null, "group-not-found"));
    }

    // ================================================================== escrituras

    @Test
    void addToCohortEnrolsInItsConnectedCoursesAndIsIdempotent() {
        String cohort = createCohort("8.º A", "8A");
        String a = createGroup(courseId, "A", null);
        cohortMethod(cohort, a);
        UUID u = user("alumno1");

        as(adminId, () -> roster.addToCohort(UUID.fromString(cohort), u));
        assertThat(cohortMembers(cohort, u)).isEqualTo(1);
        assertThat(enrolments(courseId, u)).containsExactly("COHORT ACTIVE student");
        assertThat(groupsOf(courseId, u)).containsExactly(a + " ENROL");

        as(adminId, () -> roster.addToCohort(UUID.fromString(cohort), u));      // otra vez: nada cambia
        assertThat(cohortMembers(cohort, u)).isEqualTo(1);
        assertThat(enrolments(courseId, u)).containsExactly("COHORT ACTIVE student");
        assertThat(groupsOf(courseId, u)).containsExactly(a + " ENROL");

        fails(ErrorCode.NOT_FOUND, () -> as(adminId, () -> roster.addToCohort(UUID.randomUUID(), u)));
    }

    @Test
    void enrolWithASectionAndAgainIsIdempotent() {
        String a = createGroup(courseId, "A", null);
        String b = createGroup(courseId, "B", null);
        UUID course = UUID.fromString(courseId);
        UUID u = user("alumno1");

        as(adminId, () -> roster.enrol(course, u, "student", UUID.fromString(a)));
        assertThat(enrolments(courseId, u)).containsExactly("MANUAL ACTIVE student");
        assertThat(groupsOf(courseId, u)).containsExactly(a + " MANUAL");

        as(adminId, () -> roster.enrol(course, u, "student", UUID.fromString(a)));      // otra vez: ni otra matrícula ni otro paralelo
        assertThat(enrolments(courseId, u)).containsExactly("MANUAL ACTIVE student");
        assertThat(groupsOf(courseId, u)).containsExactly(a + " MANUAL");

        as(adminId, () -> roster.enrol(course, u, "student", UUID.fromString(b)));      // otro paralelo: el estudiante se mueve
        assertThat(enrolments(courseId, u)).containsExactly("MANUAL ACTIVE student");
        assertThat(groupsOf(courseId, u)).containsExactly(b + " MANUAL");

        // la matrícula manual que ya existe no se toca: una suspensión o el rol se quedan como estaban
        sql(jdbc -> jdbc.update("UPDATE enrollment SET status = 'SUSPENDED' WHERE course_id = ?::uuid AND user_id = ?", courseId, u));
        as(adminId, () -> roster.enrol(course, u, "assistant", null));
        assertThat(enrolments(courseId, u)).containsExactly("MANUAL SUSPENDED student");
        assertThat(groupsOf(courseId, u)).containsExactly(b + " MANUAL");

        // sin paralelo y sin rol: el del método manual
        UUID v = user("alumno2");
        as(adminId, () -> roster.enrol(course, v, null, null));
        assertThat(enrolments(courseId, v)).containsExactly("MANUAL ACTIVE student");
        assertThat(groupsOf(courseId, v)).isEmpty();

        // un rol de curso que no existe, un paralelo de otro curso o una persona que no existe: las respuestas de siempre
        UUID w = user("alumno3");
        fails(ErrorCode.VALIDATION, () -> as(adminId, () -> roster.enrol(course, w, "nope", null)));
        String foreign = createGroup(createCourse("FIS101", null), "C", null);
        fails(ErrorCode.NOT_FOUND, () -> as(adminId, () -> roster.enrol(course, w, "student", UUID.fromString(foreign))));
        fails(ErrorCode.NOT_FOUND, () -> as(adminId, () -> roster.enrol(course, UUID.randomUUID(), "student", null)));
        fails(ErrorCode.NOT_FOUND, () -> as(adminId, () -> roster.enrol(UUID.randomUUID(), w, "student", null)));
        assertThat(enrolments(courseId, w)).isEmpty();      // el fallo del paralelo deshizo la matrícula
    }

    @Test
    void aSectionPutByAMethodIsProtected() {
        String cohort = createCohort("8.º A", "8A");
        String a = createGroup(courseId, "A", null);
        String b = createGroup(courseId, "B", null);
        cohortMethod(cohort, a);
        UUID u = user("alumno1");
        as(adminId, () -> roster.addToCohort(UUID.fromString(cohort), u));

        fails(ErrorCode.GROUP_MEMBERSHIP_PROTECTED, () -> as(adminId, () -> roster.enrol(UUID.fromString(courseId), u, "student", UUID.fromString(b))));
        assertThat(enrolments(courseId, u)).containsExactly("COHORT ACTIVE student");      // nada quedó escrito
        assertThat(groupsOf(courseId, u)).containsExactly(a + " ENROL");
    }

    @Test
    void permissionsAreTheCurrentUsers() {
        String cohort = createCohort("8.º A", "8A");
        String a = createGroup(courseId, "A", null);
        UUID course = UUID.fromString(courseId);
        UUID u = user("alumno1");
        UUID nobody = user("nadie");      // rol «user»: sin cohort:manage, enrol:manage ni group:manage

        fails(ErrorCode.FORBIDDEN, () -> as(nobody, () -> roster.addToCohort(UUID.fromString(cohort), u)));
        fails(ErrorCode.FORBIDDEN, () -> as(nobody, () -> roster.enrol(course, u, "student", null)));
        fails(ErrorCode.FORBIDDEN, () -> as(nobody, () -> roster.enrol(course, u, "student", UUID.fromString(a))));
        assertThat(cohortMembers(cohort, u)).isZero();
        assertThat(enrolments(courseId, u)).isEmpty();

        // con enrol:manage pero sin group:manage: matricula, pero no pone en un paralelo
        grantToUserRole("enrol:manage");
        fails(ErrorCode.FORBIDDEN, () -> as(nobody, () -> roster.enrol(course, u, "student", UUID.fromString(a))));
        assertThat(enrolments(courseId, u)).isEmpty();
        as(nobody, () -> roster.enrol(course, u, "student", null));
        assertThat(enrolments(courseId, u)).containsExactly("MANUAL ACTIVE student");
        fails(ErrorCode.FORBIDDEN, () -> as(nobody, () -> roster.addToCohort(UUID.fromString(cohort), u)));

        // con group:manage y cohort:manage, todo
        grantToUserRole("group:manage");
        grantToUserRole("cohort:manage");
        as(nobody, () -> roster.enrol(course, u, "student", UUID.fromString(a)));
        as(nobody, () -> roster.addToCohort(UUID.fromString(cohort), u));
        assertThat(groupsOf(courseId, u)).containsExactly(a + " MANUAL");
        assertThat(cohortMembers(cohort, u)).isEqualTo(1);
    }

    @Test
    void aClosedPeriodCourseRefuses() {
        String a = createGroup(courseId, "A", null);
        String cohort = createCohort("8.º A", "8A");
        cohortMethod(cohort, null);
        UUID course = UUID.fromString(courseId);
        UUID u = user("alumno1");
        UUID nobody = user("nadie");
        closePeriodOfCourse();

        fails(ErrorCode.COURSE_READ_ONLY, () -> as(adminId, () -> roster.enrol(course, u, "student", null)));
        fails(ErrorCode.COURSE_READ_ONLY, () -> as(adminId, () -> roster.enrol(course, u, "student", UUID.fromString(a))));
        fails(ErrorCode.FORBIDDEN, () -> as(nobody, () -> roster.enrol(course, u, "student", null)));      // el permiso va primero
        assertThat(enrolments(courseId, u)).isEmpty();

        // la cohorte acepta al miembro, pero su matrícula por cohorte salta el curso cerrado (como hoy)
        as(adminId, () -> roster.addToCohort(UUID.fromString(cohort), u));
        assertThat(cohortMembers(cohort, u)).isEqualTo(1);
        assertThat(enrolments(courseId, u)).isEmpty();
    }
}
