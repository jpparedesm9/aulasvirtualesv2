package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.forum.ForumActivityFixture;
import cloud.aulasvirtuales.lms.forum.internal.SpaceRef;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Las rutas del motor bajo {@code /forum/spaces/{spaceId}}: mismas reglas que el muro, sobre un espacio de actividad. */
class ForumSpaceRoutesTest extends ForumFlowSupport {

    private String space(UUID spaceId) { return forum() + "/spaces/" + spaceId; }

    private String topicOn(UUID spaceId, String token, String title) {
        var r = api.post(token, space(spaceId) + "/topics",
                "{\"category\":\"GENERAL\",\"title\":\"%s\",\"body\":\"Cuerpo de %s\",\"attachmentIds\":[]}".formatted(title, title));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.topic.id");
    }

    private List<String> links(UUID userId, String type) {
        List<String> out = new ArrayList<>();
        tenantSql(j -> out.addAll(j.queryForList("SELECT link FROM notification WHERE user_id = ? AND type = ? ORDER BY created_at, id",
                String.class, userId, type)));
        return out;
    }

    @Test
    void topicLifecycleWorksOnActivitySpace() {
        UUID sp = activitySpace("Debate 1");
        String topicId = topicOn(sp, student, "Mi postura");

        // el tema vive en la actividad, no en el muro
        assertThat(TenantApi.<List<Object>>json(api.get(student, space(sp) + "/topics"), "$.items[*].id")).containsExactly(topicId);
        assertThat(TenantApi.<List<Object>>json(listTopics(student, ""), "$.items[*].id")).doesNotContain(topicId);

        var opened = api.get(student2, space(sp) + "/topics/" + topicId);
        assertThat(opened).hasStatusOk();
        String root = TenantApi.json(opened, "$.posts[0].id");

        var rep = api.post(student2, space(sp) + "/topics/" + topicId + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"Estoy de acuerdo\",\"attachmentIds\":[]}".formatted(root));
        assertThat(rep).hasStatus(201);
        String replyId = TenantApi.json(rep, "$.id");

        assertThat(api.put(student, space(sp) + "/posts/" + replyId + "/reaction", "{\"kind\":\"LIKE\"}")).hasStatusOk();
        assertThat(api.post(student, space(sp) + "/posts/" + replyId + "/report", "{\"reason\":\"Fuera de tema\"}")).hasStatusOk();

        var queue = api.get(teacher, space(sp) + "/reports");
        assertThat(queue).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(queue, "$.items[*].post.id")).containsExactly(replyId);

