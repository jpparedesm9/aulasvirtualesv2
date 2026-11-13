package cloud.aulasvirtuales.lms.assignment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentStore.Config;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.Closed;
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

/** Los cierres de tareas de una ventana, para el barrido del certificado: corte o, sin él, entrega; sin fechas nunca se cierra. */
class CourseGradesTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Materials materials;
    @Autowired AssignmentStore store;
    @Autowired AssignmentGradeQueries grades;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    UUID courseId;
    UUID sectionId;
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
    }

    @Test
    void closedBetweenUsesTheCutoffOrElseTheDueDate() {
        UUID byCutoff = assignment("10", yesterday.minusSeconds(60), yesterday);   // cierre = corte; la entrega cae fuera de la ventana
        UUID byDue = assignment("10", yesterday, null);                            // sin corte: cierre = entrega
        UUID cutoffLater = assignment("10", yesterday, tomorrow);                  // el corte manda: aún abierta
        UUID undated = assignment("10", null, null);                               // nunca se cierra
        assertThat(closed(yesterday.minusSeconds(1), now)).containsExactlyInAnyOrder(byCutoff, byDue);
        assertThat(closed(yesterday.minusSeconds(1), tomorrow.plusSeconds(1))).containsExactlyInAnyOrder(byCutoff, byDue, cutoffLater)
                .doesNotContain(undated);
    }

    @Test
    void closedBetweenIsOpenBeforeAndClosedAfter() {
        UUID a = assignment("10", yesterday, null);
        assertThat(closed(yesterday, now)).isEmpty();                                   // (after, …: el cierre justo en after ya se barrió
        assertThat(closed(yesterday.minusSeconds(1), yesterday)).containsExactly(a);   // …, upTo]
        assertThat(TenantContext.runAs(t.tenantId(), () -> grades.closedBetween(yesterday.minusSeconds(1), yesterday)))
                .singleElement().satisfies(c -> {
                    assertThat(c.courseId()).isEqualTo(courseId);
                    assertThat(c.at()).isEqualTo(yesterday);
                    assertThat(c.userId()).isNull();             // una tarea se cierra para todos a la vez
                    assertThat(c.everyone()).isFalse();          // el barrido solo revisa a quien quedó sin entrega
                });
    }

    // ---- ayudas

    private List<UUID> closed(Instant after, Instant upTo) {
        return TenantContext.runAs(t.tenantId(), () -> grades.closedBetween(after, upTo)).stream().map(Closed::itemId).toList();
    }

    private UUID assignment(String points, Instant due, Instant cutoff) {
        var principal = new AuthenticatedPrincipal(t.adminUserId(), t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        UUID item = TenantContext.runAs(t.tenantId(), () -> materials.createActivityItem(courseId, sectionId, "Tarea", ItemKind.ASSIGNMENT));
        TenantContext.runAs(t.tenantId(), () -> store.insert(new Config(item, courseId, "Consigna", true, true, false, 3, 1024L, 200,
                null, due, cutoff, new BigDecimal(points))));
        return item;
    }
}
