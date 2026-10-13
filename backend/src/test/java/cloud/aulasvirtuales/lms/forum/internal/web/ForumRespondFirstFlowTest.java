package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Política {@code RESPOND_FIRST} (Task 8): quien no ha publicado un mensaje vivo en el tema semilla solo ve la consigna y lo suyo;
 * los mensajes de los demás no aparecen en el hilo ni en ninguna superficie derivada (recuentos, última actividad, no leídos,
 * reacciones, adjuntos, búsqueda, cursores, avisos), y un id oculto se comporta exactamente como uno inexistente. Moderadores y
 * docentes lo ven todo; las demás políticas y el muro no cambian.
 */
class ForumRespondFirstFlowTest extends ForumFlowSupport {

    /** Moderador sin {@code course:update} (rol assistant: forum:moderate). */
    String assistant;

    /** Espacio RESPOND_FIRST, su tema semilla y la raíz (la consigna). */
    String sp;
    String seed;
    String root;

    @BeforeEach
    void respondFirstActivity() {
        UUID assistantId = UUID.fromString(api.createUser(admin, "ayudante"));
        enrol(assistantId, "assistant");
        assistant = api.login("ayudante", "ClaveUser123");
        sp = activityWith("RESPOND_FIRST");
        seed = TenantApi.json(api.get(teacher, space(sp) + "/topics"), "$.items[0].id");
        root = TenantApi.json(api.get(teacher, space(sp) + "/topics/" + seed), "$.posts[0].id");
    }

    // ---------------------------------------------------------------- utilidades

    private String space(String spaceId) { return forum() + "/spaces/" + spaceId; }

