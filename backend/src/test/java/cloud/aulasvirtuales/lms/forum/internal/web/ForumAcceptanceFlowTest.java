package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Respuesta aceptada (Task 9): el autor del tema o un moderador marca una respuesta (una por tema; marcar otra reemplaza) en una
 * actividad con {@code accept_answers}; solo con espacio escribible; y bajo {@code RESPOND_FIRST} no revela nada oculto.
 */
class ForumAcceptanceFlowTest extends ForumFlowSupport {

    private String space(String spaceId) { return forum() + "/spaces/" + spaceId; }

    /** Actividad con la política dada y la opción de respuesta aceptada; devuelve el id de su espacio. */
    private String activityWith(String policy, boolean acceptAnswers) {
        var section = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Sec " + policy + "\"}");
        assertThat(section).hasStatus(201);
        String sectionId = TenantApi.json(section, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        var created = api.post(teacher, forum() + "/activities",
                "{\"sectionId\":\"%s\",\"title\":\"Act %s\",\"prompt\":\"Consigna\",\"policy\":\"%s\",\"acceptAnswers\":%s}"
                        .formatted(sectionId, policy, policy, acceptAnswers));
        assertThat(created).hasStatus(201);
        assertThat(api.put(teacher, "/api/tenant/items/" + TenantApi.json(created, "$.itemId") + "/publication",
                "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return TenantApi.json(created, "$.spaceId");
    }

    private String topicIn(String token, String sp, String title) {
        var r = api.post(token, space(sp) + "/topics",
                "{\"category\":\"QUESTIONS\",\"title\":\"%s\",\"body\":\"Cuerpo\",\"attachmentIds\":[]}".formatted(title));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.topic.id");
    }

    private String rootOf(String token, String sp, String topic) {
        return TenantApi.json(api.get(token, space(sp) + "/topics/" + topic), "$.posts[0].id");
    }

    private String replyIn(String token, String sp, String topic, String body) {
        var r = api.post(token, space(sp) + "/topics/" + topic + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"%s\",\"attachmentIds\":[]}".formatted(rootOf(token, sp, topic), body));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private MvcTestResult accept(String token, String sp, String topic, String postId) {
        return api.put(token, space(sp) + "/topics/" + topic + "/accepted", "{\"postId\":\"%s\"}".formatted(postId));
    }

    private MvcTestResult unaccept(String token, String sp, String topic) {
        return api.delete(token, space(sp) + "/topics/" + topic + "/accepted");
    }

    private List<String> acceptedPosts(String token, String sp, String topic) {
        return TenantApi.json(api.get(token, space(sp) + "/topics/" + topic), "$.posts[?(@.accepted==true)].id");
    }

    private Boolean resolvedOpen(String token, String sp, String topic) {
        return TenantApi.json(api.get(token, space(sp) + "/topics/" + topic), "$.topic.resolved");
    }

    private Boolean resolvedInList(String token, String sp, String topic) {
        List<Boolean> v = TenantApi.json(api.get(token, space(sp) + "/topics"), "$.items[?(@.id=='" + topic + "')].resolved");
        return v.isEmpty() ? null : v.get(0);
    }

    private int acceptedInDb(String topic) {
        int[] out = new int[1];
        tenantSql(j -> out[0] = j.queryForObject("SELECT count(*) FROM forum_post WHERE topic_id = ?::uuid AND accepted_at IS NOT NULL",
                Integer.class, topic));
        return out[0];
    }

    private void assertCode(MvcTestResult r, int status, String code) {
        assertThat(r).hasStatus(status).bodyJson().extractingPath("$.code").isEqualTo(code);
    }

    @Test
    void topicAuthorAcceptsAnswer() {
        String sp = activityWith("OPEN", true);
        String topic = topicIn(student, sp, "Duda");
        String reply = replyIn(student2, sp, topic, "Respuesta");

        var r = accept(student, sp, topic, reply);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.accepted")).isTrue();
        assertThat(acceptedPosts(student2, sp, topic)).containsExactly(reply);
    }

    @Test
    void moderatorAccepts() {
        String sp = activityWith("OPEN", true);
        String topic = topicIn(student, sp, "Duda");
        String reply = replyIn(student2, sp, topic, "Respuesta");

        assertThat(accept(teacher, sp, topic, reply)).hasStatusOk();
        assertThat(acceptedPosts(student, sp, topic)).containsExactly(reply);
    }

    @Test
    void otherStudentCannotAccept() {
        String sp = activityWith("OPEN", true);
        String topic = topicIn(student, sp, "Duda");
        String reply = replyIn(student2, sp, topic, "Respuesta");

        assertThat(accept(student2, sp, topic, reply)).hasStatus(403);   // ni siquiera la propia respuesta
        assertThat(unaccept(student2, sp, topic)).hasStatus(403);
        assertThat(acceptedInDb(topic)).isZero();
    }

    @Test
    void acceptWithoutOptionIs409() {
        String sp = activityWith("OPEN", false);
        String topic = topicIn(student, sp, "Duda");
        String reply = replyIn(student2, sp, topic, "Respuesta");

        assertCode(accept(student, sp, topic, reply), 409, "FORUM_POLICY");
        assertCode(accept(teacher, sp, topic, reply), 409, "FORUM_POLICY");
        assertThat(acceptedInDb(topic)).isZero();
    }

    @Test
    void acceptingAnotherReplacesThePrevious() {
        String sp = activityWith("OPEN", true);
        String topic = topicIn(student, sp, "Duda");
        String first = replyIn(student2, sp, topic, "Primera");
        String second = replyIn(teacher, sp, topic, "Segunda");

        assertThat(accept(student, sp, topic, first)).hasStatusOk();
        assertThat(accept(student, sp, topic, second)).hasStatusOk();
        assertThat(acceptedPosts(student, sp, topic)).containsExactly(second);
        assertThat(accept(student, sp, topic, second)).hasStatusOk();   // repetir es idempotente
        assertThat(acceptedInDb(topic)).isEqualTo(1);
    }

    @Test
    void twoConcurrentAcceptancesLeaveOne() throws Exception {
        String sp = activityWith("OPEN", true);
        String topic = topicIn(student, sp, "Duda");
        String a = replyIn(student2, sp, topic, "A");
        String b = replyIn(teacher, sp, topic, "B");
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<Integer>> calls = List.of(
                    () -> { go.await(); return accept(student, sp, topic, a).getResponse().getStatus(); },
                    () -> { go.await(); return accept(teacher, sp, topic, b).getResponse().getStatus(); });
            List<Future<Integer>> futures = calls.stream().map(pool::submit).toList();
            go.countDown();
            assertThat(List.of(futures.get(0).get(), futures.get(1).get())).containsExactly(200, 200);
        } finally {
            pool.shutdownNow();
        }
        assertThat(acceptedInDb(topic)).isEqualTo(1);
        assertThat(acceptedPosts(student, sp, topic)).hasSize(1);
    }

    @Test
    void hiddenOrDeletedPostCannotBeAccepted() {
        String sp = activityWith("OPEN", true);
        String topic = topicIn(student, sp, "Duda");
        String hidden = replyIn(student2, sp, topic, "Oculta");
        String deleted = replyIn(student2, sp, topic, "Borrada");
        String good = replyIn(teacher, sp, topic, "Buena");
        // «Borrada» conserva una respuesta: queda como lápida
        assertThat(api.post(teacher, space(sp) + "/topics/" + topic + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"Hija\",\"attachmentIds\":[]}".formatted(deleted))).hasStatus(201);
        assertThat(api.delete(student2, space(sp) + "/posts/" + deleted)).hasStatus(204);
        assertThat(api.post(teacher, space(sp) + "/posts/" + hidden + "/hide", "{}")).hasStatusOk();

        assertThat(accept(student, sp, topic, hidden)).hasStatus(404);
        assertThat(accept(teacher, sp, topic, hidden)).hasStatus(404);   // ni siquiera quien modera
        assertThat(accept(student, sp, topic, deleted)).hasStatus(404);
        assertThat(acceptedInDb(topic)).isZero();

        // Ocultar lo aceptado lo deja sin marca para todos; al mostrarlo vuelve
        assertThat(accept(student, sp, topic, good)).hasStatusOk();
        assertThat(api.post(teacher, space(sp) + "/posts/" + good + "/hide", "{}")).hasStatusOk();
        assertThat(acceptedPosts(student2, sp, topic)).isEmpty();
        assertThat(resolvedOpen(student2, sp, topic)).isFalse();
        assertThat(resolvedInList(student2, sp, topic)).isFalse();
        assertThat(api.post(teacher, space(sp) + "/posts/" + good + "/unhide", "{}")).hasStatusOk();
        assertThat(acceptedPosts(student2, sp, topic)).containsExactly(good);
        assertThat(resolvedInList(student2, sp, topic)).isTrue();
    }

    @Test
    void postOfAnotherTopicIs404() {
        String sp = activityWith("OPEN", true);
        String topic = topicIn(student, sp, "Duda");
        String other = topicIn(student2, sp, "Otra");
        String foreign = replyIn(teacher, sp, other, "De otro tema");

        assertThat(accept(student, sp, topic, foreign)).hasStatus(404);
        assertThat(accept(student, sp, topic, java.util.UUID.randomUUID().toString())).hasStatus(404);
        assertThat(acceptedInDb(topic)).isZero();
        assertThat(acceptedInDb(other)).isZero();
    }

    @Test
    void acceptedAppearsFirstInTopicView() {
        // Los comentarios van del más nuevo al más viejo (la aceptada no sube): la respuesta aceptada se señala con `accepted` y el tema con `resolved`.
        String sp = activityWith("OPEN", true);
        String topic = topicIn(student, sp, "Duda");
        String first = replyIn(student2, sp, topic, "Primera");
        String second = replyIn(teacher, sp, topic, "Segunda");
        assertThat(resolvedOpen(student, sp, topic)).isFalse();
        assertThat(resolvedInList(student, sp, topic)).isFalse();

        assertThat(accept(student, sp, topic, second)).hasStatusOk();

        var opened = api.get(student, space(sp) + "/topics/" + topic);
        assertThat(TenantApi.<List<String>>json(opened, "$.posts[*].id")).endsWith(second, first);
        assertThat(TenantApi.<List<Boolean>>json(opened, "$.posts[*].accepted")).containsExactly(false, true, false);
        assertThat(TenantApi.<Boolean>json(opened, "$.topic.resolved")).isTrue();
        assertThat(resolvedInList(student, sp, topic)).isTrue();
    }

    @Test
    void acceptInClosedActivityIs409() {
        String sp = activityWith("OPEN", true);
        String topic = topicIn(student, sp, "Duda");
        String reply = replyIn(student2, sp, topic, "Respuesta");
        assertThat(accept(student, sp, topic, reply)).hasStatusOk();
        String other = replyIn(student2, sp, topic, "Otra");
        tenantSql(j -> j.update("UPDATE forum_activity SET close_at = now() - interval '1 hour' WHERE space_id = ?::uuid", sp));

        assertCode(accept(student, sp, topic, other), 409, "FORUM_READ_ONLY");
        assertCode(accept(teacher, sp, topic, other), 409, "FORUM_READ_ONLY");
        assertCode(unaccept(student, sp, topic), 409, "FORUM_READ_ONLY");
        assertThat(acceptedPosts(student, sp, topic)).containsExactly(reply);
    }

    @Test
    void removeAcceptance() {
        String sp = activityWith("OPEN", true);
        String topic = topicIn(student, sp, "Duda");
        String reply = replyIn(student2, sp, topic, "Respuesta");
        assertThat(accept(student, sp, topic, reply)).hasStatusOk();

        assertThat(unaccept(student2, sp, topic)).hasStatus(403);
        assertThat(unaccept(student, sp, topic)).hasStatus(204);
        assertThat(acceptedPosts(student, sp, topic)).isEmpty();
        assertThat(resolvedOpen(student, sp, topic)).isFalse();
        assertThat(unaccept(student, sp, topic)).hasStatus(204);   // idempotente
        assertThat(accept(teacher, sp, topic, reply)).hasStatusOk();
        assertThat(unaccept(teacher, sp, topic)).hasStatus(204);
        assertThat(acceptedInDb(topic)).isZero();
    }

    private Object acceptedAnswersInReport(String sp, String username) {
        List<Object> v = TenantApi.json(api.get(teacher, forum() + "/activities/" + sp + "/participation?limit=50"),
                "$.items[?(@.username=='" + username + "')].acceptedAnswers");
        return v.isEmpty() ? null : v.get(0);
    }

    @Test
    void disablingAcceptAnswersHidesMarksWithoutErasingThem() {
        String sp = activityWith("OPEN", true);
        String topic = topicIn(student, sp, "Duda");
        String reply = replyIn(student2, sp, topic, "Respuesta");
        assertThat(accept(student, sp, topic, reply)).hasStatusOk();
        assertThat(acceptedAnswersInReport(sp, "alumno2")).isEqualTo(1);

        // la docente apaga la opción: la marca deja de mostrarse (tema, mensaje e informe) pero sigue guardada
        assertThat(api.put(teacher, forum() + "/activities/" + sp, "{\"acceptAnswers\":false}")).hasStatusOk();
        assertThat(acceptedPosts(student2, sp, topic)).isEmpty();
        assertThat(resolvedOpen(student2, sp, topic)).isFalse();
        assertThat(resolvedInList(teacher, sp, topic)).isFalse();
        assertThat(acceptedAnswersInReport(sp, "alumno2")).isEqualTo(0);
        assertThat(acceptedInDb(topic)).isEqualTo(1);
        // quitarla sigue exigiendo la opción
        assertCode(unaccept(student, sp, topic), 409, "FORUM_POLICY");

        // al volver a encenderla, la marca reaparece
        assertThat(api.put(teacher, forum() + "/activities/" + sp, "{\"acceptAnswers\":true}")).hasStatusOk();
        assertThat(acceptedPosts(student2, sp, topic)).containsExactly(reply);
        assertThat(resolvedInList(student, sp, topic)).isTrue();
        assertThat(acceptedAnswersInReport(sp, "alumno2")).isEqualTo(1);
    }

    @Test
    void tombstoningAcceptedPostClearsTheMarkColumns() {
        String sp = activityWith("OPEN", true);
        String topic = topicIn(student, sp, "Duda");
        String reply = replyIn(student2, sp, topic, "Respuesta");
        assertThat(api.post(teacher, space(sp) + "/topics/" + topic + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"Hija\",\"attachmentIds\":[]}".formatted(reply))).hasStatus(201);
        assertThat(accept(student, sp, topic, reply)).hasStatusOk();

        assertThat(api.delete(student2, space(sp) + "/posts/" + reply)).hasStatus(204);   // con respuesta: lápida

        tenantSql(j -> assertThat(j.queryForObject(
                "SELECT deleted_at IS NOT NULL AND accepted_at IS NULL AND accepted_by IS NULL FROM forum_post WHERE id = ?::uuid",
                Boolean.class, reply)).isTrue());
        assertThat(acceptedInDb(topic)).isZero();
    }

    @Test
    void wallTopicsHaveNoAcceptedAnswer() {
        String wallTopic = topic(student, "QUESTIONS", "Muro");
        assertThat(TenantApi.<Boolean>json(openTopic(student, wallTopic), "$.topic.resolved")).isFalse();
        assertThat(TenantApi.<Boolean>json(openTopic(student, wallTopic), "$.posts[0].accepted")).isFalse();
    }

    @Test
    void acceptedAnswerNotLeakedUnderRespondFirst() {
        String sp = activityWith("RESPOND_FIRST", true);
        String seed = TenantApi.json(api.get(teacher, space(sp) + "/topics"), "$.items[0].id");
        String root = rootOf(teacher, sp, seed);
        String reply2 = replyOnSeed(student2, sp, seed, root, "Respuesta de la otra alumna");
        assertThat(accept(teacher, sp, seed, reply2)).hasStatusOk();

        // quien aún no participó (restringida) no ve ni la respuesta ni que haya una aceptada
        var restricted = api.get(student, space(sp) + "/topics/" + seed);
        assertThat(TenantApi.<Boolean>json(restricted, "$.topic.resolved")).isFalse();
        assertThat(TenantApi.<List<String>>json(restricted, "$.posts[*].id")).containsExactly(root);
        assertThat(TenantApi.body(restricted)).doesNotContain(reply2);
        assertThat(resolvedInList(student, sp, seed)).isFalse();
        assertThat(accept(student, sp, seed, reply2)).hasStatus(403);   // no es autora de la consigna
        assertThat(unaccept(student, sp, seed)).hasStatus(403);

        // quien sí participó, la docente y la autora lo ven
        assertThat(resolvedInList(student2, sp, seed)).isTrue();
        assertThat(acceptedPosts(student2, sp, seed)).containsExactly(reply2);
        assertThat(acceptedPosts(teacher, sp, seed)).containsExactly(reply2);

        // al participar deja de estar restringida y ve la marca
        replyOnSeed(student, sp, seed, root, "Mi respuesta");
        assertThat(acceptedPosts(student, sp, seed)).containsExactly(reply2);
        assertThat(resolvedInList(student, sp, seed)).isTrue();
    }

    private List<String> acceptedNotices(String token) {
        return TenantApi.json(api.get(token, "/api/tenant/notifications"), "$.items[?(@.type=='forum.answer-accepted')].link");
    }

    @Test
    void answerAcceptedNotifiesAuthorNotSelf() {
        String sp = activityWith("OPEN", true);
        String topic = topicIn(student, sp, "Duda");
        String reply = replyIn(student2, sp, topic, "Respuesta");
        String own = replyIn(student, sp, topic, "Mi propia respuesta");

        assertThat(accept(student, sp, topic, reply)).hasStatusOk();
        assertThat(accept(student, sp, topic, reply)).hasStatusOk();   // idempotente: no vuelve a avisar
        assertThat(acceptedNotices(student2)).hasSize(1);
        assertThat(acceptedNotices(student2).get(0)).startsWith("/courses/" + courseId + "/community/activities/").endsWith("/" + topic);

        // quien acepta su propia respuesta no se avisa a sí mismo
        assertThat(accept(student, sp, topic, own)).hasStatusOk();
        assertThat(acceptedNotices(student)).isEmpty();
        assertThat(acceptedNotices(student2)).hasSize(1);
    }

    @Test
    void replacementAmongParticipantsUnderRespondFirst() {
        String sp = activityWith("RESPOND_FIRST", true);
        String seed = TenantApi.json(api.get(teacher, space(sp) + "/topics"), "$.items[0].id");
        String root = rootOf(teacher, sp, seed);
        String mine = replyOnSeed(student, sp, seed, root, "Mía");
        String theirs = replyOnSeed(student2, sp, seed, root, "Suya");
        assertThat(accept(teacher, sp, seed, theirs)).hasStatusOk();
        assertThat(accept(teacher, sp, seed, mine)).hasStatusOk();   // reemplaza
        assertThat(acceptedPosts(student2, sp, seed)).containsExactly(mine);
    }

    private String replyOnSeed(String token, String sp, String seed, String parent, String body) {
        var r = api.post(token, space(sp) + "/topics/" + seed + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"%s\",\"attachmentIds\":[]}".formatted(parent, body));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }
}
