package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * La fecha de cierre de la actividad (spec §6, Task 6): {@code writable = cursoEscribible && (close_at nulo || ahora < close_at)};
 * {@code due_at} nunca bloquea y solo marca «tarde» ({@link ActivityDeadlines#isLate}); la moderación de mantenimiento sigue
 * permitida. El reloj es el {@link ForumClock} del foro, que la prueba fija.
 */
class ForumActivityDeadlinesTest extends AbstractIntegrationTest {

    private static final Instant T0 = Instant.parse("2031-03-01T12:00:00Z");

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired SpaceStore spaces;
    @MockitoSpyBean ForumClock clock;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String teacher;
    String student;
    String student2;
    String courseId;
    final java.util.Map<String, String> items = new java.util.HashMap<>();

    @BeforeEach
    void seed() {
        doReturn(T0).when(clock).now();
        t = fixtures.provision("foro");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FOR1\",\"fullName\":\"Foro 1\"}"), "$.id");
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        UUID studentId = UUID.fromString(api.createUser(admin, "alumna"));
        UUID student2Id = UUID.fromString(api.createUser(admin, "alumno2"));
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        enrol(student2Id, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        student2 = api.login("alumno2", "ClaveUser123");
    }

    // ---------------------------------------------------------------- escritura y cierre

    @Test
    void writeBeforeCloseAllowed() {
        String space = activity(null, T0.plus(Duration.ofDays(1)));
        assertThat(info(student, space, "writable")).isEqualTo(true);
        assertThat(topic(student, space, "Antes del cierre")).hasStatus(201);
        doReturn(T0.plus(Duration.ofDays(1)).minusSeconds(1)).when(clock).now();
        assertThat(topic(student, space, "Un segundo antes")).hasStatus(201);
    }

    @Test
    void writeExactlyAtCloseIsReadOnly() {
        Instant close = T0.plus(Duration.ofDays(1));
        String space = activity(null, close);
        String topicId = TenantApi.json(topic(student, space, "Previo"), "$.topic.id");
        doReturn(close).when(clock).now();
        assertThat(topic(student, space, "En el límite")).hasStatus(409);
        assertThat(TenantApi.<String>json(topic(student, space, "En el límite"), "$.code")).isEqualTo("FORUM_READ_ONLY");
        assertThat(reply(student2, space, topicId)).hasStatus(409);
        // lo cerrado se puede seguir leyendo
        assertThat(api.get(student, space(space) + "/topics/" + topicId)).hasStatusOk();
    }

    @Test
    void moderationStillAllowedAfterClose() {
        Instant close = T0.plus(Duration.ofDays(1));
        String space = activity(null, close);
        String topicId = TenantApi.json(topic(student, space, "Tema"), "$.topic.id");
        String rootId = TenantApi.json(api.get(student, space(space) + "/topics/" + topicId), "$.posts[0].id");
        assertThat(api.post(student2, space(space) + "/posts/" + rootId + "/report", "{\"reason\":\"Fuera de tema\"}")).hasStatusOk();
        String reportId = TenantApi.json(api.get(teacher, space(space) + "/reports"), "$.items[0].id");

        doReturn(close.plusSeconds(1)).when(clock).now();

        // mantenimiento: ocultar, mostrar y resolver reportes siguen permitidos
        assertThat(api.get(teacher, space(space) + "/reports")).hasStatusOk();
        assertThat(api.post(teacher, space(space) + "/reports/" + reportId + "/resolve", "{\"resolution\":\"DISMISSED\"}"))
                .hasStatus(204);
        assertThat(api.post(teacher, space(space) + "/posts/" + rootId + "/hide", "{}")).hasStatusOk();
        assertThat(api.post(teacher, space(space) + "/posts/" + rootId + "/unhide", "{}")).hasStatusOk();
        // escrituras: fijar, cerrar, reportar, reaccionar, publicar y editar
        assertThat(api.put(teacher, space(space) + "/topics/" + topicId + "/pin", "{}")).hasStatus(409);
        assertThat(api.put(teacher, space(space) + "/topics/" + topicId + "/close", "{}")).hasStatus(409);
        assertThat(api.post(student2, space(space) + "/posts/" + rootId + "/report", "{\"reason\":\"Otra vez\"}")).hasStatus(409);
        assertThat(api.put(student2, space(space) + "/posts/" + rootId + "/reaction", "{\"kind\":\"LIKE\"}")).hasStatus(409);
        assertThat(reply(student2, space, topicId)).hasStatus(409);
        assertThat(api.put(student, space(space) + "/posts/" + rootId, "{\"body\":\"Editado\",\"attachmentIds\":[]}")).hasStatus(409);
    }

    @Test
    void dueDateDoesNotBlock() {
        Instant due = T0.plus(Duration.ofHours(1));
        String space = activity(due, T0.plus(Duration.ofDays(1)));
        doReturn(due.plus(Duration.ofHours(5))).when(clock).now();
        assertThat(info(student, space, "writable")).isEqualTo(true);
        assertThat(topic(student, space, "Entrega tardía")).hasStatus(201);
        assertThat(TenantApi.<String>json(byItem(student, space), "$.state")).isEqualTo("OVERDUE");
    }

    @Test
    void lateFlagOnlyAfterDue() {
        Instant due = T0.plus(Duration.ofHours(1));
        // función pura: el límite exacto no es tarde
        assertThat(ActivityDeadlines.isLate(due, due)).isFalse();
        assertThat(ActivityDeadlines.isLate(due.minusMillis(1), due)).isFalse();
        assertThat(ActivityDeadlines.isLate(due.plusMillis(1), due)).isTrue();
        assertThat(ActivityDeadlines.isLate(due.plusSeconds(3600), null)).isFalse();

        // en la vista del mensaje: según created_at del mensaje contra due_at de la actividad
        String space = activity(due, null);
        String onTime = TenantApi.json(topic(student, space, "A tiempo"), "$.topic.id");
        String exact = TenantApi.json(topic(student, space, "Justo"), "$.topic.id");
        String late = TenantApi.json(topic(student, space, "Tarde"), "$.topic.id");
        setCreatedAt(onTime, due.minusSeconds(60));
        setCreatedAt(exact, due);
        setCreatedAt(late, due.plusSeconds(1));
        assertThat(lateOf(onTime, space)).isEqualTo(false);
        assertThat(lateOf(exact, space)).isEqualTo(false);
        assertThat(lateOf(late, space)).isEqualTo(true);

        // sin due_at nunca es tarde, y el muro tampoco
        String noDue = activity(null, null);
        String t1 = TenantApi.json(topic(student, noDue, "Sin plazo"), "$.topic.id");
        setCreatedAt(t1, due.plus(Duration.ofDays(30)));
        assertThat(lateOf(t1, noDue)).isEqualTo(false);
        String wallTopic = TenantApi.json(api.post(student, forum() + "/topics",
                "{\"category\":\"GENERAL\",\"title\":\"Muro\",\"body\":\"Cuerpo\",\"attachmentIds\":[]}"), "$.topic.id");
        setCreatedAt(wallTopic, due.plus(Duration.ofDays(30)));
        assertThat(TenantApi.<Boolean>json(api.get(student, forum() + "/topics/" + wallTopic), "$.posts[0].late")).isFalse();
    }

    // ---------------------------------------------------------------- reglas del curso

    @Test
    void courseEndedStillWinsOverOpenActivity() {
        String space = activity(null, T0.plus(Duration.ofDays(30)));
        endCourse(T0.minus(Duration.ofHours(1)));
        assertThat(info(student, space, "writable")).isEqualTo(false);
        assertThat(topic(student, space, "Curso terminado")).hasStatus(409);
        // el estado coincide con el solo lectura (R13/M3): CLOSED aunque su plazo siga abierto
        assertThat(TenantApi.<String>json(byItem(student, space), "$.state")).isEqualTo("CLOSED");
    }

    @Test
    void reopeningSpaceDoesNotOverrideCloseAt() {
        Instant close = T0.plus(Duration.ofDays(1));
        String space = activity(null, close);
        endCourse(T0.minus(Duration.ofHours(1)));
        TenantContext.runAs(t.tenantId(), () -> {
            spaces.setSpaceReopened(UUID.fromString(space), true);
            return null;
        });
        // reabierto y antes del cierre: el curso terminado deja de bloquear
        assertThat(info(student, space, "writable")).isEqualTo(true);
        assertThat(topic(student, space, "Reabierta")).hasStatus(201);
        assertThat(TenantApi.<String>json(byItem(student, space), "$.state")).isEqualTo("OPEN");
        // pasado el cierre, reabrir no lo salva: close_at manda
        doReturn(close).when(clock).now();
        assertThat(info(student, space, "reopened")).isEqualTo(true);
        assertThat(info(student, space, "writable")).isEqualTo(false);
        assertThat(topic(student, space, "Tras el cierre")).hasStatus(409);
    }

    @Test
    void spaceInfoWritableFollowsClose() {
        Instant close = T0.plus(Duration.ofDays(1));
        String space = activity(null, close);
        assertThat(info(student, space, "writable")).isEqualTo(true);
        assertThat(info(teacher, space, "writable")).isEqualTo(true);
        doReturn(close.minusMillis(1)).when(clock).now();
        assertThat(info(student, space, "writable")).isEqualTo(true);
        doReturn(close).when(clock).now();
        assertThat(info(student, space, "writable")).isEqualTo(false);
        assertThat(info(teacher, space, "writable")).isEqualTo(false);
        assertThat(TenantApi.<String>json(byItem(student, space), "$.state")).isEqualTo("CLOSED");
        assertThat(TenantApi.<Boolean>json(byItem(student, space), "$.space.writable")).isFalse();
        // el muro del curso no cambia con el cierre de ninguna actividad
        assertThat(TenantApi.<Boolean>json(api.get(student, forum() + "/space"), "$.writable")).isTrue();
    }

    // ---------------------------------------------------------------- utilidades

    private String forum() { return "/api/tenant/courses/" + courseId + "/forum"; }

    private String activities() { return forum() + "/activities"; }

    private String space(String spaceId) { return forum() + "/spaces/" + spaceId; }

    private void enrol(UUID userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    /** Actividad OPEN creada por la docente por la ruta real, con su ítem publicado; devuelve el id del espacio. */
    private String activity(Instant dueAt, Instant closeAt) {
        var section = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Unidad\"}");
        assertThat(section).hasStatus(201);
        String sectionId = TenantApi.json(section, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        var created = api.post(teacher, activities(), """
                {"sectionId":"%s","title":"Debate","prompt":"Consigna","policy":"OPEN","acceptAnswers":false,"dueAt":%s,"closeAt":%s}"""
                .formatted(sectionId, str(dueAt), str(closeAt)));
        assertThat(created).hasStatus(201);
        String itemId = TenantApi.json(created, "$.itemId");
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        String spaceId = TenantApi.json(created, "$.spaceId");
        items.put(spaceId, itemId);
        return spaceId;
    }

    private MvcTestResult byItem(String token, String space) { return api.get(token, activities() + "/by-item/" + items.get(space)); }

    private MvcTestResult topic(String token, String space, String title) {
        return api.post(token, space(space) + "/topics",
                "{\"category\":\"GENERAL\",\"title\":\"%s\",\"body\":\"Cuerpo de %s\",\"attachmentIds\":[]}".formatted(title, title));
    }

    private MvcTestResult reply(String token, String space, String topicId) {
        String root = TenantApi.json(api.get(token, space(space) + "/topics/" + topicId), "$.posts[0].id");
        return api.post(token, space(space) + "/topics/" + topicId + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"Respuesta\",\"attachmentIds\":[]}".formatted(root));
    }

    private Object info(String token, String space, String field) {
        var r = api.get(token, space(space) + "/space");
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$." + field);
    }

    private Object lateOf(String topicId, String space) {
        var r = api.get(student, space(space) + "/topics/" + topicId);
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.posts[0].late");
    }

    private void endCourse(Instant endAt) {
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"endAt\":\"%s\"}".formatted(endAt))).hasStatusOk();
    }

    /** Fija created_at del mensaje raíz del tema (SQL con el rol de la aplicación y el tenant fijado). */
    private void setCreatedAt(String topicId, Instant at) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            jdbc.update("UPDATE forum_post SET created_at = ? WHERE topic_id = ?::uuid", java.sql.Timestamp.from(at), topicId);
        });
    }

    private static String str(Object v) { return v == null ? "null" : "\"" + v + "\""; }
}
