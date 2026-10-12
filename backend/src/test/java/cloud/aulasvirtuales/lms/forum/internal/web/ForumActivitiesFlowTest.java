package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import cloud.aulasvirtuales.lms.forum.internal.ForumClock;
import cloud.aulasvirtuales.lms.forum.internal.SpaceStore;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * La actividad de foro (Task 5): crear (ítem FORUM + espacio ACTIVITY + configuración + tema semilla, en una transacción), leer por
 * ítem (visibilidad del material: un estudiante con el ítem no visible recibe 404 y no ve la consigna), editar y borrar con el ítem.
 */
class ForumActivitiesFlowTest extends ForumFlowSupport {

    @MockitoSpyBean SpaceStore spaces;
    @MockitoSpyBean ForumClock clock;

    private String activities() { return forum() + "/activities"; }

    private String space(String spaceId) { return forum() + "/spaces/" + spaceId; }

    /** Sección publicada del curso de prueba. */
    private String section(String title) {
        var s = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"" + title + "\"}");
        assertThat(s).hasStatus(201);
        String id = TenantApi.json(s, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + id + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return id;
    }

    private MvcTestResult create(String token, String sectionId, String title, String prompt, String policy, Instant dueAt, Instant closeAt) {
        return api.post(token, activities(), """
                {"sectionId":"%s","title":%s,"prompt":%s,"policy":%s,"acceptAnswers":false,"dueAt":%s,"closeAt":%s}"""
                .formatted(sectionId, str(title), str(prompt), str(policy), str(dueAt), str(closeAt)));
    }

    /** Crea la actividad (como docente) y devuelve la respuesta 201. */
    private MvcTestResult createOk(String title, String policy) {
        var r = create(teacher, section("Sección " + title), title, "Consigna de " + title, policy, null, null);
        assertThat(r).hasStatus(201);
        return r;
    }

    private void publishItem(String itemId) {
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    private MvcTestResult byItem(String token, String itemId) { return api.get(token, activities() + "/by-item/" + itemId); }

    private MvcTestResult update(String token, String spaceId, String json) { return api.put(token, activities() + "/" + spaceId, json); }

    private int count(String sql, Object... args) {
        int[] out = new int[1];
        tenantSql(j -> out[0] = j.queryForObject(sql, Integer.class, args));
        return out[0];
    }

    private int forumItems() { return count("SELECT count(*) FROM course_item WHERE course_id = ?::uuid AND kind = 'FORUM'", courseId); }

    private String topicOn(String spaceId, String token, String title, List<UUID> attachments) {
        var r = api.post(token, space(spaceId) + "/topics",
                "{\"category\":\"GENERAL\",\"title\":\"%s\",\"body\":\"Cuerpo de %s\",\"attachmentIds\":%s}".formatted(title, title, ids(attachments)));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.topic.id");
    }

    private String replyOn(String spaceId, String token, String topicId) {
        String root = TenantApi.json(api.get(token, space(spaceId) + "/topics/" + topicId), "$.posts[0].id");
        var r = api.post(token, space(spaceId) + "/topics/" + topicId + "/posts",
                "{\"parentId\":\"%s\",\"body\":\"Respuesta\",\"attachmentIds\":[]}".formatted(root));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private static String str(Object v) { return v == null ? "null" : "\"" + v + "\""; }

    // ---------------------------------------------------------------- crear

    @Test
    void teacherCreatesActivityWithItemSpaceAndSeedTopic() {
        String sec = section("Unidad 1");
        var r = create(teacher, sec, "Debate", "¿Qué opinas de **X**?", "SINGLE_DEBATE", null, null);
        assertThat(r).hasStatus(201);
        String spaceId = TenantApi.json(r, "$.spaceId");
        String itemId = TenantApi.json(r, "$.itemId");
        assertThat(TenantApi.<String>json(r, "$.courseId")).isEqualTo(courseId);
        assertThat(TenantApi.<String>json(r, "$.title")).isEqualTo("Debate");
        assertThat(TenantApi.<String>json(r, "$.prompt")).isEqualTo("¿Qué opinas de **X**?");
        assertThat(TenantApi.<String>json(r, "$.policy")).isEqualTo("SINGLE_DEBATE");
        assertThat(TenantApi.<String>json(r, "$.state")).isEqualTo("UPCOMING");
        assertThat(TenantApi.<String>json(r, "$.space.kind")).isEqualTo("ACTIVITY");
        assertThat(TenantApi.<String>json(r, "$.space.spaceId")).isEqualTo(spaceId);

        // ítem FORUM en borrador al final de la sección; espacio ACTIVITY del curso; configuración
        assertThat(count("SELECT count(*) FROM course_item WHERE id = ?::uuid AND kind = 'FORUM' AND status = 'DRAFT' AND section_id = ?::uuid",
                itemId, sec)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM forum_space WHERE id = ?::uuid AND kind = 'ACTIVITY' AND course_id = ?::uuid", spaceId, courseId))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM forum_activity WHERE space_id = ?::uuid AND item_id = ?::uuid AND policy = 'SINGLE_DEBATE'",
                spaceId, itemId)).isEqualTo(1);

        // tema semilla: título del ítem, cuerpo = consigna, autor = la docente, seed
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?::uuid AND seed AND title = 'Debate' AND author_id = ?::uuid "
                + "AND last_activity_by = ?::uuid", spaceId, teacherId, teacherId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM forum_post p JOIN forum_topic t ON t.id = p.topic_id WHERE t.space_id = ?::uuid AND p.depth = 0 "
                + "AND p.body = '¿Qué opinas de **X**?' AND p.author_id = ?::uuid", spaceId, teacherId)).isEqualTo(1);
        assertThat(TenantApi.<List<Object>>json(api.get(teacher, space(spaceId) + "/topics"), "$.items[*].title")).containsExactly("Debate");

