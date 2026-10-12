package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Moderación (ocultar, fijar, cerrar), reportes y reactivación del espacio (spec §4, §6, §7). */
class ForumModerationFlowTest extends ForumFlowSupport {

    private String post(String id) { return forum() + "/posts/" + id; }

    private String topicPath(String id) { return forum() + "/topics/" + id; }

    private MvcTestResult hide(String token, String postId) { return api.post(token, post(postId) + "/hide", "{}"); }

    private MvcTestResult unhide(String token, String postId) { return api.post(token, post(postId) + "/unhide", "{}"); }

    private MvcTestResult report(String token, String postId, String reason) {
        return api.post(token, post(postId) + "/report", "{\"reason\":\"%s\"}".formatted(reason));
    }

    private MvcTestResult reports(String token, String query) { return api.get(token, forum() + "/reports" + query); }

    private MvcTestResult resolve(String token, String reportId, String resolution) {
        return api.post(token, forum() + "/reports/" + reportId + "/resolve", "{\"resolution\":\"%s\"}".formatted(resolution));
    }

    private MvcTestResult createSimpleTopic(String token, String title) {
        return createTopic(token, "GENERAL", title, "Cuerpo", List.of());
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

    /** Un tema de {@code student} con una respuesta de {@code student2}; devuelve [tema, raíz, respuesta]. */
    private String[] topicWithReply(String body) {
        String topicId = topic(student, "GENERAL", "Tema");
        String root = rootPost(student, topicId);
        String child = replyOk(student2, topicId, root, body);
        return new String[] {topicId, root, child};
    }

    private String firstReportId(String token) {
        var r = reports(token, "");
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.items[0].id");
    }

    // ---------------------------------------------------------------- permisos

    @Test
    void studentCannotHidePinCloseOrSeeReports() {
        String[] t3 = topicWithReply("Respuesta");
        assertThat(report(student, t3[2], "Fuera de tema")).hasStatusOk();
        String reportId = firstReportId(teacher);

        assertThat(hide(student, t3[2])).hasStatus(403);
        assertThat(unhide(student, t3[2])).hasStatus(403);
        assertThat(api.put(student, topicPath(t3[0]) + "/pin", "{}")).hasStatus(403);
        assertThat(api.delete(student, topicPath(t3[0]) + "/pin")).hasStatus(403);
        assertThat(api.put(student, topicPath(t3[0]) + "/close", "{}")).hasStatus(403);
        assertThat(api.delete(student, topicPath(t3[0]) + "/close")).hasStatus(403);
        assertThat(reports(student, "")).hasStatus(403);
        assertThat(resolve(student, reportId, "HIDDEN")).hasStatus(403);

        assertThat(hide(outsider, t3[2])).hasStatus(404);              // sin acceso al curso: ni existe
        assertThat(reports(outsider, "")).hasStatus(404);
        assertThat(report(outsider, t3[2], "x")).hasStatus(404);

        assertThat(count("SELECT count(*) FROM forum_post WHERE hidden_at IS NOT NULL")).isZero();
        assertThat(count("SELECT count(*) FROM forum_report WHERE resolved_at IS NULL")).isEqualTo(1);
        assertThat(wallField(student, t3[0], "pinned")).isEqualTo(false);
        assertThat(wallField(student, t3[0], "closed")).isEqualTo(false);
    }

    // ---------------------------------------------------------------- ocultar

    @Test
    void hideShowsTombstoneToStudentsAndContentToModerator() {
        String[] t3 = topicWithReply("Ofensivo");
        var r = hide(teacher, t3[2]);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.hidden")).isTrue();
        assertThat(TenantApi.<String>json(r, "$.body")).isEqualTo("Ofensivo");
        assertThat(count("SELECT count(*) FROM forum_post WHERE id = ?::uuid AND hidden_at IS NOT NULL AND hidden_by = ?",
                t3[2], teacherId)).isEqualTo(1);

        var asStudent = openTopic(student, t3[0]);
        assertThat(TenantApi.<Boolean>json(asStudent, "$.posts[1].hidden")).isTrue();
        assertThat(TenantApi.<Object>json(asStudent, "$.posts[1].body")).isNull();
        assertThat(TenantApi.<List<Object>>json(asStudent, "$.posts[1].attachments")).isEmpty();
        assertThat(TenantApi.<String>json(openTopic(teacher, t3[0]), "$.posts[1].body")).isEqualTo("Ofensivo");
        assertThat(TenantApi.<String>json(openTopic(student2, t3[0]), "$.posts[1].body")).isEqualTo("Ofensivo");   // su autora
        assertThat(report(student, t3[2], "Ya oculto")).hasStatus(404);                                          // no lo ve
    }

    @Test
    void hiddenPostHiddenInTopicListExcerptSearchAndReactionCounts() {
        String topicId = topic(student, "GENERAL", "Tema");
        String root = rootPost(student, topicId);
        assertThat(api.put(student2, post(root) + "/reaction", "{\"kind\":\"LIKE\"}")).hasStatusOk();
        assertThat(wallField(student2, topicId, "excerpt")).isEqualTo("Cuerpo de Tema");

        assertThat(hide(teacher, root)).hasStatusOk();
        assertThat(wallField(student2, topicId, "excerpt")).isNull();
        assertThat(wallField(student2, topicId, "reactions.LIKE")).isEqualTo(0);
        assertThat(wallField(student2, topicId, "reactions.mine")).isNull();
        assertThat(wallField(teacher, topicId, "excerpt")).isEqualTo("Cuerpo de Tema");
        assertThat(wallField(teacher, topicId, "reactions.LIKE")).isEqualTo(1);
        assertThat(wallField(student, topicId, "excerpt")).isEqualTo("Cuerpo de Tema");                   // su autora

        // R8: el título tampoco viaja a quien no ve la raíz oculta, ni en el muro ni al abrir el tema
        assertThat(wallField(student2, topicId, "title")).isNull();
        assertThat(wallField(student2, topicId, "hidden")).isEqualTo(true);
        var detail = openTopic(student2, topicId);
        assertThat(TenantApi.<Object>json(detail, "$.topic.title")).isNull();
        assertThat(TenantApi.<Boolean>json(detail, "$.topic.hidden")).isTrue();
        assertThat(TenantApi.body(detail)).doesNotContain("Tema\"").doesNotContain("Cuerpo de Tema");
        assertThat(wallField(teacher, topicId, "title")).isEqualTo("Tema");
        assertThat(wallField(teacher, topicId, "hidden")).isEqualTo(true);
        assertThat(wallField(student, topicId, "title")).isEqualTo("Tema");                                // su autora
        assertThat(TenantApi.<String>json(openTopic(teacher, topicId), "$.topic.title")).isEqualTo("Tema");
        assertThat(TenantApi.<String>json(openTopic(student, topicId), "$.topic.title")).isEqualTo("Tema");

        assertThat(unhide(teacher, root)).hasStatusOk();
        assertThat(wallField(student2, topicId, "title")).isEqualTo("Tema");
        assertThat(wallField(student2, topicId, "hidden")).isEqualTo(false);
        // La búsqueda (Task 9) aplica la misma regla de visibilidad; aquí no existe aún el endpoint.
    }

    @Test
    void hideNotifiesAuthorWithMandatoryType() {
        String[] t3 = topicWithReply("Ofensivo");
        assertThat(api.put(student2, "/api/tenant/notifications/preferences/courses/" + courseId, "{\"mode\":\"NONE\"}"))
                .hasStatus(204);                                              // silencia el curso: el aviso obligatorio llega igual
        assertThat(hide(teacher, t3[2])).hasStatusOk();
        assertThat(notificationTypes(student2)).containsExactly("forum.moderated");
        assertThat(hide(teacher, t3[2])).hasStatusOk();                     // idempotente: sin segundo aviso
        assertThat(notificationTypes(student2)).containsExactly("forum.moderated");
        assertThat(notificationTypes(teacher)).doesNotContain("forum.moderated");
    }

    @Test
    void hidingAReplyNotifiesItsAuthorWithItsOwnTextNotTheHiddenRootTitle() {
        String topicId = topic(student, "GENERAL", "Secreto");
        String root = rootPost(student, topicId);
        String child = replyOk(student2, topicId, root, "Mi respuesta");
        assertThat(hide(teacher, root)).hasStatusOk();                      // R8: student2 ya no ve el título
        assertThat(hide(teacher, child)).hasStatusOk();
        assertThat(notificationParams(student2Id, "forum.moderated")).containsExactly("[\"Mi respuesta\"]");
        assertThat(notificationParams(studentId, "forum.moderated")).containsExactly("[\"Secreto\"]");   // la raíz: su autora
    }

    @Test
    void closingATopicWithHiddenRootDoesNotRepeatTheTitle() {
        var created = createTopic(student, "GENERAL", "Secreto", "Texto propio", List.of());
        assertThat(created).hasStatus(201);
        String topicId = TenantApi.json(created, "$.topic.id");
        assertThat(hide(teacher, rootPost(student, topicId))).hasStatusOk();
        assertThat(api.put(teacher, topicPath(topicId) + "/close", "{}")).hasStatusOk();
        assertThat(notificationParams(studentId, "forum.moderated")).containsExactly("[\"Secreto\"]", "[\"Texto propio\"]");
    }

    @Test
    void hideClosesPendingReportsOfThePost() {
        String[] t3 = topicWithReply("Ofensivo");
        assertThat(report(student, t3[2], "Insulta")).hasStatusOk();
        assertThat(report(student, t3[1], "Otro mensaje")).hasStatusOk();
        assertThat(hide(teacher, t3[2])).hasStatusOk();
        assertThat(count("SELECT count(*) FROM forum_report WHERE post_id = ?::uuid AND resolution = 'HIDDEN' AND resolved_by = ?",
                t3[2], teacherId)).isEqualTo(1);
        assertThat(TenantApi.<List<String>>json(reports(teacher, ""), "$.items[*].post.id")).containsExactly(t3[1]);
    }

    @Test
    void unhideRestores() {
        String[] t3 = topicWithReply("Discutible");
        assertThat(hide(teacher, t3[2])).hasStatusOk();
        var r = unhide(teacher, t3[2]);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.hidden")).isFalse();
        var asStudent = openTopic(student, t3[0]);
        assertThat(TenantApi.<Boolean>json(asStudent, "$.posts[1].hidden")).isFalse();
        assertThat(TenantApi.<String>json(asStudent, "$.posts[1].body")).isEqualTo("Discutible");
        assertThat(count("SELECT count(*) FROM forum_post WHERE id = ?::uuid AND hidden_at IS NULL AND hidden_by IS NULL", t3[2]))
                .isEqualTo(1);
        assertThat(unhide(teacher, t3[2])).hasStatusOk();                   // idempotente
        assertThat(hide(teacher, UUID.randomUUID().toString())).hasStatus(404);
    }

    // ---------------------------------------------------------------- reportes

    @Test
    void reportTwiceBySameUserKeepsOneRow() {
        String[] t3 = topicWithReply("Spam");
        assertThat(report(student, t3[2], "Es spam")).hasStatusOk();
        assertThat(report(student, t3[2], "Otra vez")).hasStatusOk();
        assertThat(count("SELECT count(*) FROM forum_report WHERE post_id = ?::uuid", t3[2])).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM forum_report WHERE reason = 'Es spam'")).isEqualTo(1);
        assertThat(report(teacher, t3[2], "También")).hasStatusOk();        // otra persona sí suma
        assertThat(count("SELECT count(*) FROM forum_report WHERE post_id = ?::uuid", t3[2])).isEqualTo(2);
    }

    @Test
    void reportReasonTooLongIs422() {
        String[] t3 = topicWithReply("Spam");
        assertThat(report(student, t3[2], "x".repeat(501))).hasStatus(422);
        assertThat(api.post(student, post(t3[2]) + "/report", "{}")).hasStatus(422);
        assertThat(count("SELECT count(*) FROM forum_report")).isZero();
        assertThat(report(student, t3[2], "á".repeat(500))).hasStatusOk();
    }

    @Test
    void reportOfInvisibleOrForeignPostIs404() {
        String[] t3 = topicWithReply("Respuesta");
        assertThat(report(student, UUID.randomUUID().toString(), "x")).hasStatus(404);
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FOR2\",\"fullName\":\"Foro 2\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + other + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"student\"}".formatted(studentId))).hasStatus(201);
        assertThat(api.post(student, "/api/tenant/courses/" + other + "/forum/posts/" + t3[2] + "/report", "{\"reason\":\"x\"}"))
                .hasStatus(404);
        assertThat(api.delete(student2, post(t3[2]))).hasStatus(204);
        assertThat(report(student, t3[2], "x")).hasStatus(404);
        assertThat(count("SELECT count(*) FROM forum_report")).isZero();
    }

    @Test
    void reportsQueueShowsPendingWithContentAndPaginates() {
        String[] t3 = topicWithReply("Contenido reportado");
        String other = replyOk(student2, t3[0], t3[1], "Otro");
        assertThat(report(student, t3[2], "Motivo uno")).hasStatusOk();
        assertThat(report(teacher, t3[2], "Motivo dos")).hasStatusOk();
        assertThat(report(student, other, "Motivo tres")).hasStatusOk();

        var all = reports(teacher, "");
        assertThat(all).hasStatusOk();
        assertThat(TenantApi.<Integer>json(all, "$.items.length()")).isEqualTo(3);
        assertThat(TenantApi.<String>json(all, "$.items[0].reason")).isEqualTo("Motivo uno");
        assertThat(TenantApi.<String>json(all, "$.items[0].reporter.id")).isEqualTo(studentId.toString());
        assertThat(TenantApi.<String>json(all, "$.items[0].post.id")).isEqualTo(t3[2]);
        assertThat(TenantApi.<String>json(all, "$.items[0].post.body")).isEqualTo("Contenido reportado");
        assertThat(TenantApi.<String>json(all, "$.items[0].post.author.id")).isEqualTo(student2Id.toString());
        assertThat(TenantApi.<String>json(all, "$.items[0].topic.id")).isEqualTo(t3[0]);
        assertThat(TenantApi.<String>json(all, "$.items[0].topic.title")).isEqualTo("Tema");
        assertThat(TenantApi.<Object>json(all, "$.nextCursor")).isNull();

        var first = reports(teacher, "?limit=2");
        assertThat(TenantApi.<Integer>json(first, "$.items.length()")).isEqualTo(2);
        String cursor = TenantApi.json(first, "$.nextCursor");
        var second = reports(teacher, "?limit=2&cursor=" + cursor);
        assertThat(TenantApi.<Integer>json(second, "$.items.length()")).isEqualTo(1);
        assertThat(TenantApi.<String>json(second, "$.items[0].reason")).isEqualTo("Motivo tres");
        assertThat(TenantApi.<Object>json(second, "$.nextCursor")).isNull();

        assertThat(reports(teacher, "?cursor=no-es-un-cursor")).hasStatus(422);
        assertThat(reports(teacher, "?cursor=" + TenantApi.json(listTopics(teacher, "?limit=1"), "$.nextCursor"))).hasStatus(422);
        assertThat(reports(admin, "")).hasStatusOk();                       // gestora sin matrícula con forum:moderate
    }

    @Test
    void resolveHiddenHidesPost() {
        String[] t3 = topicWithReply("Ofensivo");
        assertThat(report(student, t3[2], "Insulta")).hasStatusOk();
        assertThat(report(teacher, t3[2], "Confirmo")).hasStatusOk();
        String reportId = firstReportId(teacher);

        assertThat(resolve(teacher, reportId, "HIDDEN")).hasStatus(204);
        var asStudent = openTopic(student, t3[0]);
        assertThat(TenantApi.<Boolean>json(asStudent, "$.posts[1].hidden")).isTrue();
        assertThat(TenantApi.<Object>json(asStudent, "$.posts[1].body")).isNull();
        assertThat(notificationTypes(student2)).containsExactly("forum.moderated");
        assertThat(count("SELECT count(*) FROM forum_report WHERE id = ?::uuid AND resolution = 'HIDDEN' AND resolved_by = ?"
                + " AND resolved_at IS NOT NULL", reportId, teacherId)).isEqualTo(1);
        assertThat(TenantApi.<List<Object>>json(reports(teacher, ""), "$.items")).isEmpty();   // el otro reporte también se cierra

        assertThat(resolve(teacher, reportId, "DISMISSED")).hasStatus(409);   // ya resuelto
        assertThat(resolve(teacher, UUID.randomUUID().toString(), "HIDDEN")).hasStatus(404);
        assertThat(notificationTypes(student2)).containsExactly("forum.moderated");
    }

    @Test
    void resolveDismissedKeepsPost() {
        String[] t3 = topicWithReply("Discutible");
        assertThat(report(student, t3[2], "No me gusta")).hasStatusOk();
        String reportId = firstReportId(teacher);
        assertThat(resolve(teacher, reportId, "BORRAR")).hasStatus(422);
        assertThat(resolve(teacher, reportId, "DISMISSED")).hasStatus(204);
        assertThat(TenantApi.<String>json(openTopic(student, t3[0]), "$.posts[1].body")).isEqualTo("Discutible");
        assertThat(count("SELECT count(*) FROM forum_report WHERE id = ?::uuid AND resolution = 'DISMISSED' AND resolved_by = ?",
                reportId, teacherId)).isEqualTo(1);
        assertThat(TenantApi.<List<Object>>json(reports(teacher, ""), "$.items")).isEmpty();
        assertThat(notificationTypes(student2)).isEmpty();
        assertThat(resolve(teacher, reportId, "DISMISSED")).hasStatus(409);
    }

    // ---------------------------------------------------------------- fijar y cerrar

    @Test
    void pinPutsTopicFirst() {
        String older = topic(student, "GENERAL", "Antiguo");
        String newer = topic(student, "GENERAL", "Nuevo");
        assertThat(TenantApi.<String>json(listTopics(student, ""), "$.items[0].id")).isEqualTo(newer);

        var r = api.put(teacher, topicPath(older) + "/pin", "{}");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.pinned")).isTrue();
        assertThat(api.put(teacher, topicPath(older) + "/pin", "{}")).hasStatusOk();   // idempotente
        assertThat(TenantApi.<String>json(listTopics(student, ""), "$.items[0].id")).isEqualTo(older);
        assertThat(wallField(student, older, "pinned")).isEqualTo(true);

        assertThat(api.delete(teacher, topicPath(older) + "/pin")).hasStatusOk();
        assertThat(TenantApi.<String>json(listTopics(student, ""), "$.items[0].id")).isEqualTo(newer);
        assertThat(api.put(teacher, topicPath(UUID.randomUUID().toString()) + "/pin", "{}")).hasStatus(404);
    }

    @Test
    void closeBlocksReplies() {
        String topicId = topic(student, "GENERAL", "Debate");
        String root = rootPost(student, topicId);
        var r = api.put(teacher, topicPath(topicId) + "/close", "{}");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.closed")).isTrue();
        assertThat(count("SELECT count(*) FROM forum_topic WHERE id = ?::uuid AND closed_by = ?", topicId, teacherId)).isEqualTo(1);
        assertThat(reply(student2, topicId, root, "Tarde", List.of())).hasStatus(409);
        assertThat(notificationTypes(student)).containsExactly("forum.moderated");
        assertThat(api.put(teacher, topicPath(topicId) + "/close", "{}")).hasStatusOk();   // idempotente, sin segundo aviso
        assertThat(notificationTypes(student)).containsExactly("forum.moderated");

        assertThat(api.delete(teacher, topicPath(topicId) + "/close")).hasStatusOk();
        assertThat(wallField(student, topicId, "closed")).isEqualTo(false);
        assertThat(count("SELECT count(*) FROM forum_topic WHERE id = ?::uuid AND closed_at IS NULL AND closed_by IS NULL", topicId))
                .isEqualTo(1);
        assertThat(reply(student2, topicId, root, "Ahora sí", List.of())).hasStatus(201);
    }

    // ---------------------------------------------------------------- solo lectura y reactivación

    @Test
    void moderationInReadOnlySpaceIsAllowedExceptPinAndClose() {
        String[] t3 = topicWithReply("Respuesta");
        assertThat(report(student, t3[2], "Antes del cierre")).hasStatusOk();
        String reportId = firstReportId(teacher);
        endCourse();

        assertThat(reports(teacher, "")).hasStatusOk();
        assertThat(resolve(teacher, reportId, "DISMISSED")).hasStatus(204);
        assertThat(hide(teacher, t3[2])).hasStatusOk();
        assertThat(unhide(teacher, t3[2])).hasStatusOk();
        assertThat(api.delete(teacher, post(t3[2]))).hasStatus(204);

        for (String action : List.of("/pin", "/close")) {
            assertThat(api.put(teacher, topicPath(t3[0]) + action, "{}")).hasStatus(409)
                    .bodyJson().extractingPath("$.code").isEqualTo("FORUM_READ_ONLY");
            assertThat(api.delete(teacher, topicPath(t3[0]) + action)).hasStatus(409);
        }
        assertThat(report(student, t3[1], "Después del cierre")).hasStatus(409);   // reportar es una escritura
    }

    @Test
    void reopenEnablesWritesAfterCourseEnd() {
        endCourse();
        assertThat(createSimpleTopic(student, "Tarde")).hasStatus(409);
        assertThat(api.put(admin, forum() + "/reopen", "{}")).hasStatus(204);
        assertThat(api.put(admin, forum() + "/reopen", "{}")).hasStatus(204);   // idempotente
        assertThat(createSimpleTopic(student, "Reabierto")).hasStatus(201);
    }

    @Test
    void reopenDeleteClosesAgain() {
        endCourse();
        assertThat(api.put(admin, forum() + "/reopen", "{}")).hasStatus(204);
        assertThat(createSimpleTopic(student, "Reabierto")).hasStatus(201);
        assertThat(api.delete(admin, forum() + "/reopen")).hasStatus(204);
        assertThat(createSimpleTopic(student, "Otra vez tarde")).hasStatus(409);
    }

    @Test
    void onlyManagerCanReopen() {
        endCourse();
        assertThat(api.put(teacher, forum() + "/reopen", "{}")).hasStatus(403);
        assertThat(api.delete(teacher, forum() + "/reopen")).hasStatus(403);
        assertThat(api.put(student, forum() + "/reopen", "{}")).hasStatus(403);
        assertThat(api.put(outsider, forum() + "/reopen", "{}")).hasStatus(404);
        assertThat(createSimpleTopic(student, "Sigue cerrado")).hasStatus(409);
        assertThat(api.put(admin, forum() + "/reopen", "{}")).hasStatus(204);
    }
}
