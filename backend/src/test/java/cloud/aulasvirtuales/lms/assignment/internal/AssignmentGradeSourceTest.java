package cloud.aulasvirtuales.lms.assignment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.assignment.AssignmentReturned;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentStore.Config;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.State;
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
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Las tareas como fuente de notas de actividades: columnas en el orden del curso, celdas en lote y evento de devolución. */
@RecordApplicationEvents
class AssignmentGradeSourceTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Materials materials;
    @Autowired AssignmentStore store;
    @Autowired AssignmentGradeQueries source;
    @Autowired javax.sql.DataSource dataSource;
    @Autowired ApplicationEvents events;
    @MockitoSpyBean JdbcTemplate jdbcSpy;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    UUID courseId;
    UUID s1, s2;
    UUID ana, beto;
    final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    final Instant yesterday = now.minus(1, ChronoUnit.DAYS);
    final Instant tomorrow = now.plus(1, ChronoUnit.DAYS);

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    @BeforeEach
    void seed() {
        t = fixtures.provision("ags");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"G1\",\"fullName\":\"Libro\"}"), "$.id"));
        s1 = section("Primera");
        s2 = section("Segunda");
        ana = UUID.fromString(api.createUser(admin, "ana"));
        beto = UUID.fromString(api.createUser(admin, "beto"));
        for (UUID u : List.of(ana, beto)) {
            assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                    "{\"userIds\":[\"%s\"],\"roleCode\":\"student\"}".formatted(u))).hasStatus(201);
        }
    }

    @Test
    void columnsFollowCourseOrderWithMaxPointsAndDates() {
        UUID late = assignment(s2, "Tercera", "5", null, null);        // creada primero, pero su sección va después
        UUID a = assignment(s1, "Primera tarea", "10", yesterday, tomorrow);
        UUID b = assignment(s1, "Segunda tarea", "7.50", tomorrow, null);
        List<ActivityColumn> cols = TenantContext.runAs(t.tenantId(), () -> source.columns(courseId, Instant.now()));
        assertThat(cols).extracting(ActivityColumn::itemId).containsExactly(a, b, late);
        assertThat(cols).extracting(ActivityColumn::title).containsExactly("Primera tarea", "Segunda tarea", "Tercera");
        ActivityColumn first = cols.get(0);
        assertThat(first.maxPoints()).isEqualByComparingTo("10");
        assertThat(first.dueAt()).isEqualTo(yesterday);
        assertThat(first.cutoffAt()).isEqualTo(tomorrow);
        assertThat(cols.get(1).maxPoints()).isEqualByComparingTo("7.5");
        assertThat(cols.get(1).cutoffAt()).isNull();
        // las tareas conservan la regla de E1: notas siempre visibles y nunca «abiertas» para el cierre del calificador
        assertThat(source.kind()).isEqualTo(ItemKind.ASSIGNMENT);
        assertThat(cols).extracting(ActivityColumn::kind).containsOnly(ItemKind.ASSIGNMENT);
        assertThat(cols).extracting(ActivityColumn::marksVisible).containsOnly(true);
        assertThat(cols).extracting(ActivityColumn::openUntil).containsOnlyNulls();
        assertThat(cols.get(0).sectionPosition()).isEqualTo(cols.get(1).sectionPosition()).isLessThan(cols.get(2).sectionPosition());
        assertThat(cols.get(0).position()).isLessThan(cols.get(1).position());
    }

    @Test
    void liveMeansSectionAndItemVisibleToStudentsNow() {
        UUID published = assignment(s1, "Publicada", "10", null, null);
        UUID draft = assignment(s1, "Borrador", "10", null, null);
        UUID scheduledPast = assignment(s1, "Programada vencida", "10", null, null);
        UUID scheduledFuture = assignment(s1, "Programada futura", "10", null, null);
        UUID inDraftSection = assignment(s2, "En sección oculta", "10", null, null);
        publishSection(s1, "{\"status\":\"PUBLISHED\"}");
        publishItem(published, "{\"status\":\"PUBLISHED\"}");
        publishItem(scheduledFuture, "{\"status\":\"SCHEDULED\",\"publishAt\":\"" + now.plus(2, ChronoUnit.DAYS) + "\"}");
        publishItem(inDraftSection, "{\"status\":\"PUBLISHED\"}");
        // programada con fecha ya llegada: se fuerza en la base (la API solo acepta fechas futuras)
        run("UPDATE course_item SET status = 'SCHEDULED', publish_at = now() - interval '1 hour' WHERE id = '" + scheduledPast + "'");

        Map<UUID, Boolean> live = new java.util.HashMap<>();
        TenantContext.runAs(t.tenantId(), () -> source.columns(courseId, Instant.now())).forEach(c -> live.put(c.itemId(), c.live()));
        assertThat(live).containsEntry(published, true).containsEntry(scheduledPast, true)
                .containsEntry(draft, false).containsEntry(scheduledFuture, false).containsEntry(inDraftSection, false);
    }

    @Test
    void cellsDeriveTheFourStatesFromOneBatchQuery() {
        UUID graded = assignment(s1, "Calificada", "10", null, null);
        UUID submitted = assignment(s1, "Entregada", "10", null, null);
        UUID missed = assignment(s1, "Vencida", "10", yesterday.minusSeconds(60), yesterday);
        UUID pending = assignment(s1, "Abierta", "10", yesterday, tomorrow);
        UUID undated = assignment(s2, "Sin fechas", "10", null, null);
        UUID dueOnly = assignment(s2, "Solo plazo", "10", yesterday, null);
        submit(graded, ana, "8.5", "Bien");
        submit(submitted, ana, null, null);
        submit(graded, beto, "4", null);

        Mockito.clearInvocations(jdbcSpy);
        Map<UUID, Map<UUID, ActivityCell>> cells = TenantContext.runAs(t.tenantId(), () -> source.cells(courseId, List.of(ana, beto), now));
        // cada sentencia pasa por query(PreparedStatementCreator, PreparedStatementSetter, ResultSetExtractor), el punto común de las demás sobrecargas
        long statements = Mockito.mockingDetails(jdbcSpy).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("query") && i.getMethod().getParameterCount() == 3).count();
        assertThat(statements).as("una sola consulta para todo el lote").isEqualTo(1);

        assertThat(cells).containsOnlyKeys(ana, beto);
        assertThat(cells.get(ana)).hasSize(6);
        ActivityCell g = cells.get(ana).get(graded);
        assertThat(g.state()).isEqualTo(State.GRADED);
        assertThat(g.points()).isEqualByComparingTo("8.5");
        assertThat(g.feedback()).isEqualTo("Bien");
        assertThat(g.gradedAt()).isNotNull();
        ActivityCell s = cells.get(ana).get(submitted);
        assertThat(s.state()).isEqualTo(State.SUBMITTED);
        assertThat(s.points()).isNull();
        assertThat(s.gradedAt()).isNull();
        assertThat(cells.get(ana).get(missed).state()).isEqualTo(State.MISSED);
        assertThat(cells.get(ana).get(dueOnly).state()).isEqualTo(State.MISSED);      // sin cutoff, cierra el plazo
        assertThat(cells.get(ana).get(pending).state()).isEqualTo(State.PENDING);
        assertThat(cells.get(ana).get(undated).state()).isEqualTo(State.PENDING);     // sin fechas nunca es MISSED
        assertThat(cells.get(beto).get(graded).points()).isEqualByComparingTo("4");
        assertThat(cells.get(beto).get(submitted).state()).isEqualTo(State.PENDING);
        assertThat(cells.get(beto).get(missed).state()).isEqualTo(State.MISSED);
    }

    @Test
    void emptyUsersGiveAnEmptyMap() {
        assignment(s1, "Una", "10", null, null);
        assertThat(TenantContext.runAs(t.tenantId(), () -> source.cells(courseId, List.of(), now))).isEmpty();
    }

    @Test
    void returningAGradedSubmissionPublishesAssignmentReturned() {
        UUID item = assignment(s1, "Devolver", "10", null, null);
        submit(item, ana, "6", "Mejóralo");
        events.clear();
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId + "/assignments/" + item + "/submissions/" + ana + "/grade")).hasStatusOk();
        List<AssignmentReturned> returned = events.stream(AssignmentReturned.class).toList();
        assertThat(returned).hasSize(1);
        AssignmentReturned ev = returned.get(0);
        assertThat(ev.courseId()).isEqualTo(courseId);
        assertThat(ev.itemId()).isEqualTo(item);
        assertThat(ev.userId()).isEqualTo(ana);
        assertThat(ev.at()).isNotNull();
    }

    // ---- ayudas

    private UUID section(String title) {
        return UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"" + title + "\"}"), "$.id"));
    }

    private void publishSection(UUID id, String body) { assertThat(api.put(admin, "/api/tenant/sections/" + id + "/publication", body)).hasStatusOk(); }

    private void publishItem(UUID id, String body) { assertThat(api.put(admin, "/api/tenant/items/" + id + "/publication", body)).hasStatusOk(); }

    private UUID assignment(UUID sectionId, String title, String points, Instant due, Instant cutoff) {
        var principal = new AuthenticatedPrincipal(t.adminUserId(), t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        UUID item = TenantContext.runAs(t.tenantId(), () -> materials.createActivityItem(courseId, sectionId, title, ItemKind.ASSIGNMENT));
        TenantContext.runAs(t.tenantId(), () -> store.insert(new Config(item, courseId, "Consigna", true, true, false, 3, 1024L, 200,
                null, due, cutoff, new BigDecimal(points))));
        return item;
    }

    private void submit(UUID item, UUID user, String points, String feedback) {
        run("INSERT INTO assignment_submission(id, tenant_id, item_id, user_id, submitted_at, updated_at, points, feedback, graded_at) VALUES ('"
                + UUID.randomUUID() + "', '" + t.tenantId() + "', '" + item + "', '" + user + "', now(), now(), "
                + (points == null ? "NULL, NULL, NULL" : points + "::numeric, " + (feedback == null ? "NULL" : "'" + feedback + "'") + ", now()") + ")");
    }

    private void run(String sql) {
        new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.support.JdbcTransactionManager(dataSource))
                .executeWithoutResult(st -> {
                    var jdbc = new JdbcTemplate(dataSource);
                    jdbc.execute("SELECT set_config('app.tenant_id', '" + t.tenantId() + "', true)");
                    jdbc.execute(sql);
                });
    }
}