        // OPEN: sin semilla
        String open = TenantApi.json(createOk("Abierto", "OPEN"), "$.spaceId");
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?::uuid", open)).isZero();
        // RESPOND_FIRST: con semilla
        String rf = TenantApi.json(createOk("Primero", "RESPOND_FIRST"), "$.spaceId");
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?::uuid AND seed", rf)).isEqualTo(1);
    }

    @Test
    void creationIsAtomic() {
        String sec = section("Unidad");
        assertThat(create(teacher, sec, "Debate", "   ", "OPEN", null, null)).hasStatus(422);
        assertThat(create(teacher, sec, "Debate", "x".repeat(10_001), "OPEN", null, null)).hasStatus(422);
        assertThat(forumItems()).isZero();

        // fallo inyectado DESPUÉS de crear el ítem (al crear el espacio): no queda ítem ni espacio
        doThrow(new DomainException(ErrorCode.CONFLICT)).when(spaces).createActivity(any());
        assertThat(create(teacher, sec, "Debate", "Consigna", "SINGLE_DEBATE", null, null)).hasStatus(409);
        assertThat(forumItems()).isZero();
        assertThat(count("SELECT count(*) FROM forum_space WHERE course_id = ?::uuid AND kind = 'ACTIVITY'", courseId)).isZero();
        assertThat(count("SELECT count(*) FROM forum_activity")).isZero();
    }

    @Test
    void studentCannotCreate() {
        String sec = section("Unidad");
        assertThat(create(student, sec, "Debate", "Consigna", "OPEN", null, null)).hasStatus(403);
        assertThat(create(outsider, sec, "Debate", "Consigna", "OPEN", null, null).getResponse().getStatus()).isIn(403, 404);
        assertThat(forumItems()).isZero();
    }

    @Test
    void invalidPolicyIs422() {
        String sec = section("Unidad");
        assertThat(create(teacher, sec, "Debate", "Consigna", "WHATEVER", null, null)).hasStatus(422);
        assertThat(create(teacher, sec, "Debate", "Consigna", null, null, null)).hasStatus(422);
        assertThat(create(teacher, sec, "Debate", "Consigna", "open", null, null)).hasStatus(422);
        assertThat(forumItems()).isZero();
    }

    @Test
    void closeBeforeDueIs422() {
        String sec = section("Unidad");
        Instant due = Instant.parse("2026-11-10T12:00:00Z");
        assertThat(create(teacher, sec, "Debate", "Consigna", "OPEN", due, due.minusSeconds(1))).hasStatus(422);
        assertThat(forumItems()).isZero();
        assertThat(create(teacher, sec, "Debate", "Consigna", "OPEN", due, due)).hasStatus(201);
        assertThat(create(teacher, sec, "Otro", "Consigna", "OPEN", null, due)).hasStatus(201);
    }

    // ---------------------------------------------------------------- leer

    @Test
    void byItemResolvesSpaceForViewers() {
        var created = createOk("Debate", "OPEN");
        String spaceId = TenantApi.json(created, "$.spaceId");
        String itemId = TenantApi.json(created, "$.itemId");
        publishItem(itemId);

        var r = byItem(student, itemId);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.spaceId")).isEqualTo(spaceId);
        assertThat(TenantApi.<String>json(r, "$.itemId")).isEqualTo(itemId);
        assertThat(TenantApi.<String>json(r, "$.prompt")).isEqualTo("Consigna de Debate");
        assertThat(TenantApi.<String>json(r, "$.state")).isEqualTo("OPEN");
        assertThat(TenantApi.<String>json(r, "$.space.kind")).isEqualTo("ACTIVITY");
        assertThat(TenantApi.<Boolean>json(r, "$.space.canModerate")).isFalse();
        assertThat(TenantApi.<Integer>json(r, "$.myTopics")).isZero();
        assertThat(TenantApi.<Integer>json(r, "$.myReplies")).isZero();

        String topicId = topicOn(spaceId, student, "Mi postura", List.of());
        replyOn(spaceId, student, topicId);
        replyOn(spaceId, student2, topicId);
        var after = byItem(student, itemId);
        assertThat(TenantApi.<Integer>json(after, "$.myTopics")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(after, "$.myReplies")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(byItem(teacher, itemId), "$.myTopics")).isZero();
        assertThat(TenantApi.<Boolean>json(byItem(teacher, itemId), "$.space.canModerate")).isTrue();

        assertThat(byItem(outsider, itemId)).hasStatus(404);
        assertThat(byItem(student, UUID.randomUUID().toString())).hasStatus(404);
    }

    @Test
    void draftActivityIs404ForStudentAnd200ForTeacher() {
        var created = createOk("Secreta", "SINGLE_DEBATE");
        String spaceId = TenantApi.json(created, "$.spaceId");
        String itemId = TenantApi.json(created, "$.itemId");

        var hidden = byItem(student, itemId);
        assertThat(hidden).hasStatus(404);
        assertThat(TenantApi.body(hidden)).doesNotContain("Consigna de Secreta").doesNotContain(spaceId);
        // el motor tampoco lo revela
        assertThat(api.get(student, space(spaceId) + "/topics")).hasStatus(404);
        assertThat(api.get(student, space(spaceId) + "/space")).hasStatus(404);
        assertThat(api.get(student, space(spaceId) + "/search?q=Consigna")).hasStatus(404);

        var teacherView = byItem(teacher, itemId);
        assertThat(teacherView).hasStatusOk();
        assertThat(TenantApi.<String>json(teacherView, "$.state")).isEqualTo("UPCOMING");
        assertThat(TenantApi.<String>json(teacherView, "$.prompt")).isEqualTo("Consigna de Secreta");
    }

    @Test
    void publishedActivityVisibleAfterItemPublished() {
        // sección en borrador: aunque el ítem se publique, el estudiante no lo ve
        var s = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Oculta\"}");
        String sec = TenantApi.json(s, "$.id");
        var created = create(teacher, sec, "Debate", "Consigna", "OPEN", null, null);
        assertThat(created).hasStatus(201);
        String itemId = TenantApi.json(created, "$.itemId");
        String spaceId = TenantApi.json(created, "$.spaceId");

        assertThat(byItem(student, itemId)).hasStatus(404);
        publishItem(itemId);
        assertThat(byItem(student, itemId)).hasStatus(404);
        assertThat(api.put(teacher, "/api/tenant/sections/" + sec + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();

        var r = byItem(student, itemId);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.state")).isEqualTo("OPEN");
        assertThat(api.get(student, space(spaceId) + "/topics")).hasStatusOk();

        // volver a borrador lo oculta de nuevo
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"DRAFT\"}")).hasStatusOk();
        assertThat(byItem(student, itemId)).hasStatus(404);
        assertThat(api.get(student, space(spaceId) + "/topics")).hasStatus(404);
    }

    // ---------------------------------------------------------------- editar

    @Test
    void editPromptAndDatesByTeacherOnly() {
        var created = createOk("Debate", "SINGLE_DEBATE");
        String spaceId = TenantApi.json(created, "$.spaceId");
        String itemId = TenantApi.json(created, "$.itemId");
        publishItem(itemId);

        var r = update(teacher, spaceId, """
                {"title":"Debate final","prompt":"Nueva consigna","acceptAnswers":true,"dueAt":"2030-01-01T10:00:00Z","closeAt":"2030-01-02T10:00:00Z"}""");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.title")).isEqualTo("Debate final");
        assertThat(TenantApi.<String>json(r, "$.prompt")).isEqualTo("Nueva consigna");
        assertThat(TenantApi.<Boolean>json(r, "$.acceptAnswers")).isTrue();
        assertThat(TenantApi.<String>json(r, "$.dueAt")).isEqualTo("2030-01-01T10:00:00Z");
        assertThat(TenantApi.<String>json(r, "$.closeAt")).isEqualTo("2030-01-02T10:00:00Z");
        assertThat(TenantApi.<String>json(r, "$.policy")).isEqualTo("SINGLE_DEBATE");

        // el ítem del material y el tema semilla siguen a la actividad
        assertThat(count("SELECT count(*) FROM course_item WHERE id = ?::uuid AND title = 'Debate final'", itemId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?::uuid AND seed AND title = 'Debate final'", spaceId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM forum_post p JOIN forum_topic t ON t.id = p.topic_id WHERE t.space_id = ?::uuid AND t.seed "
                + "AND p.depth = 0 AND p.body = 'Nueva consigna'", spaceId)).isEqualTo(1);
        assertThat(TenantApi.<String>json(byItem(student, itemId), "$.prompt")).isEqualTo("Nueva consigna");

        // solo cambia lo que llega; las fechas se reemplazan (nulo = sin fecha)
        var partial = update(teacher, spaceId, "{\"prompt\":\"Otra\"}");
        assertThat(partial).hasStatusOk();
        assertThat(TenantApi.<String>json(partial, "$.title")).isEqualTo("Debate final");
        assertThat(TenantApi.<Boolean>json(partial, "$.acceptAnswers")).isTrue();
        assertThat(TenantApi.<Object>json(partial, "$.dueAt")).isNull();

        assertThat(update(student, spaceId, "{\"prompt\":\"Hackeo\"}")).hasStatus(403);
        assertThat(update(outsider, spaceId, "{\"prompt\":\"Hackeo\"}")).hasStatus(404);
        assertThat(update(teacher, spaceId, "{\"prompt\":\"  \"}")).hasStatus(422);
        assertThat(update(teacher, spaceId, "{\"dueAt\":\"2030-01-02T10:00:00Z\",\"closeAt\":\"2030-01-01T10:00:00Z\"}")).hasStatus(422);
        assertThat(update(teacher, spaceId, "{\"policy\":\"NOPE\"}")).hasStatus(422);
        assertThat(TenantApi.<String>json(byItem(teacher, itemId), "$.prompt")).isEqualTo("Otra");
    }

    @Test
    void savingAnUnchangedPromptDoesNotMarkTheSeedEdited() {
        var created = createOk("Debate", "SINGLE_DEBATE");
        String spaceId = TenantApi.json(created, "$.spaceId");
        String seedEdited = "SELECT count(*) FROM forum_post p JOIN forum_topic t ON t.id = p.topic_id WHERE t.space_id = ?::uuid AND t.seed "
                + "AND p.depth = 0 AND p.edited_at IS NOT NULL";

        // el diálogo envía siempre título y consigna: sin cambios, la consigna no queda «(editado)»
        assertThat(update(teacher, spaceId, "{\"title\":\"Debate\",\"prompt\":\"Consigna de Debate\",\"acceptAnswers\":true}")).hasStatusOk();
        assertThat(count(seedEdited, spaceId)).isZero();
        assertThat(update(teacher, spaceId, "{\"title\":\"Debate 2\",\"prompt\":\"Consigna de Debate\"}")).hasStatusOk();
        assertThat(count(seedEdited, spaceId)).isZero();
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?::uuid AND seed AND title = 'Debate 2'", spaceId)).isEqualTo(1);

        // con una consigna distinta, sí
        assertThat(update(teacher, spaceId, "{\"title\":\"Debate 2\",\"prompt\":\"Otra consigna\"}")).hasStatusOk();
        assertThat(count(seedEdited, spaceId)).isEqualTo(1);
    }

    @Test
    void policyChangeWithPostsIs409() {
        String open = TenantApi.json(createOk("Abierto", "OPEN"), "$.spaceId");
        publishItem(itemOf(open));
        topicOn(open, student, "Mío", List.of());
        assertThat(update(teacher, open, "{\"policy\":\"ONE_PER_STUDENT\"}")).hasStatus(409).bodyJson().extractingPath("$.code")
                .isEqualTo("FORUM_POLICY");
        // la misma política no es un cambio
        assertThat(update(teacher, open, "{\"policy\":\"OPEN\",\"prompt\":\"Sigue\"}")).hasStatusOk();

        var debate = createOk("Debate", "SINGLE_DEBATE");
        String sp = TenantApi.json(debate, "$.spaceId");
        publishItem(TenantApi.json(debate, "$.itemId"));
        String seed = TenantApi.json(api.get(teacher, space(sp) + "/topics"), "$.items[0].id");
        replyOn(sp, student, seed);
        assertThat(update(teacher, sp, "{\"policy\":\"OPEN\"}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("FORUM_POLICY");
        assertThat(count("SELECT count(*) FROM forum_activity WHERE space_id = ?::uuid AND policy = 'SINGLE_DEBATE'", sp)).isEqualTo(1);
    }

    private String itemOf(String spaceId) {
        String[] item = new String[1];
        tenantSql(j -> item[0] = j.queryForObject("SELECT item_id::text FROM forum_activity WHERE space_id = ?::uuid", String.class, spaceId));
        return item[0];
    }

    @Test
    void policyChangeWithoutPostsAllowed() {
        var debate = createOk("Debate", "SINGLE_DEBATE");
        String sp = TenantApi.json(debate, "$.spaceId");
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?::uuid AND seed", sp)).isEqualTo(1);

        var r = update(teacher, sp, "{\"policy\":\"OPEN\"}");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.policy")).isEqualTo("OPEN");
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?::uuid", sp)).isZero();

        assertThat(update(teacher, sp, "{\"policy\":\"RESPOND_FIRST\"}")).hasStatusOk();
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?::uuid AND seed AND title = 'Debate' AND author_id = ?::uuid",
                sp, teacherId)).isEqualTo(1);
        assertThat(update(teacher, sp, "{\"policy\":\"SINGLE_DEBATE\"}")).hasStatusOk();
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?::uuid AND seed", sp)).isEqualTo(1);
        assertThat(update(teacher, sp, "{\"policy\":\"ONE_PER_STUDENT\"}")).hasStatusOk();
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?::uuid", sp)).isZero();
    }

    @Test
    void seedRootCannotBeDeleted() {
        for (String policy : List.of("SINGLE_DEBATE", "RESPOND_FIRST")) {
            var debate = createOk("Debate " + policy, policy);
            String sp = TenantApi.json(debate, "$.spaceId");
            publishItem(TenantApi.json(debate, "$.itemId"));
            String seed = TenantApi.json(api.get(teacher, space(sp) + "/topics"), "$.items[0].id");
            var opened = api.get(teacher, space(sp) + "/topics/" + seed);
            String root = TenantApi.json(opened, "$.posts[0].id");
            // la vista no ofrece borrar la consigna (ni a quien modera, ni a su autora)
            assertThat(TenantApi.<Boolean>json(opened, "$.posts[0].canDelete")).isFalse();

            assertThat(api.delete(teacher, space(sp) + "/posts/" + root)).hasStatus(409).bodyJson().extractingPath("$.code")
                    .isEqualTo("FORUM_POLICY");
            assertThat(count("SELECT count(*) FROM forum_topic WHERE id = ?::uuid AND seed", seed)).isEqualTo(1);
            // una respuesta a la consigna sí se borra
            String reply = replyOn(sp, student, seed);
            assertThat(TenantApi.<Boolean>json(api.get(teacher, space(sp) + "/topics/" + seed), "$.posts[1].canDelete")).isTrue();
            assertThat(api.delete(teacher, space(sp) + "/posts/" + reply)).hasStatus(204);
        }
    }

    // ---------------------------------------------------------------- borrar con el ítem

    @Test
    void deletingItemRemovesActivitySpaceAndAttachmentAssets() {
        var created = createOk("Debate", "OPEN");
        String spaceId = TenantApi.json(created, "$.spaceId");
        String itemId = TenantApi.json(created, "$.itemId");
        publishItem(itemId);
        UUID file = attachment(studentId, "foto.png");
        String topicId = topicOn(spaceId, student, "Con foto", List.of(file));
        replyOn(spaceId, student2, topicId);
        // otra actividad y el muro no se tocan
        String other = TenantApi.json(createOk("Otra", "OPEN"), "$.spaceId");
        String wallTopic = topic(student, "GENERAL", "Del muro");

        assertThat(api.delete(teacher, "/api/tenant/items/" + itemId)).hasStatus(204);

        assertThat(count("SELECT count(*) FROM forum_space WHERE id = ?::uuid", spaceId)).isZero();
        assertThat(count("SELECT count(*) FROM forum_activity WHERE space_id = ?::uuid", spaceId)).isZero();
        assertThat(count("SELECT count(*) FROM forum_topic WHERE space_id = ?::uuid", spaceId)).isZero();
        assertThat(count("SELECT count(*) FROM forum_attachment WHERE asset_id = ?::uuid", file)).isZero();
        assertThat(count("SELECT count(*) FROM asset WHERE id = ?::uuid", file)).isZero();
        assertThat(count("SELECT count(*) FROM forum_space WHERE id = ?::uuid", other)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM forum_topic WHERE id = ?::uuid", wallTopic)).isEqualTo(1);
        assertThat(byItem(teacher, itemId)).hasStatus(404);
    }

    @Test
    void activityOfOtherCourseIs404() {
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FOR2\",\"fullName\":\"Foro 2\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + other + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(teacherId))).hasStatus(201);
        var s = api.post(teacher, "/api/tenant/courses/" + other + "/sections", "{\"title\":\"S\"}");
        String sec = TenantApi.json(s, "$.id");
        var created = api.post(teacher, "/api/tenant/courses/" + other + "/forum/activities",
                "{\"sectionId\":\"%s\",\"title\":\"Ajena\",\"prompt\":\"Consigna ajena\",\"policy\":\"OPEN\"}".formatted(sec));
        assertThat(created).hasStatus(201);
        String spaceId = TenantApi.json(created, "$.spaceId");
        String itemId = TenantApi.json(created, "$.itemId");

        assertThat(byItem(teacher, itemId)).hasStatus(404);
        assertThat(update(teacher, spaceId, "{\"prompt\":\"Cambio\"}")).hasStatus(404);
        // sección de otro curso al crear: 404 y sin ítem
        assertThat(create(teacher, sec, "Cruzada", "Consigna", "OPEN", null, null)).hasStatus(404);
        assertThat(forumItems()).isZero();
        // el muro no es una actividad
        String wall = TenantApi.json(api.get(teacher, forum() + "/space"), "$.spaceId");
        assertThat(update(teacher, wall, "{\"prompt\":\"Cambio\"}")).hasStatus(404);
        assertThat(count("SELECT count(*) FROM forum_activity WHERE space_id = ?::uuid AND prompt = 'Consigna ajena'", spaceId)).isEqualTo(1);
    }

    @Test
    void stateFollowsClock() {
        Instant t0 = Instant.parse("2031-03-01T12:00:00Z");
        doReturn(t0).when(clock).now();
        var created = create(teacher, section("Unidad"), "Debate", "Consigna", "OPEN", t0.plus(Duration.ofDays(1)), t0.plus(Duration.ofDays(2)));
        assertThat(created).hasStatus(201);
        String itemId = TenantApi.json(created, "$.itemId");
        assertThat(TenantApi.<String>json(created, "$.state")).isEqualTo("UPCOMING");

        publishItem(itemId);
        assertThat(TenantApi.<String>json(byItem(teacher, itemId), "$.state")).isEqualTo("OPEN");
        assertThat(TenantApi.<String>json(byItem(student, itemId), "$.state")).isEqualTo("OPEN");

        doReturn(t0.plus(Duration.ofDays(1)).plusSeconds(1)).when(clock).now();
        assertThat(TenantApi.<String>json(byItem(student, itemId), "$.state")).isEqualTo("OVERDUE");

        doReturn(t0.plus(Duration.ofDays(2))).when(clock).now();
        assertThat(TenantApi.<String>json(byItem(student, itemId), "$.state")).isEqualTo("CLOSED");
    }

    @Test
    void courseEndedActivityIsClosed() {
        var created = createOk("Debate", "OPEN");
        String itemId = TenantApi.json(created, "$.itemId");
        publishItem(itemId);
        assertThat(TenantApi.<String>json(byItem(student, itemId), "$.state")).isEqualTo("OPEN");

        // curso terminado (sin closeAt en la actividad): el espacio es de solo lectura y el estado lo dice
        Instant end = Instant.now().minus(Duration.ofDays(1)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"endAt\":\"%s\"}".formatted(end))).hasStatusOk();
        var r = byItem(student, itemId);
        assertThat(TenantApi.<Boolean>json(r, "$.space.writable")).isFalse();
        assertThat(TenantApi.<String>json(r, "$.state")).isEqualTo("CLOSED");
    }
}