        var hidden = api.post(teacher, space(sp) + "/posts/" + replyId + "/hide", "{}");
        assertThat(hidden).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(hidden, "$.hidden")).isTrue();
        assertThat(api.put(teacher, space(sp) + "/topics/" + topicId + "/pin", "{}")).hasStatusOk();
        assertThat(api.put(teacher, space(sp) + "/topics/" + topicId + "/close", "{}")).hasStatusOk();

        var found = api.get(student, space(sp) + "/search?q=postura");
        assertThat(found).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(found, "$.items[*].topicId")).containsExactly(topicId);
        assertThat(TenantApi.<List<Object>>json(api.get(student, forum() + "/search?q=postura"), "$.items")).isEmpty();

        byte[] bytes = "png-bytes".getBytes(StandardCharsets.UTF_8);
        var ticket = api.post(student, space(sp) + "/attachments",
                "{\"filename\":\"foto.png\",\"contentType\":\"image/png\",\"sizeBytes\":%d}".formatted(bytes.length));
        assertThat(ticket).hasStatus(201);
        String assetId = TenantApi.json(ticket, "$.assetId");
        storage.put("t/" + t.tenantId() + "/prv/" + java.time.Year.now() + "/" + assetId, "image/png", bytes);
        var done = api.post(student, space(sp) + "/attachments/" + assetId + "/complete", "{}");
        assertThat(done).hasStatusOk();
        assertThat(TenantApi.<String>json(done, "$.assetId")).isEqualTo(assetId);
    }

    @Test
    void idsFromWallAre404OnActivityRoutesAndViceVersa() {
        UUID sp = activitySpace("Debate 2");
        String wallTopic = topic(student, "GENERAL", "Del muro");
        String wallRoot = rootPost(student, wallTopic);
        String actTopic = topicOn(sp, student, "De la actividad");
        String actRoot = TenantApi.json(api.get(student, space(sp) + "/topics/" + actTopic), "$.posts[0].id");

        assertThat(api.get(student, space(sp) + "/topics/" + wallTopic)).hasStatus(404);
        assertThat(api.post(student, space(sp) + "/topics/" + wallTopic + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"x\",\"attachmentIds\":[]}".formatted(wallRoot))).hasStatus(404);
        assertThat(api.put(student, space(sp) + "/posts/" + wallRoot + "/reaction", "{\"kind\":\"LIKE\"}")).hasStatus(404);
        assertThat(api.post(student, space(sp) + "/posts/" + wallRoot + "/report", "{\"reason\":\"x\"}")).hasStatus(404);
        assertThat(api.post(teacher, space(sp) + "/posts/" + wallRoot + "/hide", "{}")).hasStatus(404);
        assertThat(api.put(teacher, space(sp) + "/topics/" + wallTopic + "/pin", "{}")).hasStatus(404);

        assertThat(api.get(student, forum() + "/topics/" + actTopic)).hasStatus(404);
        assertThat(api.put(student, forum() + "/posts/" + actRoot + "/reaction", "{\"kind\":\"LIKE\"}")).hasStatus(404);
        assertThat(api.post(teacher, forum() + "/posts/" + actRoot + "/hide", "{}")).hasStatus(404);
        assertThat(api.put(teacher, forum() + "/topics/" + actTopic + "/close", "{}")).hasStatus(404);

        // un espacio inexistente o de otro curso es 404 también
        assertThat(api.get(student, space(UUID.randomUUID()) + "/topics")).hasStatus(404);
    }

    @Test
    void outsiderGets404OnSpaceRoutes() {
        UUID sp = activitySpace("Debate 3");
        String topicId = topicOn(sp, student, "Privado");
        assertThat(api.get(outsider, space(sp) + "/topics")).hasStatus(404);
        assertThat(api.get(outsider, space(sp) + "/topics/" + topicId)).hasStatus(404);
        assertThat(api.get(outsider, space(sp) + "/space")).hasStatus(404);
        assertThat(api.get(outsider, space(sp) + "/search?q=privado")).hasStatus(404);
        assertThat(api.get(outsider, space(sp) + "/reports")).hasStatus(404);
        assertThat(api.post(outsider, space(sp) + "/attachments", "{\"filename\":\"a.png\",\"contentType\":\"image/png\",\"sizeBytes\":5}"))
                .hasStatus(404);
    }

    @Test
    void spaceInfoCarriesKindAndSpaceId() {
        ForumActivityFixture.Activity act = activity("Debate 4");
        var info = api.get(student, space(act.spaceId()) + "/space");
        assertThat(info).hasStatusOk();
        assertThat(TenantApi.<String>json(info, "$.kind")).isEqualTo("ACTIVITY");
        assertThat(TenantApi.<String>json(info, "$.spaceId")).isEqualTo(act.spaceId().toString());
        assertThat(TenantApi.<String>json(info, "$.courseId")).isEqualTo(courseId);
        assertThat(TenantApi.<Boolean>json(info, "$.canPost")).isTrue();

        var wall = api.get(student, forum() + "/space");
        assertThat(TenantApi.<String>json(wall, "$.kind")).isEqualTo("WALL");
        assertThat(TenantApi.<String>json(wall, "$.spaceId")).isNotEqualTo(act.spaceId().toString()).isNotBlank();
    }

    @Test
    void noticeLinksPointToActivityRoutes() {
        ForumActivityFixture.Activity act = activity("Debate 5");
        String topicId = topicOn(act.spaceId(), student, "Hilo");
        String root = TenantApi.json(api.get(student2, space(act.spaceId()) + "/topics/" + topicId), "$.posts[0].id");
        var rep = api.post(student2, space(act.spaceId()) + "/topics/" + topicId + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"Respuesta\",\"attachmentIds\":[]}".formatted(root));
        assertThat(rep).hasStatus(201);
        String replyId = TenantApi.json(rep, "$.id");
        assertThat(api.post(teacher, space(act.spaceId()) + "/posts/" + replyId + "/hide", "{}")).hasStatusOk();

        String activityLink = "/courses/" + courseId + "/community/activities/" + act.itemId() + "/" + topicId;
        assertThat(links(studentId, "forum.reply")).containsExactly(activityLink);
        assertThat(links(student2Id, "forum.moderated")).containsExactly(activityLink);

        // el muro conserva su enlace
        String wallTopic = topic(student, "GENERAL", "Muro");
        replyOk(student2, wallTopic, rootPost(student, wallTopic), "Hola");
        assertThat(links(studentId, "forum.reply")).contains("/courses/" + courseId + "/community/" + wallTopic);
    }

    @Test
    void nullSpaceIdIsRejected() {
        assertThatThrownBy(() -> SpaceRef.of(UUID.randomUUID(), null)).isInstanceOf(NullPointerException.class);
        assertThat(SpaceRef.wall(UUID.randomUUID()).isWall()).isTrue();
    }
}
