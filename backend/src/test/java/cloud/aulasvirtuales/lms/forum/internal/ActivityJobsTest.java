package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.forum.ForumActivityFixture;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Avisos de plazo y cierre de las actividades (Task 11): recordatorio a los estudiantes sin participación dentro de la ventana
 * previa a {@code due_at}, aviso de cierre en {@code close_at}, ambos una sola vez y solo si la actividad está publicada.
 * Tope de correos en 2 para toda la clase (el comportamiento por usuario es el del módulo de avisos).
 */
@TestPropertySource(properties = "app.notifications.max-email-per-publish=2")
class ActivityJobsTest extends AbstractIntegrationTest {

    private static final String REMINDER = "forum.due-reminder";
    private static final String CLOSED = "forum.activity-closed";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired Materials materials;
    @Autowired ActivityStore activities;
    @Autowired ActivityJobs jobs;
    @Autowired RecordingEmailSender mail;
    @Autowired cloud.aulasvirtuales.lms.identity.UserAccounts accounts;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String teacher;
    UUID teacherId;
    UUID courseId;
    final List<UUID> studentIds = new java.util.ArrayList<>();
    final List<String> studentTokens = new java.util.ArrayList<>();
    Instant now;

    @BeforeEach
    void seed() {
        now = Instant.now();
        t = fixtures.provision("avs");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"AV1\",\"fullName\":\"Avisos\"}"), "$.id"));
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        enrol(teacherId, "teacher");
        for (String name : List.of("ana", "beto", "carla")) {
            UUID id = UUID.fromString(api.createUser(admin, name));
            enrol(id, "student");
            studentIds.add(id);
        }
        teacher = api.login("profe", "ClaveUser123");
        for (String name : List.of("ana", "beto", "carla")) studentTokens.add(api.login(name, "ClaveUser123"));
        mail.clear();   // altas y matrículas ya enviaron correos; solo interesan los del aviso
    }

    void enrol(UUID userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    ForumActivityFixture.Activity activity(String title) {
        return new ForumActivityFixture(api, materials, dataSource, t.tenantId()).create(courseId, teacherId, teacher, title);
    }

    /** Fija las fechas de la actividad (la API no deja escribir a destiempo, así que va por el almacén). */
    void dates(UUID spaceId, Instant due, Instant close) {
        TenantContext.runAs(t.tenantId(), () -> {
            ActivityStore.Row r = activities.findBySpace(spaceId).orElseThrow();
            activities.update(spaceId, r.prompt(), r.policy(), r.acceptAnswers(), due, close, now);
        });
    }

    void post(String token, UUID spaceId, String title) {
        assertThat(api.post(token, "/api/tenant/courses/" + courseId + "/forum/spaces/" + spaceId + "/topics",
                "{\"category\":\"QUESTIONS\",\"title\":\"%s\",\"body\":\"Cuerpo\",\"attachmentIds\":[]}".formatted(title))).hasStatus(201);
    }

    void tick(Instant at) { TenantContext.runAs(t.tenantId(), () -> jobs.tick(at)); }

    List<String> notices(String token, String type) {
        return TenantApi.json(api.get(token, "/api/tenant/notifications"), "$.items[?(@.type=='" + type + "')].link");
    }

    <T> T sql(java.util.function.Function<JdbcTemplate, T> work) {
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("SELECT set_config('app.tenant_id', '" + t.tenantId() + "', true)");
            return work.apply(jdbc);
        });
    }

    @Test
    void reminderGoesOnlyToStudentsWithoutParticipationOnce() {
        var act = activity("Debate");
        dates(act.spaceId(), now.plus(Duration.ofHours(10)), null);
        post(studentTokens.get(0), act.spaceId(), "Ya participé");

        tick(now);
        tick(now.plusSeconds(60));

        assertThat(notices(studentTokens.get(0), REMINDER)).isEmpty();
        String link = "/courses/" + courseId + "/community/activities/" + act.itemId();
        assertThat(notices(studentTokens.get(1), REMINDER)).containsExactly(link);
        assertThat(notices(studentTokens.get(2), REMINDER)).containsExactly(link);
        assertThat(notices(teacher, REMINDER)).isEmpty();
        assertThat(this.<Boolean>sql(j -> j.queryForObject("SELECT reminder_sent_at IS NOT NULL FROM forum_activity WHERE space_id = ?", Boolean.class, act.spaceId())))
                .isTrue();
    }

    @Test
    void reminderWaitsForTheWindow() {
        var act = activity("Lejana");
        dates(act.spaceId(), now.plus(Duration.ofHours(30)), null);
        tick(now);
        assertThat(notices(studentTokens.get(0), REMINDER)).isEmpty();
        tick(now.plus(Duration.ofHours(7)));   // 23 h antes
        assertThat(notices(studentTokens.get(0), REMINDER)).hasSize(1);
    }

    @Test
    void noReminderIfActivityNotPublished() {
        var act = activity("Borrador");
        dates(act.spaceId(), now.plus(Duration.ofHours(5)), null);
        assertThat(api.put(teacher, "/api/tenant/items/" + act.itemId() + "/publication", "{\"status\":\"DRAFT\"}")).hasStatusOk();

        tick(now);

        assertThat(notices(studentTokens.get(0), REMINDER)).isEmpty();
        assertThat(this.<Boolean>sql(j -> j.queryForObject("SELECT reminder_sent_at IS NULL FROM forum_activity WHERE space_id = ?", Boolean.class, act.spaceId())))
                .as("sin publicar no se marca: se avisará si se publica dentro de la ventana").isTrue();
    }

    @Test
    void noReminderAfterDue() {
        var act = activity("Vencida");
        dates(act.spaceId(), now.minusSeconds(1), null);
        tick(now);
        assertThat(notices(studentTokens.get(0), REMINDER)).isEmpty();
    }

    @Test
    void deletedPostIsNotParticipationButHiddenIs() {
        var act = activity("Borrados");
        dates(act.spaceId(), now.plus(Duration.ofHours(5)), null);
        post(studentTokens.get(0), act.spaceId(), "Será borrado");
        post(studentTokens.get(1), act.spaceId(), "Será oculto");
        sql(j -> j.update("UPDATE forum_post SET deleted_at = now() WHERE author_id = ?", studentIds.get(0)));
        sql(j -> j.update("UPDATE forum_post SET hidden_at = now() WHERE author_id = ?", studentIds.get(1)));

        tick(now);

        assertThat(notices(studentTokens.get(0), REMINDER)).hasSize(1);
        assertThat(notices(studentTokens.get(1), REMINDER)).isEmpty();
        assertThat(notices(studentTokens.get(2), REMINDER)).hasSize(1);
    }

    @Test
    void closedNoticeOnceAtClose() {
        var act = activity("Cierre");
        dates(act.spaceId(), null, now.plus(Duration.ofHours(1)));
        post(studentTokens.get(0), act.spaceId(), "A tiempo");

        tick(now);   // aún abierta
        assertThat(notices(studentTokens.get(1), CLOSED)).isEmpty();

        Instant closeAt = now.plus(Duration.ofHours(1));
        tick(closeAt);
        tick(closeAt.plusSeconds(900));

        assertThat(notices(studentTokens.get(0), CLOSED)).isEmpty();
        String link = "/courses/" + courseId + "/community/activities/" + act.itemId();
        assertThat(notices(studentTokens.get(1), CLOSED)).containsExactly(link);
        assertThat(notices(studentTokens.get(2), CLOSED)).containsExactly(link);
        assertThat(notices(teacher, CLOSED)).isEmpty();
    }

    @Test
    void noClosedNoticeIfNeverPublishedOrWithoutCloseDate() {
        var draft = activity("Nunca publicada");
        dates(draft.spaceId(), null, now.minusSeconds(5));
        assertThat(api.put(teacher, "/api/tenant/items/" + draft.itemId() + "/publication", "{\"status\":\"DRAFT\"}")).hasStatusOk();
        var open = activity("Sin cierre");
        dates(open.spaceId(), now.minusSeconds(5), null);

        tick(now);

        assertThat(notices(studentTokens.get(0), CLOSED)).isEmpty();
        assertThat(this.<Boolean>sql(j -> j.queryForObject("SELECT closed_notified_at IS NOT NULL FROM forum_activity WHERE space_id = ?",
                Boolean.class, draft.spaceId()))).as("cerrada sin publicar: se marca en silencio").isTrue();

        // publicarla después ya no avisa de un cierre que nadie vio
        assertThat(api.put(teacher, "/api/tenant/items/" + draft.itemId() + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        tick(now.plusSeconds(900));
        assertThat(notices(studentTokens.get(0), CLOSED)).isEmpty();
    }

    @Test
    void activityPublishedAfterCloseNeverSendsClosedNotice() {
        var act = activity("Publicada tarde");
        dates(act.spaceId(), null, now.minusSeconds(5));
        assertThat(api.put(teacher, "/api/tenant/items/" + act.itemId() + "/publication", "{\"status\":\"DRAFT\"}")).hasStatusOk();
        tick(now);
        assertThat(api.put(teacher, "/api/tenant/items/" + act.itemId() + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        tick(now.plusSeconds(900));
        tick(now.plusSeconds(1800));
        for (String token : studentTokens) assertThat(notices(token, CLOSED)).isEmpty();
    }

    /** ¿Está puesta la marca {@code column} ({@code reminder_sent_at} / {@code closed_notified_at}) de la actividad? */
    boolean stamp(UUID spaceId, String column) {
        return sql(j -> j.queryForObject("SELECT " + column + " IS NOT NULL FROM forum_activity WHERE space_id = ?", Boolean.class, spaceId));
    }

    @Test
    void activityCreatedWithPastDatesAndPublishedBeforeTickOwesNoNotice() {
        var section = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Pasada\"}");
        String sectionId = TenantApi.json(section, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        var created = api.post(teacher, "/api/tenant/courses/" + courseId + "/forum/activities", """
                {"sectionId":"%s","title":"Ya cerrada","prompt":"Consigna","policy":"OPEN","dueAt":"%s","closeAt":"%s"}"""
                .formatted(sectionId, now.minus(Duration.ofHours(2)), now.minus(Duration.ofHours(1))));
        assertThat(created).hasStatus(201);
        UUID spaceId = UUID.fromString(TenantApi.json(created, "$.spaceId"));
        String itemId = TenantApi.json(created, "$.itemId");
        // fechas ya pasadas al crear: ningún aviso queda pendiente de ellas
        assertThat(stamp(spaceId, "closed_notified_at")).isTrue();
        assertThat(stamp(spaceId, "reminder_sent_at")).isTrue();

        // se publica ANTES de la siguiente pasada: no avisa «Actividad cerrada» a quienes nunca la vieron abierta
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        tick(now.plusSeconds(60));
        for (String token : studentTokens) assertThat(notices(token, CLOSED)).isEmpty();
    }

    @Test
    void savingUnchangedDatesAfterANaturalCloseStillSendsTheClosedNotice() {
        var act = activity("Cierre natural");
        Instant due = now.minus(Duration.ofHours(2)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Instant close = now.minus(Duration.ofMinutes(5)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        // el cierre llegó solo (el tiempo pasó): sin marca y aún sin pasada del trabajo
        sql(j -> j.update("UPDATE forum_activity SET due_at = ?::timestamptz, close_at = ?::timestamptz WHERE space_id = ?",
                due.toString(), close.toString(), act.spaceId()));
        assertThat(stamp(act.spaceId(), "closed_notified_at")).isFalse();

        // la docente guarda otra cosa (el diálogo reenvía las mismas fechas) ANTES de la pasada
        assertThat(api.put(teacher, "/api/tenant/courses/" + courseId + "/forum/activities/" + act.spaceId(),
                "{\"title\":\"Cierre natural 2\",\"acceptAnswers\":true,\"dueAt\":\"%s\",\"closeAt\":\"%s\"}".formatted(due, close)))
                .hasStatusOk();
        assertThat(stamp(act.spaceId(), "closed_notified_at")).as("misma fecha: el aviso sigue pendiente").isFalse();

        tick(now);
        String link = "/courses/" + courseId + "/community/activities/" + act.itemId();
        for (String token : studentTokens) assertThat(notices(token, CLOSED)).containsExactly(link);
    }

    @Test
    void editingDatesIntoThePastStampsAndMovingThemBackKeepsTheStamp() {
        var act = activity("Editada");
        dates(act.spaceId(), now.plus(Duration.ofDays(3)), now.plus(Duration.ofDays(4)));
        assertThat(stamp(act.spaceId(), "closed_notified_at")).isFalse();
        assertThat(stamp(act.spaceId(), "reminder_sent_at")).isFalse();

        // la docente la cierra editando la fecha (por la API): se marca, no se avisa en la siguiente pasada
        assertThat(api.put(teacher, "/api/tenant/courses/" + courseId + "/forum/activities/" + act.spaceId(),
                "{\"dueAt\":\"%s\",\"closeAt\":\"%s\"}".formatted(now.minus(Duration.ofHours(2)), now.minus(Duration.ofHours(1)))))
                .hasStatusOk();
        assertThat(stamp(act.spaceId(), "closed_notified_at")).isTrue();
        assertThat(stamp(act.spaceId(), "reminder_sent_at")).isTrue();
        tick(now.plusSeconds(60));
        for (String token : studentTokens) assertThat(notices(token, CLOSED)).isEmpty();

        // Regla: al editar solo se MARCA (fecha <= ahora); una fecha nueva futura no borra la marca existente, así que reabrirla
        // no vuelve a avisar del cierre ni recuerda el plazo (nunca hay dos avisos del mismo tipo por actividad).
        dates(act.spaceId(), now.plus(Duration.ofHours(5)), now.plus(Duration.ofHours(6)));
        assertThat(stamp(act.spaceId(), "closed_notified_at")).isTrue();
        tick(now.plus(Duration.ofHours(6)));
        for (String token : studentTokens) {
            assertThat(notices(token, CLOSED)).isEmpty();
            assertThat(notices(token, REMINDER)).isEmpty();
        }
    }

    @Test
    void reminderRespectsEmailCapAndPreferences() {
        var act = activity("Preferencias");
        dates(act.spaceId(), now.plus(Duration.ofHours(5)), null);
        // beto lo silencia; carla solo campana; ana (modo por defecto ALL) recibe correo
        assertThat(api.put(studentTokens.get(1), "/api/tenant/notifications/preferences/types/" + REMINDER, "{\"mode\":\"NONE\"}")).hasStatus(204);
        assertThat(api.put(studentTokens.get(2), "/api/tenant/notifications/preferences/types/" + REMINDER, "{\"mode\":\"IN_APP\"}")).hasStatus(204);

        tick(now);

        assertThat(notices(studentTokens.get(0), REMINDER)).hasSize(1);
        assertThat(notices(studentTokens.get(1), REMINDER)).isEmpty();
        assertThat(notices(studentTokens.get(2), REMINDER)).hasSize(1);
        List<String> to = mail.sent().stream().map(EmailMessage::to).toList();
        String anaEmail = TenantContext.runAs(t.tenantId(), () -> accounts.findById(studentIds.get(0)).orElseThrow().email());
        assertThat(to).as("solo ana tiene correo").containsExactly(anaEmail);
    }

    @Test
    void reminderEmailCapStillCreatesEveryBellRow() {
        var act = activity("Tope");
        dates(act.spaceId(), now.plus(Duration.ofHours(5)), null);

        tick(now);

        for (String token : studentTokens) assertThat(notices(token, REMINDER)).hasSize(1);
        assertThat(mail.sent()).as("tope app.notifications.max-email-per-publish=2").hasSize(2);
    }

    @Test
    void noReminderOrClosingNoticeForAReadOnlyCourse() {
        var due = activity("Plazo");
        dates(due.spaceId(), now.plus(Duration.ofHours(5)), null);
        var closed = activity("Cerrada");
        dates(closed.spaceId(), null, now.plus(Duration.ofMinutes(30)));   // el cierre llega solo, con el periodo ya cerrado
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();

        Instant later = now.plus(Duration.ofHours(1));
        tick(later);

        for (String token : studentTokens) {
            assertThat(notices(token, REMINDER)).isEmpty();
            assertThat(notices(token, CLOSED)).isEmpty();
        }
        assertThat(stamp(due.spaceId(), "reminder_sent_at")).as("el recordatorio se salta sin marcar").isFalse();
        assertThat(stamp(closed.spaceId(), "closed_notified_at")).as("el cierre se marca en silencio").isTrue();

        // al reabrir el periodo: el recordatorio pendiente sale (su ventana sigue abierta); el aviso de cierre ya no
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"ACTIVE\"}")).hasStatusOk();
        tick(later.plusSeconds(60));
        for (String token : studentTokens) {
            assertThat(notices(token, REMINDER)).hasSize(1);
            assertThat(notices(token, CLOSED)).isEmpty();
        }
    }

    @Test
    void schedulerContinuesAfterOneTenantFails() {
        var act = activity("Dos tenants");
        dates(act.spaceId(), now.plus(Duration.ofHours(5)), null);
        TestFixtures.ProvisionedTenant broken = fixtures.provision("avb");
        TenantLookup tenants = mock(TenantLookup.class);
        when(tenants.activeTenantIds()).thenReturn(List.of(broken.tenantId(), t.tenantId()));
        ForumClock clock = mock(ForumClock.class);
        when(clock.now()).thenReturn(now);
        ActivityJobs flaky = spy(jobs);
        doThrow(new IllegalStateException("boom")).doCallRealMethod().when(flaky).tick(now);

        new ActivityScheduler(tenants, flaky, clock).tick();

        assertThat(notices(studentTokens.get(0), REMINDER)).as("el segundo tenant sí se procesa").hasSize(1);
    }
}
