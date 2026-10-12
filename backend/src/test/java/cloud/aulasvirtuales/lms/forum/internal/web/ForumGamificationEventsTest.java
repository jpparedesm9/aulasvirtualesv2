package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.forum.ActivityPostPublished;
import cloud.aulasvirtuales.lms.forum.AnswerAccepted;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * El foro publica, sin conocer a quien los consume, los hechos de participación ({@link ActivityPostPublished}) y de respuesta
 * aceptada ({@link AnswerAccepted}); se prueban por los endpoints reales. El límite de {@code onTime} se fija con un disparador de
 * prueba que, tras insertar el mensaje, mueve {@code due_at} a {@code created_at + desplazamiento} (el momento real de creación lo
 * decide la base de datos).
 */
@RecordApplicationEvents
class ForumGamificationEventsTest extends ForumFlowSupport {

    @Autowired ApplicationEvents events;
    @Autowired Environment env;

    @BeforeEach
    @AfterEach
    void dropTrigger() {   // también antes: si una ejecución anterior murió, se autorrepara
        superuser("DROP TRIGGER IF EXISTS forum_gamif_events_due ON forum_post", "DROP FUNCTION IF EXISTS forum_gamif_events_due()");
    }

    private String space(String spaceId) { return forum() + "/spaces/" + spaceId; }

