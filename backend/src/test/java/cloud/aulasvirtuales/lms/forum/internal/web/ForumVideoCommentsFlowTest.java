package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.forum.ActivityPostPublished;
import cloud.aulasvirtuales.lms.forum.AnswerAccepted;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Comentarios anclados a un segundo del vídeo (Task 4, spec §5–§6) por los endpoints reales del motor: creación con
 * {@code {body, videoSecond}}, título y categoría fijados por el servidor, orden {@code video_second, created_at, id} con su cursor
 * propio, resumen con {@code videoSecond}, aviso de respuesta con enlace al ítem y al segundo, y sin eventos de gamificación. Los
 * conteos se acotan siempre al espacio propio.
 */
@RecordApplicationEvents
class ForumVideoCommentsFlowTest extends ForumFlowSupport {

    @Autowired ApplicationEvents events;

    private String space(String spaceId) { return forum() + "/spaces/" + spaceId; }

    /** Abre (crea) el espacio de comentarios del vídeo como la alumna y devuelve su id. */
    private String videoSpace(String itemId) {
        var r = api.get(student, forum() + "/video/by-item/" + itemId);
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.spaceId");
    }

    private MvcTestResult post(String token, String spaceId, String json) { return api.post(token, space(spaceId) + "/topics", json); }

    private MvcTestResult comment(String token, String spaceId, Object second, String body) {
        return post(token, spaceId, "{\"body\":\"%s\",\"videoSecond\":%s}".formatted(body, second));
    }

    private String commentOk(String token, String spaceId, int second, String body) {
        var r = comment(token, spaceId, second, body);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.topic.id");
    }

    private MvcTestResult list(String token, String spaceId, String query) { return api.get(token, space(spaceId) + "/topics" + query); }

    private int topicsIn(String spaceId) {
        int[] out = new int[1];
        tenantSql(j -> out[0] = j.queryForObject("SELECT count(*) FROM forum_topic WHERE space_id = ?::uuid", Integer.class,
                UUID.fromString(spaceId)));
        return out[0];
    }

    private void declaredDuration(String itemId, int seconds) {
        tenantSql(j -> j.update("UPDATE media_video SET duration_seconds = ? WHERE id = (SELECT video_id FROM course_item WHERE id = ?::uuid)",
                seconds, itemId));
    }