    private String activityWith(String policy) {
        var section = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Sec " + policy + "\"}");
        assertThat(section).hasStatus(201);
        String sectionId = TenantApi.json(section, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        var created = api.post(teacher, forum() + "/activities",
                "{\"sectionId\":\"%s\",\"title\":\"Act %s\",\"prompt\":\"Consigna del debate\",\"policy\":\"%s\",\"acceptAnswers\":false}"
                        .formatted(sectionId, policy, policy));
        assertThat(created).hasStatus(201);
        assertThat(api.put(teacher, "/api/tenant/items/" + TenantApi.json(created, "$.itemId") + "/publication",
                "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return TenantApi.json(created, "$.spaceId");
    }

    private MvcTestResult replyIn(String token, String spaceId, String topicId, String parentId, String body, List<UUID> files) {
        return api.post(token, space(spaceId) + "/topics/" + topicId + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"%s\",\"attachmentIds\":%s}".formatted(parentId, body, ids(files)));
    }

    private String replyOkIn(String token, String spaceId, String topicId, String parentId, String body) {
        var r = replyIn(token, spaceId, topicId, parentId, body, List.of());
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String rfReply(String token, String parentId, String body) { return replyOkIn(token, sp, seed, parentId, body); }

    private String teacherTopic(String spaceId, String category, String title, String body) {
        var r = api.post(teacher, space(spaceId) + "/topics",
                "{\"category\":\"%s\",\"title\":\"%s\",\"body\":\"%s\",\"attachmentIds\":[]}".formatted(category, title, body));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.topic.id");
    }

    private MvcTestResult list(String token, String spaceId, String query) { return api.get(token, space(spaceId) + "/topics" + query); }

    private List<String> topicIds(String token, String spaceId) { return TenantApi.json(list(token, spaceId, ""), "$.items[*].id"); }

    private MvcTestResult open(String token, String spaceId, String topicId, String query) {
        return api.get(token, space(spaceId) + "/topics/" + topicId + query);
    }

    private List<String> postIds(String token, String spaceId, String topicId) {
        var r = open(token, spaceId, topicId, "");
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.posts[*].id");
    }

    private MvcTestResult search(String token, String spaceId, String q) {
        return mvc.get().uri(space(spaceId) + "/search").header("Host", t.host()).header("Authorization", "Bearer " + token)
                .param("q", q).exchange();
    }

    private String postPath(String id) { return space(sp) + "/posts/" + id; }

    private int notifications(UUID userId, String type) { return notificationParams(userId, type).size(); }

    /** Actividad típica: la otra alumna responde (con adjunto y reacción), la docente responde y abre un tema propio. */
    record Others(String student2Reply, String teacherReply, String teacherTopic, UUID asset) { }

    private Others othersParticipate() {
        UUID asset = attachment(student2Id, "secreto.png");
        var r2 = replyIn(student2, sp, seed, root, "Respuesta privada de la otra alumna sobre fotosintesis", List.of(asset));
        assertThat(r2).hasStatus(201);
        String reply2 = TenantApi.json(r2, "$.id");
        assertThat(api.put(student2, postPath(root) + "/reaction", "{\"kind\":\"HELPED\"}")).hasStatusOk();
        String teacherReply = rfReply(teacher, reply2, "Comentario docente sobre fotosintesis");
        String topic = teacherTopic(sp, "GENERAL", "Tema de la docente", "Material extra de fotosintesis");
        return new Others(reply2, teacherReply, topic, asset);
    }

    // ---------------------------------------------------------------- matriz

    @Test
    void studentWithoutOwnReplySeesOnlyThePrompt() {
        Others o = othersParticipate();

        assertThat(topicIds(student, sp)).containsExactly(seed);
        var opened = open(student, sp, seed, "");
        assertThat(opened).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(opened, "$.posts[*].id")).containsExactly(root);
        assertThat(TenantApi.<String>json(opened, "$.posts[0].body")).isEqualTo("Consigna del debate");
        assertThat(TenantApi.<Integer>json(opened, "$.topic.replyCount")).isZero();
        String body = TenantApi.body(opened);
        assertThat(body).doesNotContain(o.student2Reply(), o.teacherReply(), "otra alumna", "Comentario docente", o.asset().toString());

        // El tema de la docente (no semilla) también es «de otros»: 404 como uno inexistente.
        assertThat(open(student, sp, o.teacherTopic(), "")).hasStatus(404);
        assertThat(open(student, sp, UUID.randomUUID().toString(), "")).hasStatus(404);
    }

    @Test
    void studentAfterReplySeesEverything() {
        Others o = othersParticipate();
        String mine = rfReply(student, root, "Mi respuesta");

        assertThat(topicIds(student, sp)).containsExactlyInAnyOrder(seed, o.teacherTopic());
        var opened = open(student, sp, seed, "");
        assertThat(TenantApi.<List<String>>json(opened, "$.posts[*].id"))
                .containsExactly(root, mine, o.student2Reply(), o.teacherReply());   // raíz, comentarios del más nuevo al más viejo y la respuesta anidada tras su comentario
        assertThat(TenantApi.<Integer>json(opened, "$.topic.replyCount")).isEqualTo(3);
        assertThat(TenantApi.<List<String>>json(opened, "$.posts[2].attachments[*].assetId")).containsExactly(o.asset().toString());
        assertThat(TenantApi.<Integer>json(opened, "$.posts[0].reactions.counts.HELPED")).isEqualTo(1);
        assertThat(open(student, sp, o.teacherTopic(), "")).hasStatusOk();
    }

    @Test
    void deletingOwnReplyRestoresRestriction() {
        Others o = othersParticipate();
        String mine = rfReply(student, root, "Mi respuesta");
        assertThat(postIds(student, sp, seed)).hasSize(4);

        assertThat(api.delete(student, postPath(mine))).hasStatus(204);
        assertThat(postIds(student, sp, seed)).containsExactly(root);
        assertThat(topicIds(student, sp)).containsExactly(seed);

        // Con respuestas queda una lápida: tampoco cuenta como participación (ni se muestra la propia lápida).
        String again = rfReply(student, root, "Otra respuesta mía");
        String answered = rfReply(student2, again, "Te contesto");
        assertThat(api.delete(student, postPath(again))).hasStatus(204);
        assertThat(postIds(student, sp, seed)).containsExactly(root);
        assertThat(TenantApi.body(open(student, sp, seed, ""))).doesNotContain(answered, again, o.student2Reply());
    }

    @Test
    void teacherAndModeratorSeeAll() {
        Others o = othersParticipate();
        for (String token : List.of(teacher, assistant)) {
            assertThat(topicIds(token, sp)).containsExactlyInAnyOrder(seed, o.teacherTopic());
            assertThat(postIds(token, sp, seed)).containsExactly(root, o.student2Reply(), o.teacherReply());
            assertThat(TenantApi.<List<Object>>json(search(token, sp, "fotosintesis"), "$.items[*].postId")).hasSize(3);
        }
    }

    @Test
    void repliesCountAndLastActivityDoNotLeak() {
        var before = open(student, sp, seed, "");   // marca leído
        assertThat(before).hasStatusOk();
        Object lastBefore = TenantApi.json(before, "$.topic.lastActivityAt");

        othersParticipate();

        var listed = list(student, sp, "");
        assertThat(TenantApi.<Integer>json(listed, "$.items[0].replyCount")).isZero();
        assertThat(TenantApi.<Object>json(listed, "$.items[0].lastActivityAt")).isEqualTo(lastBefore);
        assertThat(TenantApi.<Boolean>json(listed, "$.items[0].unread")).isFalse();
        var opened = open(student, sp, seed, "");
        assertThat(TenantApi.<Integer>json(opened, "$.topic.replyCount")).isZero();
        assertThat(TenantApi.<Object>json(opened, "$.topic.lastActivityAt")).isEqualTo(lastBefore);

        // Para quien sí participó, la verdad: 3 respuestas y la última actividad posterior.
        rfReply(student2, root, "Otra más");
        var full = list(student2, sp, "?limit=50");
        assertThat(TenantApi.<List<Integer>>json(full, "$.items[?(@.id=='" + seed + "')].replyCount")).containsExactly(3);
    }

    @Test
    void reactionsAndAttachmentsOfOthersHidden() {
        Others o = othersParticipate();
        assertThat(api.put(teacher, postPath(root) + "/reaction", "{\"kind\":\"LIKE\"}")).hasStatusOk();

        // Reacciones de otros a la consigna: invisibles en el hilo y en el listado.
        var opened = open(student, sp, seed, "");
        assertThat(TenantApi.<Integer>json(opened, "$.posts[0].reactions.counts.LIKE")).isZero();
        assertThat(TenantApi.<Integer>json(opened, "$.posts[0].reactions.counts.HELPED")).isZero();
        assertThat(TenantApi.<Integer>json(list(student, sp, ""), "$.items[0].reactions.HELPED")).isZero();
        assertThat(TenantApi.<Integer>json(list(student, sp, ""), "$.items[0].reactions.LIKE")).isZero();

        // La suya sí cuenta (y la respuesta de reaccionar tampoco filtra las ajenas).
        var reacted = api.put(student, postPath(root) + "/reaction", "{\"kind\":\"LIKE\"}");
        assertThat(reacted).hasStatusOk();
        assertThat(TenantApi.<Integer>json(reacted, "$.reactions.counts.LIKE")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(reacted, "$.reactions.counts.HELPED")).isZero();
        assertThat(TenantApi.<String>json(reacted, "$.reactions.mine")).isEqualTo("LIKE");

        // Adjuntos ajenos: ni el id del asset ni una URL suya.
        assertThat(TenantApi.body(open(student, sp, seed, ""))).doesNotContain(o.asset().toString(), "secreto.png");

        // Reaccionar o reportar un mensaje oculto es 404, igual que uno inexistente.
        String missing = UUID.randomUUID().toString();
        for (String id : List.of(o.student2Reply(), missing)) {
            assertThat(api.put(student, postPath(id) + "/reaction", "{\"kind\":\"LIKE\"}")).hasStatus(404);
            assertThat(api.delete(student, postPath(id) + "/reaction")).hasStatus(404);
            assertThat(api.post(student, postPath(id) + "/report", "{\"reason\":\"spam\"}")).hasStatus(404);
        }
    }

    @Test
    void searchDoesNotReturnOthersRepliesBeforeParticipating() {
        Others o = othersParticipate();

        var hits = search(student, sp, "fotosintesis");
        assertThat(hits).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(hits, "$.items")).isEmpty();
        assertThat(TenantApi.<Object>json(hits, "$.nextCursor")).isNull();
        assertThat(TenantApi.body(hits)).doesNotContain(o.student2Reply(), "otra alumna");
        // La consigna sí se encuentra.
        assertThat(TenantApi.<List<String>>json(search(student, sp, "consigna"), "$.items[*].postId")).containsExactly(root);

        rfReply(student, root, "Ya respondo");
        assertThat(TenantApi.<List<String>>json(search(student, sp, "fotosintesis"), "$.items[*].postId"))
                .containsExactlyInAnyOrder(o.student2Reply(), o.teacherReply(), TenantApi.json(open(student, sp, o.teacherTopic(), ""), "$.posts[0].id"));
    }

    @Test
    void paginationCursorDoesNotRevealHiddenIds() {
        othersParticipate();
        teacherTopic(sp, "GENERAL", "Otro tema 1", "Cuerpo");
        teacherTopic(sp, "GENERAL", "Otro tema 2", "Cuerpo");
        rfReply(student2, root, "Segunda de la otra");

        // Temas: solo la semilla y sin cursor (no queda nada visible detrás).
        var topics = list(student, sp, "?limit=1");
        assertThat(TenantApi.<List<String>>json(topics, "$.items[*].id")).containsExactly(seed);
        assertThat(TenantApi.<Object>json(topics, "$.nextCursor")).isNull();
        // Mensajes: solo la consigna y sin cursor.
        var posts = open(student, sp, seed, "?limit=1");
        assertThat(TenantApi.<List<String>>json(posts, "$.posts[*].id")).containsExactly(root);
        assertThat(TenantApi.<Object>json(posts, "$.nextCursor")).isNull();

        // Quien participa sí pagina (control: hay más filas detrás).
        assertThat(TenantApi.<Object>json(list(student2, sp, "?limit=1"), "$.nextCursor")).isNotNull();
        assertThat(TenantApi.<Object>json(open(student2, sp, seed, "?limit=1"), "$.nextCursor")).isNotNull();
    }

    @Test
    void notificationOfReplyOnlyToRecipientsWhoMaySee() {
        // Anuncio en la actividad: lo recibe quien participó (y quien modera), no quien solo ve la consigna.
        rfReply(student2, root, "Participo");
        teacherTopic(sp, "ANNOUNCEMENTS", "Aviso de la actividad", "Recordatorio");
        assertThat(notifications(student2Id, "forum.announcement")).isEqualTo(1);
        assertThat(notifications(studentId, "forum.announcement")).isZero();

        // Respuesta a un mensaje propio ya eliminado (lápida): quien ya no participa no recibe el aviso.
        String mine = rfReply(student, root, "Mi respuesta");
        rfReply(student2, mine, "Te respondo");
        assertThat(notifications(studentId, "forum.reply")).isEqualTo(1);   // participaba: lo ve
        assertThat(api.delete(student, postPath(mine))).hasStatus(204);
        assertThat(replyIn(student2, sp, seed, mine, "Respondo a la lapida", List.of())).hasStatus(201);
        assertThat(notifications(studentId, "forum.reply")).isEqualTo(1);

        // La docente (autora de la consigna) sí recibe los avisos de respuesta.
        assertThat(notifications(teacherId, "forum.reply")).isGreaterThanOrEqualTo(2);
    }

    @Test
    void otherPoliciesUnaffected() {
        // SINGLE_DEBATE: sin responder se ve todo.
        String sd = activityWith("SINGLE_DEBATE");
        String sdSeed = TenantApi.json(api.get(teacher, space(sd) + "/topics"), "$.items[0].id");
        String sdRoot = TenantApi.json(api.get(teacher, space(sd) + "/topics/" + sdSeed), "$.posts[0].id");
        String other = replyOkIn(student2, sd, sdSeed, sdRoot, "Respuesta visible");
        assertThat(postIds(student, sd, sdSeed)).containsExactly(sdRoot, other);
        assertThat(TenantApi.<Integer>json(list(student, sd, ""), "$.items[0].replyCount")).isEqualTo(1);

        // OPEN: el tema de la otra alumna se ve.
        String op = activityWith("OPEN");
        var created = api.post(student2, space(op) + "/topics",
                "{\"category\":\"GENERAL\",\"title\":\"Abierto\",\"body\":\"Cuerpo abierto\",\"attachmentIds\":[]}");
        assertThat(created).hasStatus(201);
        assertThat(topicIds(student, op)).containsExactly(TenantApi.<String>json(created, "$.topic.id"));

        // Muro: igual que siempre.
        String wallTopic = topic(student2, "GENERAL", "Del muro");
        String wallReply = replyOk(student2, wallTopic, rootPost(student2, wallTopic), "Respuesta del muro");
        assertThat(TenantApi.<List<String>>json(openTopic(student, wallTopic), "$.posts[*].id")).contains(wallReply);
        assertThat(wallField(student, wallTopic, "replyCount")).isEqualTo(1);
    }

    @Test
    void rejectedTimingOrCountSideChannels() {
        // Una alumna que nunca participó: su listado y su hilo son idénticos antes y después de que otros participen.
        open(student, sp, seed, "");               // marca leído
        String listBefore = TenantApi.body(list(student, sp, ""));
        String threadBefore = TenantApi.body(open(student, sp, seed, ""));

        Others o = othersParticipate();
        String pinned = teacherTopic(sp, "GENERAL", "Fijado", "Cuerpo");
        assertThat(api.put(teacher, space(sp) + "/topics/" + pinned + "/pin", "{}")).hasStatusOk();
        assertThat(api.put(teacher, postPath(root) + "/reaction", "{\"kind\":\"CELEBRATE\"}")).hasStatusOk();

        assertThat(TenantApi.body(list(student, sp, ""))).isEqualTo(listBefore);
        assertThat(TenantApi.body(open(student, sp, seed, ""))).isEqualTo(threadBefore);

        // Un id oculto se comporta como uno inexistente en todas las rutas por id.
        String missing = UUID.randomUUID().toString();
        for (String id : List.of(o.student2Reply(), missing)) {
            assertThat(api.put(student, postPath(id), "{\"body\":\"x\"}")).hasStatus(404);
            assertThat(api.delete(student, postPath(id))).hasStatus(404);
            assertThat(replyIn(student, sp, seed, id, "Respondo", List.of())).hasStatus(422);
        }
        for (String topicId : List.of(o.teacherTopic(), missing)) {
            assertThat(open(student, sp, topicId, "")).hasStatus(404);
            assertThat(replyIn(student, sp, topicId, root, "Respondo", List.of())).hasStatus(404);
        }
        // Responder a un id oculto no cuenta como participación (nada se insertó).
        assertThat(postIds(student, sp, seed)).containsExactly(root);
    }
}
