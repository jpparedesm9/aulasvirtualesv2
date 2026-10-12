package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Editar, borrar y reaccionar a mensajes del muro (spec §6). */
class ForumPostsFlowTest extends ForumFlowSupport {

    private String post(String id) { return forum() + "/posts/" + id; }

    private MvcTestResult edit(String token, String postId, String body) {
        return api.put(token, post(postId), "{\"body\":\"%s\"}".formatted(body));
    }

    private MvcTestResult react(String token, String postId, String kind) {
        return api.put(token, post(postId) + "/reaction", "{\"kind\":\"%s\"}".formatted(kind));
    }

    private void backdate(String postId) {
        tenantSql(j -> j.update("UPDATE forum_post SET created_at = now() - interval '1 hour' WHERE id = ?::uuid", postId));
    }

    private int count(String sql, Object... args) {
        int[] out = new int[1];
        tenantSql(j -> out[0] = j.queryForObject(sql, Integer.class, args));
        return out[0];
    }

    private void endCourse() {
        Instant end = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"endAt\":\"%s\"}".formatted(end))).hasStatusOk();
    }

    // ---------------------------------------------------------------- responder

    @Test
    void replyUnderHiddenOrDeletedRootDoesNotNotifyWithTheTitle() {
        String topicId = topic(student, "GENERAL", "Secreto");
        String root = rootPost(student, topicId);
        String level1 = replyOk(student2, topicId, root, "Primera");
        assertThat(api.post(teacher, post(root) + "/hide", "{}")).hasStatusOk();
        replyOk(teacher, topicId, level1, "Respuesta bajo raíz oculta");
        assertThat(notificationParams(student2Id, "forum.reply")).isEmpty();

        tenantSql(j -> j.update("UPDATE forum_post SET hidden_at = NULL, hidden_by = NULL, deleted_at = now() WHERE id = ?::uuid", root));
        replyOk(teacher, topicId, level1, "Respuesta bajo raíz eliminada");
        assertThat(notificationParams(student2Id, "forum.reply")).isEmpty();

        tenantSql(j -> j.update("UPDATE forum_post SET deleted_at = NULL WHERE id = ?::uuid", root));
        replyOk(teacher, topicId, level1, "Respuesta visible");
        assertThat(notificationParams(student2Id, "forum.reply")).hasSize(1).first().asString().contains("Secreto");
    }

    // ---------------------------------------------------------------- editar

    @Test
    void authorEditsWithinWindow() {
        String topicId = topic(student, "GENERAL", "Tema");
        String root = rootPost(student, topicId);
        var r = edit(student, root, "Cuerpo **corregido**");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.body")).isEqualTo("Cuerpo **corregido**");
        assertThat(TenantApi.<Object>json(r, "$.editedAt")).isNotNull();
        assertThat(TenantApi.<String>json(openTopic(student2, topicId), "$.posts[0].body")).isEqualTo("Cuerpo **corregido**");
    }

    @Test
    void editAfterWindowWithRepliesIs403() {
        String topicId = topic(student, "GENERAL", "Tema");
        String root = rootPost(student, topicId);
        replyOk(student2, topicId, root, "Una respuesta");
        backdate(root);
        assertThat(edit(student, root, "Tarde")).hasStatus(403);
        assertThat(TenantApi.<String>json(openTopic(student, topicId), "$.posts[0].body")).isEqualTo("Cuerpo de Tema");
    }

    @Test
    void editAfterWindowWithoutRepliesIsAllowed() {
        String topicId = topic(student, "GENERAL", "Tema");
        String root = rootPost(student, topicId);
        backdate(root);
        assertThat(edit(student, root, "Sin respuestas aún")).hasStatusOk();
    }

    @Test
    void editRevalidatesMarkdown() {
        String root = rootPost(student, topic(student, "GENERAL", "Tema"));
        assertThat(edit(student, root, "[x](javascript:alert(1))")).hasStatus(422);
        assertThat(edit(student, root, "![i](https://x.test/a.png)")).hasStatus(422);
        assertThat(edit(student, root, "   ")).hasStatus(422);
        assertThat(edit(student, root, "<script>alert(1)</script>")).hasStatus(422);
        assertThat(TenantApi.<String>json(openTopic(student, TenantApi.json(listTopics(student, ""), "$.items[0].id")), "$.posts[0].body"))
                .isEqualTo("Cuerpo de Tema");
    }

    @Test
    void otherStudentCannotEditOrDelete() {
        String root = rootPost(student, topic(student, "GENERAL", "Tema"));
        assertThat(edit(student2, root, "Ajeno")).hasStatus(403);
        assertThat(api.delete(student2, post(root))).hasStatus(403);
        assertThat(TenantApi.<String>json(openTopic(student, TenantApi.json(listTopics(student, ""), "$.items[0].id")), "$.posts[0].body"))
                .isEqualTo("Cuerpo de Tema");
        assertThat(edit(outsider, root, "Sin matrícula")).hasStatus(404);
        assertThat(api.delete(outsider, post(root))).hasStatus(404);
    }

    @Test
    void postOfAnotherCourseIs404() {
        String root = rootPost(student, topic(student, "GENERAL", "Tema"));
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FOR2\",\"fullName\":\"Foro 2\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + other + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"student\"}".formatted(studentId))).hasStatus(201);
        String path = "/api/tenant/courses/" + other + "/forum/posts/" + root;
        assertThat(api.put(student, path, "{\"body\":\"x\"}")).hasStatus(404);
        assertThat(api.delete(student, path)).hasStatus(404);
        assertThat(api.put(student, path + "/reaction", "{\"kind\":\"LIKE\"}")).hasStatus(404);
    }

    @Test
    void editInReadOnlyCourseIs409() {
        String root = rootPost(student, topic(student, "GENERAL", "Tema"));
        endCourse();
        assertThat(edit(student, root, "Tarde")).hasStatus(409);
        assertThat(api.delete(student, post(root))).hasStatus(409);
    }

    // ---------------------------------------------------------------- borrar

    @Test
    void deleteWithRepliesLeavesTombstone() {
        UUID file = attachment(studentId, "adjunto.png");
        var created = createTopic(student, "GENERAL", "Tema", "Cuerpo", List.of(file));
        assertThat(created).hasStatus(201);
        String topicId = TenantApi.json(created, "$.topic.id");
        String root = TenantApi.json(created, "$.posts[0].id");
        String level1 = replyOk(student2, topicId, root, "Respuesta");
        String level2 = replyOk(student, topicId, level1, "Respuesta a la respuesta");

        assertThat(api.delete(student2, post(level1))).hasStatus(204);

        var opened = openTopic(student, topicId);
        assertThat(TenantApi.<Integer>json(opened, "$.posts.length()")).isEqualTo(3);
        assertThat(TenantApi.<Boolean>json(opened, "$.posts[1].deleted")).isTrue();
        assertThat(TenantApi.<Object>json(opened, "$.posts[1].body")).isNull();
        assertThat(TenantApi.<Boolean>json(opened, "$.posts[1].canDelete")).isFalse();
        assertThat(TenantApi.<Boolean>json(opened, "$.posts[1].canEdit")).isFalse();
        assertThat(TenantApi.<String>json(opened, "$.posts[2].body")).isEqualTo("Respuesta a la respuesta");
        assertThat(TenantApi.<Object>json(openTopic(student2, topicId), "$.posts[1].body")).isNull();   // ni siquiera su autora lo ve
        assertThat(wallField(student, topicId, "replyCount")).isEqualTo(2);
        assertThat(edit(student2, level1, "Resucitar")).hasStatus(404);
        assertThat(api.delete(student2, post(level1))).hasStatus(404);
        assertThat(level2).isNotEqualTo(level1);

        // un tema con raíz con respuestas: el adjunto de la raíz se retira al borrarla solo si es un tombstone (aquí se borra el tema)
        assertThat(api.delete(student, post(root))).hasStatus(204);
        assertThat(count("SELECT count(*) FROM forum_attachment WHERE asset_id = ?::uuid", file.toString())).isZero();
        assertThat(count("SELECT count(*) FROM asset WHERE id = ?::uuid", file.toString())).isZero();
    }

    @Test
    void tombstoneDropsAttachmentsAndAssets() {
        String topicId = topic(student, "GENERAL", "Tema");
        UUID file = attachment(student2Id, "mio.png");
        var r = reply(student2, topicId, rootPost(student, topicId), "Con adjunto", List.of(file));
        assertThat(r).hasStatus(201);
        String level1 = TenantApi.json(r, "$.id");
        replyOk(student, topicId, level1, "Hijo");
        assertThat(count("SELECT count(*) FROM forum_attachment WHERE asset_id = ?::uuid", file.toString())).isEqualTo(1);

        assertThat(api.delete(student2, post(level1))).hasStatus(204);
        assertThat(count("SELECT count(*) FROM forum_attachment WHERE asset_id = ?::uuid", file.toString())).isZero();
        assertThat(count("SELECT count(*) FROM asset WHERE id = ?::uuid", file.toString())).isZero();
        assertThat(count("SELECT count(*) FROM forum_post WHERE id = ?::uuid AND deleted_at IS NOT NULL AND length(body) > 0", level1))
                .isEqualTo(1);
    }

    @Test
    void deleteWithoutRepliesRemovesAndAdjustsCount() {
        String topicId = topic(student, "GENERAL", "Tema");
        String root = rootPost(student, topicId);
        UUID file = attachment(student2Id, "mio.png");
        var r = reply(student2, topicId, root, "Pasajera", List.of(file));
        String level1 = TenantApi.json(r, "$.id");
        replyOk(student, topicId, root, "Otra");
        assertThat(wallField(student, topicId, "replyCount")).isEqualTo(2);

        assertThat(api.delete(student2, post(level1))).hasStatus(204);
        assertThat(wallField(student, topicId, "replyCount")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(openTopic(student, topicId), "$.posts.length()")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM forum_post WHERE id = ?::uuid", level1)).isZero();
        assertThat(count("SELECT count(*) FROM asset WHERE id = ?::uuid", file.toString())).isZero();
    }

    @Test
    void deleteRootRemovesTopic() {
        UUID file = attachment(studentId, "raiz.png");
        var created = createTopic(student, "GENERAL", "Tema", "Cuerpo", List.of(file));
        String topicId = TenantApi.json(created, "$.topic.id");
        String root = TenantApi.json(created, "$.posts[0].id");
        String child = replyOk(student2, topicId, root, "Respuesta");
        assertThat(react(student2, child, "LIKE")).hasStatusOk();

        assertThat(api.delete(student, post(root))).hasStatus(204);
        assertThat(openTopic(student, topicId)).hasStatus(404);
        assertThat(TenantApi.<List<String>>json(listTopics(student, ""), "$.items")).isEmpty();
        assertThat(count("SELECT count(*) FROM forum_topic WHERE id = ?::uuid", topicId)).isZero();
        assertThat(count("SELECT count(*) FROM forum_post WHERE topic_id = ?::uuid", topicId)).isZero();
        assertThat(count("SELECT count(*) FROM forum_reaction")).isZero();
        assertThat(count("SELECT count(*) FROM asset WHERE id = ?::uuid", file.toString())).isZero();
    }

    @Test
    void moderatorCanDeleteAnyone() {
        String topicId = topic(student, "GENERAL", "Tema");
        String root = rootPost(student, topicId);
        String child = replyOk(student2, topicId, root, "Respuesta");
        replyOk(student, topicId, child, "Hijo");
        assertThat(api.delete(teacher, post(child))).hasStatus(204);       // tombstone
        assertThat(TenantApi.<Boolean>json(openTopic(student, topicId), "$.posts[1].deleted")).isTrue();
        assertThat(api.delete(teacher, post(root))).hasStatus(204);        // y el tema entero
        assertThat(openTopic(student, topicId)).hasStatus(404);
    }

    @Test
    void authorCannotDeleteHiddenPostButModeratorCan() {
        String topicId = topic(student, "GENERAL", "Tema");
        String child = replyOk(student2, topicId, rootPost(student, topicId), "Ofensivo");
        assertThat(api.post(student2, post(child) + "/report", "{\"reason\":\"autodenuncia\"}")).hasStatusOk();
        tenantSql(j -> j.update("UPDATE forum_post SET hidden_at = now(), hidden_by = ? WHERE id = ?::uuid", teacherId, child));
        assertThat(TenantApi.<Boolean>json(openTopic(student2, topicId), "$.posts[1].canDelete")).isFalse();
        assertThat(api.delete(student2, post(child))).hasStatus(403);       // no borra la evidencia del reporte
        assertThat(count("SELECT count(*) FROM forum_report WHERE post_id = ?::uuid", child)).isEqualTo(1);
        assertThat(TenantApi.<Boolean>json(openTopic(teacher, topicId), "$.posts[1].canDelete")).isTrue();
        assertThat(api.delete(teacher, post(child))).hasStatus(204);
    }

    @Test
    void topicAuthorCannotDeleteRootWhileTopicHasHiddenPost() {
        String topicId = topic(student, "GENERAL", "Tema");
        String root = rootPost(student, topicId);
        String child = replyOk(student2, topicId, root, "Ofensivo");
        assertThat(api.post(student, post(child) + "/report", "{\"reason\":\"insulta\"}")).hasStatusOk();
        assertThat(api.post(teacher, post(child) + "/hide", "{}")).hasStatusOk();
        assertThat(count("SELECT count(*) FROM forum_report WHERE post_id = ?::uuid", child)).isEqualTo(1);

        assertThat(TenantApi.<Boolean>json(openTopic(student, topicId), "$.posts[0].canDelete")).isFalse();
        assertThat(api.delete(student, post(root))).hasStatus(403);       // borrar la raíz se llevaría el oculto y su reporte
        assertThat(count("SELECT count(*) FROM forum_post WHERE id = ?::uuid", child)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM forum_report WHERE post_id = ?::uuid", child)).isEqualTo(1);

        assertThat(TenantApi.<Boolean>json(openTopic(teacher, topicId), "$.posts[0].canDelete")).isTrue();
        assertThat(api.delete(teacher, post(root))).hasStatus(204);
        assertThat(openTopic(student, topicId)).hasStatus(404);
    }

    @Test
    void moderatorCanDeleteInReadOnlyCourse() {
        String topicId = topic(student, "GENERAL", "Tema");
        String child = replyOk(student2, topicId, rootPost(student, topicId), "Respuesta");
        endCourse();
        assertThat(api.delete(teacher, post(child))).hasStatus(204);
    }

    // ---------------------------------------------------------------- reacciones

    @Test
    void reactionUpsertChangesKind() {
        String topicId = topic(student, "GENERAL", "Tema");
        String root = rootPost(student, topicId);
        var r = react(student2, root, "LIKE");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Integer>json(r, "$.reactions.counts.LIKE")).isEqualTo(1);
        assertThat(TenantApi.<String>json(r, "$.reactions.mine")).isEqualTo("LIKE");

        r = react(student2, root, "HELPED");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Integer>json(r, "$.reactions.counts.LIKE")).isZero();
        assertThat(TenantApi.<Integer>json(r, "$.reactions.counts.HELPED")).isEqualTo(1);
        assertThat(react(student, root, "CELEBRATE")).hasStatusOk();
        assertThat(count("SELECT count(*) FROM forum_reaction WHERE post_id = ?::uuid", root)).isEqualTo(2);
        assertThat(wallField(teacher, topicId, "reactions.HELPED")).isEqualTo(1);
    }

    @Test
    void twoConcurrentReactionsFromSameUserLeaveOneRow() throws Exception {
        String root = rootPost(student, topic(student, "GENERAL", "Tema"));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<MvcTestResult>> calls = List.of(() -> react(student2, root, "LIKE"), () -> react(student2, root, "HELPED"));
            for (Future<MvcTestResult> f : pool.invokeAll(calls)) assertThat(f.get()).hasStatusOk();
        } finally {
            pool.shutdown();
        }
        assertThat(count("SELECT count(*) FROM forum_reaction WHERE post_id = ?::uuid", root)).isEqualTo(1);
    }

    @Test
    void removeReactionIsIdempotent() {
        String root = rootPost(student, topic(student, "GENERAL", "Tema"));
        assertThat(api.delete(student2, post(root) + "/reaction")).hasStatus(204);      // sin reacción previa
        assertThat(react(student2, root, "LIKE")).hasStatusOk();
        assertThat(api.delete(student2, post(root) + "/reaction")).hasStatus(204);
        assertThat(api.delete(student2, post(root) + "/reaction")).hasStatus(204);
        assertThat(count("SELECT count(*) FROM forum_reaction WHERE post_id = ?::uuid", root)).isZero();
    }

    @Test
    void reactionInReadOnlyCourseIs409() {
        String root = rootPost(student, topic(student, "GENERAL", "Tema"));
        endCourse();
        assertThat(react(student2, root, "LIKE")).hasStatus(409);
        assertThat(api.delete(student2, post(root) + "/reaction")).hasStatus(409);
    }

    @Test
    void reactionKindInvalidIs422() {
        String root = rootPost(student, topic(student, "GENERAL", "Tema"));
        assertThat(react(student2, root, "LOVE")).hasStatus(422);
        assertThat(api.put(student2, post(root) + "/reaction", "{}")).hasStatus(422);
        assertThat(count("SELECT count(*) FROM forum_reaction")).isZero();
    }

    @Test
    void reactionOnHiddenPostByStudentIs404() {
        String topicId = topic(student, "GENERAL", "Tema");
        String child = replyOk(student, topicId, rootPost(student, topicId), "Ofensivo");
        tenantSql(j -> j.update("UPDATE forum_post SET hidden_at = now(), hidden_by = ? WHERE id = ?::uuid", teacherId, child));
        assertThat(react(student2, child, "LIKE")).hasStatus(404);
        assertThat(api.delete(student2, post(child) + "/reaction")).hasStatus(404);
        assertThat(edit(student2, child, "x")).hasStatus(404);
        assertThat(api.delete(student2, post(child))).hasStatus(404);
        assertThat(react(teacher, child, "LIKE")).hasStatusOk();                         // la moderación sí
        assertThat(edit(student, child, "No puede editar lo oculto")).hasStatus(403);   // la autora ve su mensaje, no lo edita
    }
}