    private static String b64(String plain) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
    }

    /** Todos los ids de un espacio recorriendo páginas de {@code size} con el cursor. */
    private List<String> walk(String token, String base, int size) {
        List<String> ids = new ArrayList<>();
        String cursor = null;
        for (int guard = 0; guard < 50; guard++) {
            var r = api.get(token, base + "?limit=" + size + (cursor == null ? "" : "&cursor=" + cursor));
            assertThat(r).hasStatusOk();
            ids.addAll(TenantApi.<List<String>>json(r, "$.items[*].id"));
            cursor = TenantApi.json(r, "$.nextCursor");
            if (cursor == null) return ids;
        }
        throw new AssertionError("la paginación no termina");
    }

    // ---------------------------------------------------------------- crear

    @Test
    void studentCreatesCommentAtASecond() {
        String item = visibleS3Video();
        String sp = videoSpace(item);
        var r = comment(student, sp, 222, "Aquí no entiendo la fórmula");
        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<Integer>json(r, "$.topic.videoSecond")).isEqualTo(222);
        assertThat(TenantApi.<String>json(r, "$.posts[0].body")).isEqualTo("Aquí no entiendo la fórmula");
        assertThat(TenantApi.<String>json(r, "$.topic.author.id")).isEqualTo(studentId.toString());
        String topicId = TenantApi.json(r, "$.topic.id");
        tenantSql(j -> assertThat(j.queryForObject("SELECT video_second FROM forum_topic WHERE id = ?::uuid AND space_id = ?::uuid",
                Integer.class, topicId, sp)).isEqualTo(222));
        assertThat(api.get(student2, space(sp) + "/topics/" + topicId)).hasStatusOk();
    }

    @Test
    void titleAndCategoryAreFixed() {
        String item = visibleS3Video();
        String sp = videoSpace(item);
        var a = comment(student, sp, 222, "uno");
        assertThat(TenantApi.<String>json(a, "$.topic.title")).isEqualTo("3:42");
        assertThat(TenantApi.<String>json(a, "$.topic.category")).isEqualTo("GENERAL");
        var b = comment(teacher, sp, 3725, "dos");
        assertThat(TenantApi.<String>json(b, "$.topic.title")).isEqualTo("1:02:05");
        assertThat(TenantApi.<String>json(b, "$.topic.category")).isEqualTo("GENERAL");
        tenantSql(j -> assertThat(j.queryForList("SELECT title || '/' || category FROM forum_topic WHERE space_id = ?::uuid ORDER BY video_second",
                String.class, UUID.fromString(sp))).containsExactly("3:42/GENERAL", "1:02:05/GENERAL"));
    }

    @Test
    void missingSecondIs422() {
        String sp = videoSpace(visibleS3Video());
        assertThat(post(student, sp, "{\"body\":\"sin segundo\"}")).hasStatus(422);
        assertThat(post(student, sp, "{\"body\":\"nulo\",\"videoSecond\":null}")).hasStatus(422);
        // no numérico o no entero: 422 (nunca 400 ni 500)
        for (String bad : List.of("\"12\"", "\"abc\"", "1.5", "12.0", "1e2", "true", "[1]", "{\"s\":1}", "99999999999",
                "123456789012345678901234567890")) {
            assertThat(post(student, sp, "{\"body\":\"x\",\"videoSecond\":%s}".formatted(bad))).as(bad).hasStatus(422);
        }
        assertThat(comment(student, sp, 10, "")).hasStatus(422);   // el cuerpo sigue siendo obligatorio
        assertThat(topicsIn(sp)).isZero();
    }

    @Test
    void secondBoundaries() {
        String sp = videoSpace(visibleS3Video());
        assertThat(comment(student, sp, -1, "x")).hasStatus(422);
        assertThat(comment(student, sp, 86400, "x")).hasStatus(422);
        assertThat(topicsIn(sp)).isZero();
        var first = comment(student, sp, 0, "inicio");
        assertThat(first).hasStatus(201);
        assertThat(TenantApi.<String>json(first, "$.topic.title")).isEqualTo("0:00");
        var last = comment(student, sp, 86399, "final");
        assertThat(last).hasStatus(201);
        assertThat(TenantApi.<String>json(last, "$.topic.title")).isEqualTo("23:59:59");
        assertThat(topicsIn(sp)).isEqualTo(2);
    }

    @Test
    void secondAboveDeclaredDurationIs422() {
        String item = visibleS3Video();
        String sp = videoSpace(item);
        declaredDuration(item, 120);
        assertThat(comment(student, sp, 120, "justo al final")).hasStatus(201);
        assertThat(comment(student, sp, 121, "pasado el final")).hasStatus(422);
        assertThat(comment(teacher, sp, 121, "tampoco la docente")).hasStatus(422);
        assertThat(topicsIn(sp)).isEqualTo(1);
    }

    @Test
    void secondOnNonVideoSpaceIs422() {
        // muro (ruta del muro y del espacio)
        assertThat(api.post(student, forum() + "/topics",
                "{\"category\":\"GENERAL\",\"title\":\"T\",\"body\":\"B\",\"attachmentIds\":[],\"videoSecond\":5}")).hasStatus(422);
        String wallId = TenantApi.json(api.get(student, forum() + "/space"), "$.spaceId");
        assertThat(post(student, wallId, "{\"category\":\"GENERAL\",\"title\":\"T\",\"body\":\"B\",\"videoSecond\":0}")).hasStatus(422);
        assertThat(api.post(student, forum() + "/topics",
                "{\"category\":\"GENERAL\",\"title\":\"T\",\"body\":\"B\",\"videoSecond\":\"abc\"}")).hasStatus(422);
        // actividad
        String act = activitySpace("Debate").toString();
        assertThat(post(student, act, "{\"category\":\"QUESTIONS\",\"title\":\"T\",\"body\":\"B\",\"videoSecond\":5}")).hasStatus(422);
        assertThat(topicsIn(wallId)).isZero();
        // nulo explícito equivale a no enviarlo: el muro sigue funcionando igual
        assertThat(api.post(student, forum() + "/topics",
                "{\"category\":\"GENERAL\",\"title\":\"T\",\"body\":\"B\",\"attachmentIds\":[],\"videoSecond\":null}")).hasStatus(201);
    }

    @Test
    void titleCategoryAttachmentsRejectedInVideoSpace() {
        String sp = videoSpace(visibleS3Video());
        assertThat(post(student, sp, "{\"body\":\"x\",\"videoSecond\":5,\"title\":\"Mi título\"}")).hasStatus(422);
        assertThat(post(student, sp, "{\"body\":\"x\",\"videoSecond\":5,\"category\":\"GENERAL\"}")).hasStatus(422);
        assertThat(post(student, sp, "{\"body\":\"x\",\"videoSecond\":5,\"category\":\"ANNOUNCEMENTS\"}")).hasStatus(422);
        UUID asset = attachment(studentId, "captura.png");
        assertThat(post(student, sp, "{\"body\":\"x\",\"videoSecond\":5,\"attachmentIds\":[\"%s\"]}".formatted(asset))).hasStatus(422);
        assertThat(topicsIn(sp)).isZero();
        // una lista vacía no adjunta nada: se admite
        assertThat(post(student, sp, "{\"body\":\"x\",\"videoSecond\":5,\"attachmentIds\":[]}")).hasStatus(201);
    }

    @Test
    void uploadTicketsAreRejectedInVideoSpace() {
        String sp = videoSpace(visibleS3Video());
        assertThat(api.post(student, space(sp) + "/attachments", "{\"filename\":\"a.png\",\"contentType\":\"image/png\",\"sizeBytes\":3}"))
                .hasStatus(422);
        UUID asset = attachment(studentId, "captura.png");
        assertThat(api.post(student, space(sp) + "/attachments/" + asset + "/complete", "{}")).hasStatus(422);
    }

    @Test
    void severalCommentsAtTheSameSecondAreValid() {
        String sp = videoSpace(visibleS3Video());
        String a = commentOk(student, sp, 10, "uno");
        String b = commentOk(student, sp, 10, "dos");
        String c = commentOk(student2, sp, 10, "tres");
        assertThat(TenantApi.<List<String>>json(list(student, sp, ""), "$.items[*].id")).containsExactly(a, b, c);
        assertThat(TenantApi.<List<Integer>>json(list(student, sp, ""), "$.items[*].videoSecond")).containsExactly(10, 10, 10);
    }

    // ---------------------------------------------------------------- listar

    @Test
    void listIsOrderedBySecondThenCreated() {
        String sp = videoSpace(visibleS3Video());
        String s50 = commentOk(student, sp, 50, "a");
        String s10a = commentOk(student2, sp, 10, "b");
        String s30 = commentOk(student, sp, 30, "c");
        String s10b = commentOk(teacher, sp, 10, "d");
        String s0 = commentOk(student, sp, 0, "e");
        // la actividad (respuestas) no reordena: el orden es por segundo, no por última actividad
        var reply = api.post(student2, space(sp) + "/topics/" + s50 + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"respuesta\"}".formatted(TenantApi.<String>json(api.get(student, space(sp) + "/topics/" + s50), "$.posts[0].id")));
        assertThat(reply).hasStatus(201);
        var r = list(student, sp, "");
        assertThat(TenantApi.<List<String>>json(r, "$.items[*].id")).containsExactly(s0, s10a, s10b, s30, s50);
        assertThat(TenantApi.<List<Integer>>json(r, "$.items[*].videoSecond")).containsExactly(0, 10, 10, 30, 50);
        assertThat(walk(student, space(sp) + "/topics", 2)).containsExactly(s0, s10a, s10b, s30, s50);
    }

    @Test
    void cursorIsStableWithTies() {
        String sp = videoSpace(visibleS3Video());
        String before = commentOk(student, sp, 5, "antes");
        List<String> tied = new ArrayList<>();
        for (int i = 0; i < 4; i++) tied.add(commentOk(i % 2 == 0 ? student : student2, sp, 42, "empate " + i));
        String after = commentOk(student, sp, 43, "después");
        // mismo segundo Y mismo created_at: el desempate es el id
        tenantSql(j -> j.update("UPDATE forum_topic SET created_at = '2026-10-13T10:00:00.123456Z' WHERE space_id = ?::uuid AND video_second = 42",
                UUID.fromString(sp)));
        List<String> expected = new ArrayList<>();
        expected.add(before);
        expected.addAll(tied.stream().sorted(ForumVideoCommentsFlowTest::pgUuidOrder).toList());
        expected.add(after);
        for (int size : new int[] {1, 2, 3}) {
            List<String> seen = walk(student, space(sp) + "/topics", size);
            assertThat(seen).as("páginas de " + size).containsExactlyElementsOf(expected);
            assertThat(new HashSet<>(seen)).hasSize(seen.size());
        }
        assertThat(TenantApi.<List<String>>json(list(student, sp, ""), "$.items[*].id")).containsExactlyElementsOf(expected);
    }

    /** Orden de uuid de Postgres: bytes sin signo, de izquierda a derecha (el texto en minúsculas ordena igual). */
    private static int pgUuidOrder(String x, String y) { return x.toLowerCase().compareTo(y.toLowerCase()); }

    @Test
    void foreignOrCorruptCursorIs422() {
        String sp = videoSpace(visibleS3Video());
        commentOk(student, sp, 1, "a");
        String id = UUID.randomUUID().toString();
        long micros = Instant.parse("2026-10-13T00:00:00Z").toEpochMilli() * 1000;
        List<String> bad = List.of("@@@", "%25", b64("basura"), b64("V|-1|" + micros + "|" + id), b64("V|86400|" + micros + "|" + id),
                b64("V|x|" + micros + "|" + id), b64("V|5|" + micros + "|no-uuid"), b64("V|5|" + Long.MAX_VALUE + "|" + id),
                b64("V|5|" + micros), b64("V|5|" + micros + "|" + id + "|extra"), b64("P|" + micros + "|" + id),
                b64("R|" + micros + "|" + id), "A".repeat(20_000), b64("V|" + "9".repeat(5000) + "|" + micros + "|" + id));
        for (String c : bad) {
            assertThat(list(student, sp, "?cursor=" + c)).as(c.length() > 60 ? c.substring(0, 60) : c).hasStatus(422);
        }
        // un cursor de vídeo válido no sirve en el muro ni en una actividad
        commentOk(student, sp, 2, "b");
        String videoCursor = TenantApi.json(list(student, sp, "?limit=1"), "$.nextCursor");
        assertThat(videoCursor).isNotNull();
        assertThat(list(student, sp, "?cursor=" + videoCursor)).hasStatusOk();
        assertThat(listTopics(student, "?cursor=" + videoCursor)).hasStatus(422);
        assertThat(api.get(student, space(activitySpace("Debate").toString()) + "/topics?cursor=" + videoCursor)).hasStatus(422);
    }

    @Test
    void wallCursorRejectedInVideoSpace() {
        topic(student, "GENERAL", "Uno");
        topic(student, "GENERAL", "Dos");
        String wallCursor = TenantApi.json(listTopics(student, "?limit=1"), "$.nextCursor");
        assertThat(wallCursor).isNotNull();
        assertThat(listTopics(student, "?cursor=" + wallCursor)).hasStatusOk();
        String sp = videoSpace(visibleS3Video());
        commentOk(student, sp, 3, "c");
        assertThat(list(student, sp, "?cursor=" + wallCursor)).hasStatus(422);
        // también el de un tema fijado del muro
        String pinned = topic(teacher, "GENERAL", "Fijado");
        assertThat(api.put(teacher, forum() + "/topics/" + pinned + "/pin", "{}")).hasStatusOk();
        String pinnedCursor = TenantApi.json(listTopics(student, "?limit=1"), "$.nextCursor");
        assertThat(list(student, sp, "?cursor=" + pinnedCursor)).hasStatus(422);
    }

    @Test
    void summaryExposesVideoSecond() {
        String sp = videoSpace(visibleS3Video());
        String topicId = commentOk(student, sp, 754, "comentario");
        var r = list(student2, sp, "");
        assertThat(TenantApi.<Integer>json(r, "$.items[0].videoSecond")).isEqualTo(754);
        assertThat(TenantApi.<String>json(r, "$.items[0].title")).isEqualTo("12:34");
        assertThat(TenantApi.<Boolean>json(r, "$.items[0].unread")).isTrue();
        assertThat(TenantApi.<Integer>json(api.get(student2, space(sp) + "/topics/" + topicId), "$.topic.videoSecond")).isEqualTo(754);
        // fuera de VIDEO el resumen no cambia: no lleva la clave
        String wallTopic = topic(student, "GENERAL", "Muro");
        assertThat(TenantApi.body(listTopics(student, ""))).doesNotContain("videoSecond");
        assertThat(TenantApi.body(openTopic(student, wallTopic))).doesNotContain("videoSecond");
        var act = activity("Debate");
        assertThat(TenantApi.body(api.get(student, space(act.spaceId().toString()) + "/topics"))).doesNotContain("videoSecond");
    }

    @Test
    void wallAndActivityTopicOrderUnchanged() {
        // muro: fijados primero, luego por última actividad descendente; el cursor recorre lo mismo
        String a = topic(student, "GENERAL", "A");
        String b = topic(student, "GENERAL", "B");
        String c = topic(student, "GENERAL", "C");
        replyOk(student2, a, rootPost(student, a), "reactiva A");
        assertThat(api.put(teacher, forum() + "/topics/" + b + "/pin", "{}")).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(listTopics(student, ""), "$.items[*].id")).containsExactly(b, a, c);
        assertThat(walk(student, forum() + "/topics", 1)).containsExactly(b, a, c);
        assertThat(TenantApi.<Boolean>json(listTopics(student, ""), "$.items[0].pinned")).isTrue();

        // actividad: mismo criterio (consigna incluida)
        var act = activity("Debate");
        String base = space(act.spaceId().toString()) + "/topics";
        List<String> initial = TenantApi.json(api.get(student, base), "$.items[*].id");
        var x = api.post(student, base, "{\"category\":\"QUESTIONS\",\"title\":\"X\",\"body\":\"B\",\"attachmentIds\":[]}");
        assertThat(x).hasStatus(201);
        String xId = TenantApi.json(x, "$.topic.id");
        var y = api.post(student, base, "{\"category\":\"QUESTIONS\",\"title\":\"Y\",\"body\":\"B\"}");
        assertThat(y).hasStatus(201);
        String yId = TenantApi.json(y, "$.topic.id");
        List<String> expected = new ArrayList<>(List.of(yId, xId));
        expected.addAll(initial);
        assertThat(TenantApi.<List<String>>json(api.get(student, base), "$.items[*].id")).containsExactlyElementsOf(expected);
        assertThat(walk(student, base, 1)).containsExactlyElementsOf(expected);

        // y fijar en VIDEO no aplica: 409 (el orden de un vídeo es el del segundo)
        String sp = videoSpace(visibleS3Video());
        String v = commentOk(student, sp, 9, "v");
        assertThat(api.put(teacher, space(sp) + "/topics/" + v + "/pin", "{}")).hasStatus(409);
        assertThat(api.delete(teacher, space(sp) + "/topics/" + v + "/pin")).hasStatus(409);
        assertThat(TenantApi.<Boolean>json(list(student, sp, ""), "$.items[0].pinned")).isFalse();
    }

    // ---------------------------------------------------------------- resto del motor

    @Test
    void repliesReactionsReportsHideAndDeleteWorkInVideoSpace() {
        String sp = videoSpace(visibleS3Video());
        String topicId = commentOk(student, sp, 15, "pregunta");
        String root = TenantApi.json(api.get(student2, space(sp) + "/topics/" + topicId), "$.posts[0].id");
        var reply = api.post(student2, space(sp) + "/topics/" + topicId + "/posts", "{\"parentId\":\"%s\",\"body\":\"respuesta\"}".formatted(root));
        assertThat(reply).hasStatus(201);
        String replyId = TenantApi.json(reply, "$.id");
        // un espacio de vídeo no admite adjuntos tampoco en respuestas (su limpieza no borra assets)
        UUID asset = attachment(student2Id, "x.png");
        assertThat(api.post(student2, space(sp) + "/topics/" + topicId + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"con adjunto\",\"attachmentIds\":[\"%s\"]}".formatted(root, asset))).hasStatus(422);
        assertThat(api.post(student2, space(sp) + "/topics/" + topicId + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"lista vacía\",\"attachmentIds\":[]}".formatted(root))).hasStatus(201);

        var react = api.put(student2, space(sp) + "/posts/" + root + "/reaction", "{\"kind\":\"HELPED\"}");
        assertThat(react).hasStatusOk();
        assertThat(TenantApi.<Integer>json(react, "$.reactions.counts.HELPED")).isEqualTo(1);
        assertThat(api.post(student, space(sp) + "/posts/" + replyId + "/report", "{\"reason\":\"spam\"}")).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(api.get(teacher, space(sp) + "/reports"), "$.items")).hasSize(1);
        var hidden = api.post(teacher, space(sp) + "/posts/" + replyId + "/hide", "{}");
        assertThat(hidden).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(hidden, "$.hidden")).isTrue();
        assertThat(api.post(teacher, space(sp) + "/posts/" + replyId + "/unhide", "{}")).hasStatusOk();
        assertThat(api.put(student, space(sp) + "/posts/" + root, "{\"body\":\"pregunta editada\"}")).hasStatusOk();
        assertThat(api.put(teacher, space(sp) + "/topics/" + topicId + "/close", "{}")).hasStatusOk();
        assertThat(api.delete(teacher, space(sp) + "/topics/" + topicId + "/close")).hasStatusOk();
        assertThat(api.delete(student2, space(sp) + "/posts/" + replyId)).hasStatus(204);
        assertThat(api.delete(teacher, space(sp) + "/posts/" + root)).hasStatus(204);
        // el tema sigue en su segundo (o ya no está), nunca cambia de orden por esto
        List<Integer> seconds = TenantApi.json(list(teacher, sp, ""), "$.items[*].videoSecond");
        assertThat(seconds).allMatch(s -> s == 15);
    }

    @Test
    void readOnlyAfterCourseEnds() {
        String item = visibleS3Video();
        String sp = videoSpace(item);
        String topicId = commentOk(student, sp, 3, "antes del fin");
        Instant end = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"endAt\":\"%s\"}".formatted(end))).hasStatusOk();
        var r = comment(student, sp, 4, "después del fin");
        assertThat(r).hasStatus(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("FORUM_READ_ONLY");
        String root = TenantApi.json(api.get(student, space(sp) + "/topics/" + topicId), "$.posts[0].id");
        assertThat(api.post(student2, space(sp) + "/topics/" + topicId + "/posts", "{\"parentId\":\"%s\",\"body\":\"r\"}".formatted(root)))
                .hasStatus(409);
        assertThat(list(student, sp, "")).hasStatusOk();
        assertThat(topicsIn(sp)).isEqualTo(1);
    }

    @Test
    void unenrolledCannotComment() {
        String sp = videoSpace(visibleS3Video());
        assertThat(comment(outsider, sp, 3, "intruso")).hasStatus(404);
        assertThat(list(outsider, sp, "")).hasStatus(404);
        assertThat(topicsIn(sp)).isZero();
    }

    // ---------------------------------------------------------------- avisos y eventos

    @Test
    void replyNoticeLinksToItemWithSecond() {
        String item = visibleS3Video();
        String sp = videoSpace(item);
        String topicId = commentOk(student, sp, 222, "duda");
        String root = TenantApi.json(api.get(student2, space(sp) + "/topics/" + topicId), "$.posts[0].id");
        assertThat(api.post(student2, space(sp) + "/topics/" + topicId + "/posts", "{\"parentId\":\"%s\",\"body\":\"te respondo\"}".formatted(root)))
                .hasStatus(201);
        List<String> links = new ArrayList<>();
        tenantSql(j -> links.addAll(j.queryForList("SELECT link FROM notification WHERE user_id = ? AND type = 'forum.reply'",
                String.class, studentId)));
        assertThat(links).containsExactly("/courses/" + courseId + "?item=" + item + "&t=222");
        // el título del aviso es «<título del vídeo> · 3:42» (el tema solo se titula con el minuto)
        List<String> titles = new ArrayList<>();
        tenantSql(j -> titles.addAll(j.queryForList("SELECT title FROM course_item WHERE id = ?::uuid", String.class, item)));
        assertThat(titles).singleElement().asString().isNotBlank();
        assertThat(notificationParams(studentId, "forum.reply")).singleElement().asString().contains("\"" + titles.get(0) + " · 3:42\"");

        // el muro y las actividades conservan su enlace
        String wall = topic(student, "GENERAL", "Muro");
        replyOk(student2, wall, rootPost(student, wall), "r");
        List<String> all = new ArrayList<>();
        tenantSql(j -> all.addAll(j.queryForList("SELECT link FROM notification WHERE user_id = ? AND type = 'forum.reply' ORDER BY created_at, id",
                String.class, studentId)));
        assertThat(all).last().isEqualTo("/courses/" + courseId + "/community/" + wall);
    }

    @Test
    void replyWithoutCourseViewIsTheUniform404AndWritesNothing() {
        String item = visibleS3Video();
        String sp = videoSpace(item);
        String topicId = commentOk(student, sp, 222, "duda");
        String root = TenantApi.json(api.get(student2, space(sp) + "/topics/" + topicId), "$.posts[0].id");
        // matriculado con un rol propio con forum:view y forum:post pero SIN course:view: el espacio no es visible para él
        UUID viewerId = UUID.fromString(api.createUser(admin, "soloforo"));
        enrol(viewerId, "student");
        tenantSql(j -> {
            UUID role = UUID.randomUUID();
            j.update("DELETE FROM role_assignment WHERE user_id = ?", viewerId);
            j.update("INSERT INTO role (id, tenant_id, code, name) VALUES (?, ?, 'solo_foro', 'Solo foro')", role, t.tenantId());
            for (String cap : List.of("forum:view", "forum:post")) {
                j.update("INSERT INTO role_capability (id, tenant_id, role_id, capability_code, node_id, permission) "
                        + "SELECT gen_random_uuid(), ?, ?, ?, node_id, 1 FROM course WHERE id = ?::uuid", t.tenantId(), role, cap, courseId);
            }
            j.update("INSERT INTO role_assignment (id, tenant_id, user_id, role_id, node_id) "
                    + "SELECT gen_random_uuid(), ?, ?, ?, node_id FROM course WHERE id = ?::uuid", t.tenantId(), viewerId, role, courseId);
        });
        String viewer = api.login("soloforo", "ClaveUser123");
        assertThat(api.post(viewer, space(sp) + "/topics/" + topicId + "/posts", "{\"parentId\":\"%s\",\"body\":\"sin permiso de curso\"}".formatted(root)))
                .hasStatus(404);
        assertThat(notificationParams(studentId, "forum.reply")).isEmpty();
    }

    @Test
    void noGamificationEventsForVideoSpaces() {
        String sp = videoSpace(visibleS3Video());
        String topicId = commentOk(student, sp, 30, "comentario");
        String root = TenantApi.json(api.get(student2, space(sp) + "/topics/" + topicId), "$.posts[0].id");
        var reply = api.post(student2, space(sp) + "/topics/" + topicId + "/posts", "{\"parentId\":\"%s\",\"body\":\"r\"}".formatted(root));
        assertThat(reply).hasStatus(201);
        // aceptar una respuesta no existe en un vídeo
        assertThat(api.put(student, space(sp) + "/topics/" + topicId + "/accepted", "{\"postId\":\"%s\"}"
                .formatted(TenantApi.<String>json(reply, "$.id")))).hasStatus(409);
        assertThat(events.stream(ActivityPostPublished.class)).isEmpty();
        assertThat(events.stream(AnswerAccepted.class)).isEmpty();

        // control: la misma alumna en una actividad sí emite el hecho de participación
        var act = activity("Debate");
        assertThat(api.post(student, space(act.spaceId().toString()) + "/topics",
                "{\"category\":\"QUESTIONS\",\"title\":\"T\",\"body\":\"B\"}")).hasStatus(201);
        assertThat(events.stream(ActivityPostPublished.class)).hasSize(1);
    }
}
