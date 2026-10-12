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

/** Políticas de apertura de temas (Task 7): quién puede abrir temas en una actividad según su política; el muro no cambia. */
class ForumPoliciesFlowTest extends ForumFlowSupport {

    private String space(String spaceId) { return forum() + "/spaces/" + spaceId; }

    /** Actividad con la política dada (creada por la docente, publicada); devuelve el id de su espacio. */
    private String activityWith(String policy) {
        var section = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Sec " + policy + "\"}");
        assertThat(section).hasStatus(201);
        String sectionId = TenantApi.json(section, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        var created = api.post(teacher, forum() + "/activities",
                "{\"sectionId\":\"%s\",\"title\":\"Act %s\",\"prompt\":\"Consigna\",\"policy\":\"%s\",\"acceptAnswers\":false}"
                        .formatted(sectionId, policy, policy));
        assertThat(created).hasStatus(201);
        assertThat(api.put(teacher, "/api/tenant/items/" + TenantApi.json(created, "$.itemId") + "/publication",
                "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return TenantApi.json(created, "$.spaceId");
    }

    private MvcTestResult create(String token, String spaceId, String title) {
        return api.post(token, space(spaceId) + "/topics",
                "{\"category\":\"GENERAL\",\"title\":\"%s\",\"body\":\"Cuerpo\",\"attachmentIds\":[]}".formatted(title));
    }

    private String createOk(String token, String spaceId, String title) {
        var r = create(token, spaceId, title);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.topic.id");
    }

    private String seedOf(String spaceId) {
        return TenantApi.json(api.get(teacher, space(spaceId) + "/topics"), "$.items[0].id");
    }

    private int topicCount(String spaceId, String authorId) {
        int[] out = new int[1];
        tenantSql(j -> out[0] = j.queryForObject("SELECT count(*) FROM forum_topic WHERE space_id = ?::uuid AND NOT seed AND author_id = ?::uuid",
                Integer.class, spaceId, authorId));
        return out[0];
    }

    private void assertPolicyError(MvcTestResult r) {
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("FORUM_POLICY");
    }

    @Test
    void studentCannotOpenTopicInSingleDebate() {
        String sp = activityWith("SINGLE_DEBATE");
        assertThat(create(student, sp, "Mío")).hasStatus(403);
        assertThat(topicCount(sp, studentId.toString())).isZero();
    }

    @Test
    void studentCannotOpenTopicInRespondFirst() {
        assertThat(create(student, activityWith("RESPOND_FIRST"), "Mío")).hasStatus(403);
    }

    @Test
    void teacherCanOpenTopicsThere() {
        String sp = activityWith("SINGLE_DEBATE");
        createOk(teacher, sp, "Otro 1");
        createOk(teacher, sp, "Otro 2");
        String rf = activityWith("RESPOND_FIRST");
        createOk(teacher, rf, "Del docente");
    }

    @Test
    void studentReplyToSeedTopicWorks() {
        String sp = activityWith("SINGLE_DEBATE");
        String seed = seedOf(sp);
        String root = TenantApi.json(api.get(student, space(sp) + "/topics/" + seed), "$.posts[0].id");
        var r = api.post(student, space(sp) + "/topics/" + seed + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"Mi opinión\",\"attachmentIds\":[]}".formatted(root));
        assertThat(r).hasStatus(201);
    }

    @Test
    void secondTopicPerStudentIs409() {
        String sp = activityWith("ONE_PER_STUDENT");
        createOk(student, sp, "Primero");
        assertPolicyError(create(student, sp, "Segundo"));
        assertThat(topicCount(sp, studentId.toString())).isEqualTo(1);
    }

    @Test
    void deletingOwnTopicAllowsANewOne() {
        String sp = activityWith("ONE_PER_STUDENT");
        String topic = createOk(student, sp, "Primero");
        String root = TenantApi.json(api.get(student, space(sp) + "/topics/" + topic), "$.posts[0].id");
        assertPolicyError(create(student, sp, "Segundo"));
        assertThat(api.delete(student, space(sp) + "/posts/" + root)).hasStatus(204);
        createOk(student, sp, "Segundo");
    }

    @Test
    void hiddenOwnTopicStillCountsButDeletingItFreesTheSlot() {
        String sp = activityWith("ONE_PER_STUDENT");
        String topic = createOk(student, sp, "Primero");
        String root = TenantApi.json(api.get(student, space(sp) + "/topics/" + topic), "$.posts[0].id");
        // ocultado por quien modera: sigue siendo su tema (no se libera el cupo ocultando)
        assertThat(api.post(teacher, space(sp) + "/posts/" + root + "/hide", "{}")).hasStatusOk();
        assertPolicyError(create(student, sp, "Segundo"));
        assertThat(api.delete(student, space(sp) + "/posts/" + root)).hasStatus(403);   // lo oculto es evidencia: el autor no lo borra
        assertPolicyError(create(student, sp, "Segundo"));

        // vuelto a mostrar, el autor lo borra y el cupo queda libre
        assertThat(api.post(teacher, space(sp) + "/posts/" + root + "/unhide", "{}")).hasStatusOk();
        assertThat(api.delete(student, space(sp) + "/posts/" + root)).hasStatus(204);
        createOk(student, sp, "Segundo");
        assertThat(topicCount(sp, studentId.toString())).isEqualTo(1);
    }

    @Test
    void twoSimultaneousTopicsLeaveOne() throws Exception {
        String sp = activityWith("ONE_PER_STUDENT");
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<Integer>> calls = List.of(
                    () -> { go.await(); return create(student, sp, "A").getResponse().getStatus(); },
                    () -> { go.await(); return create(student, sp, "B").getResponse().getStatus(); });
            List<Future<Integer>> futures = calls.stream().map(pool::submit).toList();
            go.countDown();
            List<Integer> statuses = List.of(futures.get(0).get(), futures.get(1).get());
            assertThat(statuses).containsExactlyInAnyOrder(201, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(topicCount(sp, studentId.toString())).isEqualTo(1);
    }

    @Test
    void otherStudentUnaffectedByMyTopicCount() {
        String sp = activityWith("ONE_PER_STUDENT");
        createOk(student, sp, "Mío");
        createOk(student2, sp, "De la otra");
        assertPolicyError(create(student, sp, "Otro mío"));
    }

    @Test
    void teacherHasNoCapInOnePerStudent() {
        String sp = activityWith("ONE_PER_STUDENT");
        createOk(teacher, sp, "Uno");
        createOk(teacher, sp, "Dos");
    }

    @Test
    void openPolicyBehavesLikeWall() {
        String sp = activityWith("OPEN");
        createOk(student, sp, "Uno");
        createOk(student, sp, "Dos");
        createOk(student, sp, "Tres");
    }

    @Test
    void wallUnaffected() {
        topic(student, "GENERAL", "Uno");
        topic(student, "GENERAL", "Dos");
        assertThat(createTopic(student, "GENERAL", "Tres", "Cuerpo", List.of())).hasStatus(201);
    }

    @Test
    void seedTopicDoesNotCountAsStudentTopic() {
        // un tema semilla cuyo autor es la propia estudiante (caso límite: p. ej. si pasó a ser quien creó la actividad) no gasta su cupo
        String sp = activityWith("ONE_PER_STUDENT");
        tenantSql(j -> {
            j.update("INSERT INTO forum_topic (id, tenant_id, space_id, category, author_id, title, last_activity_by, seed) "
                    + "VALUES ('00000000-0000-0000-0000-0000000000a1', ?::uuid, ?::uuid, 'GENERAL', ?::uuid, 'Semilla', ?::uuid, true)",
                    t.tenantId().toString(), sp, studentId.toString(), studentId.toString());
            j.update("INSERT INTO forum_post (id, tenant_id, topic_id, parent_id, depth, author_id, body) "
                    + "VALUES ('00000000-0000-0000-0000-0000000000b1', ?::uuid, '00000000-0000-0000-0000-0000000000a1', NULL, 0, ?::uuid, 'Consigna')",
                    t.tenantId().toString(), studentId.toString());
        });
        createOk(student, sp, "Primero");
        assertPolicyError(create(student, sp, "Segundo"));
    }
}