    /** Actividad OPEN creada por la docente (ítem publicado) con la fecha de entrega y la opción de respuesta aceptada dadas. */
    private String activityWith(String dueAtJson, boolean acceptAnswers, String policy) {
        var section = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Unidad\"}");
        assertThat(section).hasStatus(201);
        String sectionId = TenantApi.json(section, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        var created = api.post(teacher, forum() + "/activities",
                "{\"sectionId\":\"%s\",\"title\":\"Debate\",\"prompt\":\"Consigna\",\"policy\":\"%s\",\"acceptAnswers\":%s,\"dueAt\":%s}"
                        .formatted(sectionId, policy, acceptAnswers, dueAtJson));
        assertThat(created).hasStatus(201);
        assertThat(api.put(teacher, "/api/tenant/items/" + TenantApi.json(created, "$.itemId") + "/publication",
                "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return TenantApi.json(created, "$.spaceId");
    }

    private String inAMonth() { return "\"" + java.time.Instant.now().plus(java.time.Duration.ofDays(30)) + "\""; }

    private MvcTestResult topicIn(String token, String sp, String title) {
        return api.post(token, space(sp) + "/topics",
                "{\"category\":\"QUESTIONS\",\"title\":\"%s\",\"body\":\"Cuerpo\",\"attachmentIds\":[]}".formatted(title));
    }

    private MvcTestResult replyIn(String token, String sp, String topic, String parent) {
        return api.post(token, space(sp) + "/topics/" + topic + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"Respuesta\",\"attachmentIds\":[]}".formatted(parent));
    }

    private String rootOf(String sp, String topic) {
        return TenantApi.json(api.get(teacher, space(sp) + "/topics/" + topic), "$.posts[0].id");
    }

    private MvcTestResult accept(String token, String sp, String topic, String postId) {
        return api.put(token, space(sp) + "/topics/" + topic + "/accepted", "{\"postId\":\"%s\"}".formatted(postId));
    }

    private List<ActivityPostPublished> posted() { return events.stream(ActivityPostPublished.class).toList(); }

    private List<AnswerAccepted> accepted() { return events.stream(AnswerAccepted.class).toList(); }

    /** Tras cada INSERT en forum_post, {@code due_at} de su actividad pasa a {@code created_at + micros µs}. */
    private void dueAtCreatedAtPlus(long micros) {
        superuser("""
                CREATE FUNCTION forum_gamif_events_due() RETURNS trigger LANGUAGE plpgsql AS $f$
                BEGIN
                  UPDATE forum_activity SET due_at = NEW.created_at + interval '1 microsecond' * %d
                   WHERE space_id = (SELECT space_id FROM forum_topic WHERE id = NEW.topic_id);
                  RETURN NEW;
                END $f$""".formatted(micros),
                "CREATE TRIGGER forum_gamif_events_due AFTER INSERT ON forum_post FOR EACH ROW EXECUTE FUNCTION forum_gamif_events_due()");
    }

    private void superuser(String... statements) {
        try (Connection c = DriverManager.getConnection(env.getProperty("spring.flyway.url"), env.getProperty("spring.flyway.user"),
                env.getProperty("spring.flyway.password")); Statement s = c.createStatement()) {
            for (String sql : statements) s.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- ActivityPostPublished

    @Test
    void topicInActivityPublishesPostEvent() {
        String sp = activityWith(inAMonth(), false, "OPEN");
        var r = topicIn(student, sp, "Mi aporte");
        assertThat(r).hasStatus(201);
        String root = rootOf(sp, TenantApi.json(r, "$.topic.id"));

        assertThat(posted()).singleElement().satisfies(e -> {
            assertThat(e.userId()).isEqualTo(studentId);
            assertThat(e.courseId()).isEqualTo(UUID.fromString(courseId));
            assertThat(e.spaceId()).isEqualTo(UUID.fromString(sp));
            assertThat(e.postId()).isEqualTo(UUID.fromString(root));
            assertThat(e.onTime()).isTrue();
        });
    }

    @Test
    void replyInActivityPublishesPostEvent() {
        String sp = activityWith(inAMonth(), false, "OPEN");
        String topic = TenantApi.json(topicIn(student, sp, "Duda"), "$.topic.id");
        var reply = replyIn(student2, sp, topic, rootOf(sp, topic));
        assertThat(reply).hasStatus(201);

        assertThat(posted()).hasSize(2);
        assertThat(posted().getLast()).satisfies(e -> {
            assertThat(e.userId()).isEqualTo(student2Id);
            assertThat(e.postId()).isEqualTo(UUID.fromString(TenantApi.json(reply, "$.id")));
            assertThat(e.spaceId()).isEqualTo(UUID.fromString(sp));
            assertThat(e.onTime()).isTrue();
        });
    }

    @Test
    void wallPostPublishesNothing() {
        String topic = topic(student, "GENERAL", "En el muro");
        replyOk(student2, topic, rootPost(student, topic), "Respuesta en el muro");
        assertThat(posted()).isEmpty();
    }

    @Test
    void moderatorPostPublishesNothing() {
        String sp = activityWith(inAMonth(), false, "OPEN");
        String topic = TenantApi.json(topicIn(teacher, sp, "Aviso docente"), "$.topic.id");
        assertThat(replyIn(teacher, sp, topic, rootOf(sp, topic))).hasStatus(201);
        assertThat(posted()).isEmpty();
    }

    /** Crea (tema) o responde con el disparador fijado en {@code micros} y devuelve el {@code onTime} publicado. */
    private boolean onTimeAt(long micros, boolean viaReply) {
        String sp = activityWith(inAMonth(), false, "OPEN");
        String topic = TenantApi.json(topicIn(student2, sp, "Base"), "$.topic.id");
        String root = rootOf(sp, topic);
        dueAtCreatedAtPlus(micros);
        events.clear();
        if (viaReply) assertThat(replyIn(student, sp, topic, root)).hasStatus(201);
        else assertThat(topicIn(student, sp, "Prueba")).hasStatus(201);
        dropTrigger();
        return posted().stream().reduce((a, b) -> b).orElseThrow().onTime();
    }

    @Test
    void onTimeIsTrueUntilDueAtInclusive() {
        for (boolean viaReply : new boolean[] {false, true}) {
            assertThat(onTimeAt(0, viaReply)).as("created_at == due_at (reply=%s)", viaReply).isTrue();
            assertThat(onTimeAt(1, viaReply)).as("created_at = due_at - 1µs (reply=%s)", viaReply).isTrue();
            assertThat(onTimeAt(-1, viaReply)).as("created_at = due_at + 1µs (reply=%s)", viaReply).isFalse();
        }
    }

    @Test
    void noDueDateMeansNotOnTime() {
        String sp = activityWith("null", false, "OPEN");
        assertThat(topicIn(student, sp, "Sin plazo")).hasStatus(201);
        assertThat(posted()).singleElement().extracting(ActivityPostPublished::onTime).isEqualTo(false);
    }

    // ---------------------------------------------------------------- AnswerAccepted

    @Test
    void acceptingPublishesAnswerAccepted() {
        String sp = activityWith("null", true, "OPEN");
        String topic = TenantApi.json(topicIn(student, sp, "Duda"), "$.topic.id");
        String reply = TenantApi.json(replyIn(student2, sp, topic, rootOf(sp, topic)), "$.id");

        assertThat(accept(student, sp, topic, reply)).hasStatusOk();

        assertThat(accepted()).singleElement().isEqualTo(
                new AnswerAccepted(student2Id, studentId, UUID.fromString(courseId), UUID.fromString(sp), UUID.fromString(reply)));
    }

    @Test
    void acceptingTheAlreadyAcceptedPostPublishesNothing() {
        String sp = activityWith("null", true, "OPEN");
        String topic = TenantApi.json(topicIn(student, sp, "Duda"), "$.topic.id");
        String reply = TenantApi.json(replyIn(student2, sp, topic, rootOf(sp, topic)), "$.id");
        assertThat(accept(student, sp, topic, reply)).hasStatusOk();
        assertThat(accept(teacher, sp, topic, reply)).hasStatusOk();   // idempotente: la marca no cambia
        assertThat(accepted()).hasSize(1);
    }

    @Test
    void acceptingAModeratorsAnswerPublishesNothing() {
        String sp = activityWith("null", true, "OPEN");
        String topic = TenantApi.json(topicIn(student, sp, "Duda"), "$.topic.id");
        String teacherReply = TenantApi.json(replyIn(teacher, sp, topic, rootOf(sp, topic)), "$.id");

        assertThat(accept(student, sp, topic, teacherReply)).hasStatusOk();
        assertThat(accepted()).isEmpty();
    }

    @Test
    void acceptedPostWithDeletedAuthorPublishesNothing() {
        String sp = activityWith("null", true, "OPEN");
        String topic = TenantApi.json(topicIn(student, sp, "Duda"), "$.topic.id");
        String reply = TenantApi.json(replyIn(student2, sp, topic, rootOf(sp, topic)), "$.id");
        tenantSql(j -> j.update("UPDATE forum_post SET author_id = NULL WHERE id = ?::uuid", reply));

        assertThat(accept(student, sp, topic, reply)).hasStatusOk();
        assertThat(accepted()).isEmpty();
    }

    // ---------------------------------------------------------------- fallos

    @Test
    void eventsAreNotPublishedWhenTheRequestFails() {
        String sp = activityWith("null", false, "ONE_PER_STUDENT");
        String topic = TenantApi.json(topicIn(student, sp, "Primero"), "$.topic.id");
        String reply = TenantApi.json(replyIn(student2, sp, topic, rootOf(sp, topic)), "$.id");
        long before = posted().size();

        assertThat(topicIn(student, sp, "Segundo")).hasStatus(409);        // política: un tema por estudiante
        assertThat(accept(student, sp, topic, reply)).hasStatus(409);      // la actividad no admite respuesta aceptada
        assertThat(accept(student2, sp, topic, reply)).hasStatus(403);     // ni autor del tema ni moderador

        assertThat(posted()).hasSize((int) before);
        assertThat(accepted()).isEmpty();
    }
}
