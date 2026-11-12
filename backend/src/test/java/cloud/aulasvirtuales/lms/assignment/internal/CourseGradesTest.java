package cloud.aulasvirtuales.lms.assignment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.assignment.CourseGrades;
import cloud.aulasvirtuales.lms.assignment.CourseGrades.Grade;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentStore.Config;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** La nota de las tareas para el certificado: ponderada por puntos, con las reglas de entrega pendiente y de cierre vencido. */
class CourseGradesTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Materials materials;
    @Autowired AssignmentStore store;
    @Autowired CourseGrades grades;
    @Autowired javax.sql.DataSource dataSource;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    UUID courseId;
    UUID sectionId;
    UUID ana;
    final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    final Instant yesterday = now.minus(1, ChronoUnit.DAYS);
    final Instant tomorrow = now.plus(1, ChronoUnit.DAYS);

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    @BeforeEach
    void seed() {
        t = fixtures.provision("cgr");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"T1\",\"fullName\":\"Notas\"}"), "$.id"));
        sectionId = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"S\"}"), "$.id"));
        ana = UUID.fromString(api.createUser(admin, "ana"));
    }

    @Test
    void gradedAssignmentsAreWeightedByPoints() {
        UUID a = assignment("10", null, null), b = assignment("30", null, null);
        submit(a, ana, "10");
        submit(b, ana, "15");
        Grade g = grade(a, b);
        assertThat(g.earned()).isEqualByComparingTo("25");
        assertThat(g.possible()).isEqualByComparingTo("40");
        assertThat(g.percent()).isEqualTo(62);
        assertThat(g.reaches(62)).isTrue();
        assertThat(g.reaches(63)).isFalse();
        assertThat(g.resolved()).isTrue();
    }

    @Test
    void submittedButUngradedIsPending() {
        UUID a = assignment("10", null, null);
        submit(a, ana, null);
        Grade g = grade(a);
        assertThat(g.ungraded()).isEqualTo(1);
        assertThat(g.resolved()).isFalse();
    }

    @Test
    void missingAfterCutoffCountsZero() {
        UUID a = assignment("10", yesterday.minusSeconds(60), yesterday);
        Grade g = grade(a);
        assertThat(g.earned()).isEqualByComparingTo("0");
        assertThat(g.possible()).isEqualByComparingTo("10");
        assertThat(g.resolved()).isTrue();
    }

    @Test
    void missingAfterDueWithoutCutoffCountsZero() {
        UUID a = assignment("10", yesterday, null);
        Grade g = grade(a);
        assertThat(g.earned()).isEqualByComparingTo("0");
        assertThat(g.possible()).isEqualByComparingTo("10");
        assertThat(g.resolved()).isTrue();
        assertThat(g.missedClosed()).containsExactly(a);
    }

    @Test
    void missedClosedListsOnlyTheClosedUnsubmittedAssignments() {
        UUID graded = assignment("10", yesterday, null), ungraded = assignment("10", yesterday, null);
        UUID missedCutoff = assignment("10", yesterday.minusSeconds(60), yesterday), missedDue = assignment("5", yesterday, null);
        UUID open = assignment("10", yesterday, tomorrow), undated = assignment("10", null, null);
        submit(graded, ana, "7");
        submit(ungraded, ana, null);
        Grade g = grade(graded, ungraded, missedCutoff, missedDue, open, undated);
        assertThat(g.missedClosed()).containsExactlyInAnyOrder(missedCutoff, missedDue);
        assertThat(g.earned()).isEqualByComparingTo("7");
        assertThat(g.possible()).isEqualByComparingTo("25");
        assertThat(g.ungraded()).isEqualTo(1);
        assertThat(g.awaitingSubmission()).isEqualTo(2);
    }

    @Test
    void missingWithoutDatesWaits() {
        Grade g = grade(assignment("10", null, null));
        assertThat(g.awaitingSubmission()).isEqualTo(1);
        assertThat(g.possible()).isEqualByComparingTo("0");
        assertThat(g.resolved()).isFalse();
        assertThat(g.missedClosed()).isEmpty();
    }

    @Test
    void missingBeforeCutoffWaits() {
        Grade g = grade(assignment("10", yesterday, tomorrow));
        assertThat(g.awaitingSubmission()).isEqualTo(1);
        assertThat(g.resolved()).isFalse();
        assertThat(g.missedClosed()).isEmpty();
    }

    @Test
    void returnedSubmissionIsUngraded() {
        UUID a = assignment("10", null, null);
        submit(a, ana, "8");
        run("UPDATE assignment_submission SET points = NULL, graded_at = NULL, graded_by = NULL WHERE item_id = '" + a + "'");
        Grade g = grade(a);
        assertThat(g.ungraded()).isEqualTo(1);
        assertThat(g.earned()).isEqualByComparingTo("0");
        assertThat(g.possible()).isEqualByComparingTo("0");
    }

    @Test
    void noAssignmentsMeansZeroPossible() {
        Grade g = grade();
        assertThat(g.percent()).isNull();
        assertThat(g.reaches(1)).isFalse();
        assertThat(g.resolved()).isTrue();
    }

    @Test
    void nonAssignmentIdsAreIgnored() {
        UUID a = assignment("10", null, null);
        submit(a, ana, "5");
        Grade g = grade(a, UUID.randomUUID());
        assertThat(g.possible()).isEqualByComparingTo("10");
    }

    // ---- ayudas

    private Grade grade(UUID... items) {
        return TenantContext.runAs(t.tenantId(), () -> grades.grades(List.of(items), List.of(ana), now).get(ana));
    }

    private UUID assignment(String points, Instant due, Instant cutoff) {
        var principal = new AuthenticatedPrincipal(t.adminUserId(), t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        UUID item = TenantContext.runAs(t.tenantId(), () -> materials.createActivityItem(courseId, sectionId, "Tarea", ItemKind.ASSIGNMENT));
        TenantContext.runAs(t.tenantId(), () -> store.insert(new Config(item, courseId, "Consigna", true, true, false, 3, 1024L, 200,
                null, due, cutoff, new BigDecimal(points))));
        return item;
    }

    private void submit(UUID item, UUID user, String points) {
        run("INSERT INTO assignment_submission(id, tenant_id, item_id, user_id, submitted_at, updated_at, points, graded_at) VALUES ('"
                + UUID.randomUUID() + "', '" + t.tenantId() + "', '" + item + "', '" + user + "', now(), now(), "
                + (points == null ? "NULL, NULL" : points + "::numeric, now()") + ")");
    }

    private void run(String sql) {
        new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.support.JdbcTransactionManager(dataSource))
                .executeWithoutResult(st -> {
                    var jdbc = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
                    jdbc.execute("SELECT set_config('app.tenant_id', '" + t.tenantId() + "', true)");
                    jdbc.execute(sql);
                });
    }
}
