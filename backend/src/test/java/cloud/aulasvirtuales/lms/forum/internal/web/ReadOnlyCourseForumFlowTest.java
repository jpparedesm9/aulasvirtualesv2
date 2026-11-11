package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Un curso cuyo periodo está cerrado es de solo lectura también en el foro y en los comentarios de vídeo: nadie publica, responde,
 * edita, reacciona ni denuncia (409 {@code COURSE_READ_ONLY}, no {@code FORUM_READ_ONLY}); moderar (ocultar, restituir, resolver,
 * retirar) sigue; fijar, cerrar temas y reabrir el foro no. Las lecturas que escriben por dentro (crear el muro, marcar leído) siguen.
 */
class ReadOnlyCourseForumFlowTest extends ForumFlowSupport {

    private String period;

    /** Cierra el periodo del curso; todo el montaje (temas, actividades, vídeos) va antes. */
    private void close() {
        period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        status("CLOSED");
    }

    private void status(String status) {
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"%s\"}".formatted(status))).hasStatusOk();
    }

    private static void readOnly(MvcTestResult r) {
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
    }

    private void endCourse() {
        Instant end = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"endAt\":\"%s\"}".formatted(end))).hasStatusOk();
    }

    private String post(String id) { return forum() + "/posts/" + id; }

    private String topicPath(String id) { return forum() + "/topics/" + id; }

    private String spacePath(Object spaceId) { return forum() + "/spaces/" + spaceId; }

    private MvcTestResult space(String token) { return api.get(token, forum() + "/space"); }

    private int count(String sql, Object... args) {
        int[] out = new int[1];
        tenantSql(j -> out[0] = j.queryForObject(sql, Integer.class, args));
        return out[0];
    }

    @Test
    void nobodyPostsRepliesEditsReactsOrReportsInAReadOnlyCourse() {
        String topicId = topic(student, "GENERAL", "Antes del cierre");
        String root = rootPost(student, topicId);
        String teacherReply = replyOk(teacher, topicId, root, "Respuesta de la docente");
        assertThat(api.put(student2, post(root) + "/reaction", "{\"kind\":\"LIKE\"}")).hasStatusOk();
        close();

        for (String token : List.of(student, teacher)) {
            readOnly(createTopic(token, "GENERAL", "Nuevo", "Cuerpo", List.of()));
            readOnly(reply(token, topicId, root, "Otra", List.of()));
            readOnly(api.put(token, post(root) + "/reaction", "{\"kind\":\"LIKE\"}"));
            readOnly(api.post(token, post(teacherReply) + "/report", "{\"reason\":\"spam\"}"));
            readOnly(api.post(token, forum() + "/attachments", "{\"filename\":\"a.png\",\"contentType\":\"image/png\",\"sizeBytes\":3}"));
        }
        readOnly(api.put(student, post(root), "{\"body\":\"Editado\"}"));
        readOnly(api.put(teacher, post(teacherReply), "{\"body\":\"Editado\"}"));
        readOnly(api.delete(student2, post(root) + "/reaction"));
        readOnly(api.delete(student, post(root)));                                     // su autora no lo retira

        assertThat(TenantApi.<String>json(openTopic(student2, topicId), "$.posts[0].body")).isEqualTo("Cuerpo de Antes del cierre");
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = (SELECT space_id FROM forum_topic WHERE id = ?::uuid)", topicId))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM forum_report")).isZero();
        // los permisos se comprueban antes: quien no está matriculado sigue sin ver el foro
        assertThat(createTopic(outsider, "GENERAL", "Nuevo", "Cuerpo", List.of())).hasStatus(404);
    }

    @Test
    void videoCommentsAreClosedToo() {
        String itemId = visibleS3Video();
        var opened = api.get(student, forum() + "/video/by-item/" + itemId);
        assertThat(opened).hasStatusOk();
        String spaceId = TenantApi.json(opened, "$.spaceId");
        var c = api.post(student, spacePath(spaceId) + "/topics", "{\"body\":\"En el minuto 1\",\"videoSecond\":60}");
        assertThat(c).hasStatus(201);
        String commentId = TenantApi.json(c, "$.topic.id");
        String commentRoot = TenantApi.json(api.get(student, spacePath(spaceId) + "/topics/" + commentId), "$.posts[0].id");
        close();

        var after = api.get(student, forum() + "/video/by-item/" + itemId);
        assertThat(after).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(after, "$.writable")).isFalse();
        readOnly(api.post(student, spacePath(spaceId) + "/topics", "{\"body\":\"Otro\",\"videoSecond\":5}"));
        readOnly(api.post(teacher, spacePath(spaceId) + "/topics", "{\"body\":\"Otro\",\"videoSecond\":5}"));
        readOnly(api.post(student2, spacePath(spaceId) + "/topics/" + commentId + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"Respuesta\",\"attachmentIds\":[]}".formatted(commentRoot)));
        readOnly(api.put(student, spacePath(spaceId) + "/posts/" + commentRoot, "{\"body\":\"Editado\"}"));
        assertThat(api.get(student2, spacePath(spaceId) + "/topics")).hasStatusOk();
    }

    @Test
    void theSpaceSaysNotWritableAndWhy() {
        UUID activity = activitySpace("Debate");
        var before = space(admin);
        assertThat(TenantApi.<Boolean>json(before, "$.writable")).isTrue();
        assertThat(TenantApi.<Boolean>json(before, "$.courseReadOnly")).isFalse();
        close();

        for (String token : List.of(admin, teacher, student)) {
            var wall = space(token);
            assertThat(wall).hasStatusOk();
            assertThat(TenantApi.<Boolean>json(wall, "$.writable")).isFalse();
            assertThat(TenantApi.<Boolean>json(wall, "$.courseReadOnly")).isTrue();
            assertThat(TenantApi.<Boolean>json(wall, "$.canReopen")).isFalse();
            var act = api.get(token, spacePath(activity) + "/space");
            assertThat(TenantApi.<Boolean>json(act, "$.writable")).isFalse();
            assertThat(TenantApi.<Boolean>json(act, "$.courseReadOnly")).isTrue();
        }
        assertThat(TenantApi.<Boolean>json(space(admin), "$.canModerate")).isTrue();   // los permisos de moderar no se rebajan

        status("ACTIVE");
        var reopened = space(admin);
        assertThat(TenantApi.<Boolean>json(reopened, "$.writable")).isTrue();
        assertThat(TenantApi.<Boolean>json(reopened, "$.courseReadOnly")).isFalse();
    }

    @Test
    void reopeningTheForumIsRefusedAndAnEarlierReopeningDoesNotCount() {
        endCourse();
        assertThat(api.put(admin, forum() + "/reopen", "{}")).hasStatus(204);
        assertThat(TenantApi.<Boolean>json(space(admin), "$.writable")).isTrue();
        close();

        var s = space(admin);
        assertThat(TenantApi.<Boolean>json(s, "$.writable")).isFalse();
        assertThat(TenantApi.<Boolean>json(s, "$.reopened")).isTrue();
        assertThat(TenantApi.<Boolean>json(s, "$.canReopen")).isFalse();
        readOnly(createTopic(student, "GENERAL", "Nuevo", "Cuerpo", List.of()));
        readOnly(api.put(admin, forum() + "/reopen", "{}"));
        readOnly(api.delete(admin, forum() + "/reopen"));
        assertThat(api.put(teacher, forum() + "/reopen", "{}")).hasStatus(403);          // sin forum:reopen, el 403 de siempre
        assertThat(api.put(outsider, forum() + "/reopen", "{}")).hasStatus(404);

        status("ACTIVE");                                                               // la reapertura del foro vuelve a contar
        assertThat(TenantApi.<Boolean>json(space(admin), "$.writable")).isTrue();
        assertThat(createTopic(student, "GENERAL", "Nuevo", "Cuerpo", List.of())).hasStatus(201);
    }

    @Test
    void moderatorsStillHideUnhideAndResolveReports() {
        String topicId = topic(student, "GENERAL", "Tema");
        String root = rootPost(student, topicId);
        String child = replyOk(student2, topicId, root, "Insulto");
        String other = replyOk(student2, topicId, root, "Otro");
        assertThat(api.post(student, post(child) + "/report", "{\"reason\":\"insulta\"}")).hasStatusOk();
        close();

        var queue = api.get(teacher, forum() + "/reports");
        assertThat(queue).hasStatusOk();
        String reportId = TenantApi.json(queue, "$.items[0].id");
        assertThat(api.post(teacher, forum() + "/reports/" + reportId + "/resolve", "{\"resolution\":\"HIDDEN\"}")).hasStatus(204);
        assertThat(count("SELECT count(*) FROM forum_post WHERE id = ?::uuid AND hidden_at IS NOT NULL", child)).isEqualTo(1);
        assertThat(api.post(teacher, post(child) + "/unhide", "{}")).hasStatusOk();
        assertThat(api.post(teacher, post(root) + "/hide", "{}")).hasStatusOk();
        assertThat(count("SELECT count(*) FROM forum_post WHERE hidden_at IS NOT NULL AND id IN (?::uuid, ?::uuid)", child, root))
                .isEqualTo(1);
        assertThat(api.delete(teacher, post(other))).hasStatus(204);                     // quien modera sigue retirando
        assertThat(count("SELECT count(*) FROM forum_post WHERE id = ?::uuid", other)).isZero();
    }

    @Test
    void pinningAndClosingATopicAreRefused() {
        String topicId = topic(student, "GENERAL", "Tema");
        close();

        readOnly(api.put(teacher, topicPath(topicId) + "/pin", "{}"));
        readOnly(api.delete(teacher, topicPath(topicId) + "/pin"));
        readOnly(api.put(teacher, topicPath(topicId) + "/close", "{}"));
        readOnly(api.delete(teacher, topicPath(topicId) + "/close"));
        assertThat(api.put(student, topicPath(topicId) + "/pin", "{}")).hasStatus(403);  // el permiso va antes
        assertThat(api.put(student, topicPath(topicId) + "/close", "{}")).hasStatus(403);
        assertThat(wallField(teacher, topicId, "pinned")).isEqualTo(false);
    }

    @Test
    void openingTheForumForTheFirstTimeAndReadingATopicWork() {
        UUID activity = activitySpace("Debate");
        var t = api.post(student, spacePath(activity) + "/topics",
                "{\"category\":\"QUESTIONS\",\"title\":\"Duda\",\"body\":\"Cuerpo\",\"attachmentIds\":[]}");
        assertThat(t).hasStatus(201);
        String topicId = TenantApi.json(t, "$.topic.id");
        assertThat(count("SELECT count(*) FROM forum_space WHERE course_id = ?::uuid AND kind = 'WALL'", courseId)).isZero();
        close();

        assertThat(listTopics(student, "")).hasStatusOk();                              // crea el muro
        assertThat(space(student2)).hasStatusOk();
        assertThat(count("SELECT count(*) FROM forum_space WHERE course_id = ?::uuid AND kind = 'WALL'", courseId)).isEqualTo(1);
        assertThat(api.get(student2, spacePath(activity) + "/topics/" + topicId)).hasStatusOk();   // marca leído
        assertThat(count("SELECT count(*) FROM forum_read WHERE topic_id = ?::uuid AND user_id = ?", topicId, student2Id)).isEqualTo(1);
    }

    @Test
    void theParticipationReportIsStillDownloaded() {
        UUID activity = activitySpace("Debate");
        close();

        String report = forum() + "/activities/" + activity + "/participation";
        assertThat(api.get(teacher, report)).hasStatusOk();
        assertThat(api.get(teacher, report + ".csv")).hasStatusOk();
    }

    @Test
    void anActivityForumCannotBeCreatedOrEdited() {
        var act = activity("Debate");
        String activities = forum() + "/activities";
        close();

        readOnly(api.post(teacher, activities,
                "{\"sectionId\":\"%s\",\"title\":\"Nueva\",\"prompt\":\"Consigna\",\"policy\":\"OPEN\"}".formatted(act.sectionId())));
        readOnly(api.put(teacher, activities + "/" + act.spaceId(), "{\"title\":\"Renombrada\"}"));
        readOnly(api.put(teacher, activities + "/" + act.spaceId(), "{\"dueAt\":\"2030-01-01T10:00:00Z\",\"closeAt\":\"2030-01-02T10:00:00Z\"}"));
        readOnly(api.put(teacher, activities + "/" + act.spaceId(), "{\"policy\":\"ONE_PER_STUDENT\"}"));
        readOnly(api.put(teacher, activities + "/" + act.spaceId(), "{\"prompt\":\"Otra consigna\"}"));
        assertThat(api.put(student, activities + "/" + act.spaceId(), "{\"prompt\":\"Hackeo\"}")).hasStatus(403);   // el permiso va antes
        assertThat(api.post(student, activities,
                "{\"sectionId\":\"%s\",\"title\":\"Nueva\",\"prompt\":\"Consigna\",\"policy\":\"OPEN\"}".formatted(act.sectionId()))).hasStatus(403);

        var view = api.get(teacher, activities + "/by-item/" + act.itemId());
        assertThat(view).hasStatusOk();
        assertThat(TenantApi.<String>json(view, "$.prompt")).isEqualTo("Consigna de Debate");
        assertThat(TenantApi.<String>json(view, "$.policy")).isEqualTo("OPEN");
        assertThat(TenantApi.<Object>json(view, "$.dueAt")).isNull();
    }

    @Test
    void aCourseEndedButWithoutClosedPeriodStillAnswersForumReadOnly() {
        String topicId = topic(student, "GENERAL", "Tema");
        endCourse();
        period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"En curso\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        status("ACTIVE");

        assertThat(createTopic(student, "GENERAL", "Nuevo", "Cuerpo", List.of())).hasStatus(409).bodyJson()
                .extractingPath("$.code").isEqualTo("FORUM_READ_ONLY");
        assertThat(api.put(teacher, topicPath(topicId) + "/pin", "{}")).hasStatus(409).bodyJson()
                .extractingPath("$.code").isEqualTo("FORUM_READ_ONLY");
        var s = space(admin);
        assertThat(TenantApi.<Boolean>json(s, "$.writable")).isFalse();
        assertThat(TenantApi.<Boolean>json(s, "$.courseReadOnly")).isFalse();
        assertThat(TenantApi.<Boolean>json(s, "$.canReopen")).isTrue();
        assertThat(api.put(admin, forum() + "/reopen", "{}")).hasStatus(204);
        assertThat(createTopic(student, "GENERAL", "Nuevo", "Cuerpo", List.of())).hasStatus(201);
    }
}
