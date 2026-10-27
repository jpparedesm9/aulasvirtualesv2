package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Espacio VIDEO (comentarios en vídeo, Task 3): se crea al primer acceso solo para vídeos S3 READY visibles; cualquier otro caso es
 * el mismo 404 de «no existe» y no deja filas. Los conteos se acotan a ids propios (nunca a la tabla entera).
 */
class ForumVideoSpaceFlowTest extends ForumFlowSupport {

    @Autowired PlatformSettings settings;

    private UUID rootId;

    @AfterEach
    void clearBunny() {
        if (rootId != null) BunnyTestSettings.clear(settings, rootId);
    }

    private static String body(MvcTestResult r) {
        try {
            return r.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private String byItemUrl(String itemId) { return forum() + "/video/by-item/" + itemId; }

    private MvcTestResult byItem(String token, String itemId) { return api.get(token, byItemUrl(itemId)); }

    private void bunnyProvider(boolean enabled) {
        tenantSql(j -> j.update("""
                INSERT INTO tenant_quota(tenant_id, video_provider) VALUES (?, ?)
                ON CONFLICT (tenant_id) DO UPDATE SET video_provider = EXCLUDED.video_provider""", t.tenantId(), enabled ? "BUNNY" : null));
    }

    private String section(boolean published) {
        var s = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Semana\"}");
        assertThat(s).hasStatus(201);
        String id = TenantApi.json(s, "$.id");
        if (published) assertThat(api.put(teacher, "/api/tenant/sections/" + id + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return id;
    }

    private void publishItem(String itemId) {
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    /** Vídeo S3 listo (ticket, PUT en memoria, completar), en borrador. */
    private String s3Video(String sectionId) {
        bunnyProvider(false);
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"clase.mp4\",\"sizeBytes\":3,\"contentType\":\"video/mp4\"}".formatted(sectionId));
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        String itemId = TenantApi.json(r, "$.itemId");
        storage.put("t/" + t.tenantId() + "/prv/" + java.time.Year.now() + "/" + TenantApi.json(r, "$.assetId"), "video/mp4", new byte[] {1, 2, 3});
        assertThat(api.post(teacher, "/api/tenant/items/" + itemId + "/video-upload/complete", "{}")).hasStatusOk();
        return itemId;
    }

    /** Vídeo S3 publicado y visible para las alumnas. */
    private String visibleVideo() {
        String sec = section(true);
        String item = s3Video(sec);
        publishItem(item);
        return item;
    }

    private int count(String sql, Object... args) {
        int[] out = new int[1];
        tenantSql(j -> out[0] = j.queryForObject(sql, Integer.class, args));
        return out[0];
    }

    private int videoSpacesOfCourse() {
        return count("SELECT count(*) FROM forum_space WHERE course_id = ?::uuid AND kind = 'VIDEO'", courseId);
    }

    private int videoRowsOfCourse() {
        return count("SELECT count(*) FROM forum_video v JOIN forum_space s ON s.id = v.space_id WHERE s.course_id = ?::uuid", courseId);
    }

    /** Cuerpo del 404 de «no existe» (ítem aleatorio), con el id normalizado a X. */
    private String notFoundBody() {
        String id = UUID.randomUUID().toString();
        var r = byItem(student, id);
        assertThat(r).hasStatus(404);
        return body(r).replace(id, "X").replaceAll("courses/[0-9a-f-]{36}", "courses/C");
    }

    private void assertIdentical404(MvcTestResult r, String itemId, String expectedBody) {
        assertThat(r).hasStatus(404);
        assertThat(body(r).replace(itemId, "X").replaceAll("courses/[0-9a-f-]{36}", "courses/C")).isEqualTo(expectedBody);
    }

    // ---------------------------------------------------------------- creación perezosa

    @Test
    void byItemCreatesTheSpaceOnceForS3ReadyVideo() {
        String item = visibleVideo();
        assertThat(videoSpacesOfCourse()).isZero();
        var r = byItem(student, item);
        assertThat(r).hasStatusOk();
        String spaceId = TenantApi.json(r, "$.spaceId");
        assertThat(TenantApi.<Boolean>json(r, "$.writable")).isTrue();
        assertThat(body(r)).contains("\"durationSeconds\":null");
        assertThat(videoSpacesOfCourse()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM forum_video WHERE space_id = ?::uuid AND item_id = ?::uuid", spaceId, item)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM forum_space WHERE id = ?::uuid AND kind = 'VIDEO' AND course_id = ?::uuid", spaceId, courseId))
                .isEqualTo(1);
    }

    @Test
    void durationIsReturnedWhenKnown() {
        String item = visibleVideo();
        tenantSql(j -> j.update("UPDATE media_video SET duration_seconds = 754 WHERE id = (SELECT video_id FROM course_item WHERE id = ?::uuid)", item));
        assertThat(TenantApi.<Integer>json(byItem(student, item), "$.durationSeconds")).isEqualTo(754);
    }

    @Test
    void byItemIsIdempotent() {
        String item = visibleVideo();
        String first = TenantApi.json(byItem(student, item), "$.spaceId");
        assertThat(TenantApi.<String>json(byItem(student, item), "$.spaceId")).isEqualTo(first);
        assertThat(TenantApi.<String>json(byItem(student2, item), "$.spaceId")).isEqualTo(first);
        assertThat(TenantApi.<String>json(byItem(teacher, item), "$.spaceId")).isEqualTo(first);
        assertThat(videoSpacesOfCourse()).isEqualTo(1);
        assertThat(videoRowsOfCourse()).isEqualTo(1);
    }

    @Test
    void twoSimultaneousOpensCreateOneSpace() throws Exception {
        String item = visibleVideo();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<String>> calls = new ArrayList<>();
            for (String token : List.of(student, student2)) {
                calls.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    var r = byItem(token, item);
                    assertThat(r).hasStatusOk();
                    return TenantApi.<String>json(r, "$.spaceId");
                }));
            }
            ready.await();
            go.countDown();
            assertThat(calls.get(0).get()).isEqualTo(calls.get(1).get());
        } finally {
            pool.shutdownNow();
        }
        assertThat(videoSpacesOfCourse()).isEqualTo(1);
        assertThat(videoRowsOfCourse()).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 404 idéntico y sin filas

    @Test
    void bunnyAndYoutubeVideosAre404AndCreateNothing() {
        String sec = section(true);
        String expected = notFoundBody();

        var yt = api.post(teacher, "/api/tenant/sections/" + sec + "/items", "{\"kind\":\"VIDEO\",\"url\":\"https://youtu.be/dQw4w9WgXcQ\"}");
        assertThat(yt).hasStatus(201);
        String youtube = TenantApi.json(yt, "$.id");
        publishItem(youtube);

        rootId = BunnyTestSettings.rootId(dataSource);
        BunnyTestSettings.configure(settings, rootId);
        FakeBunny.get().reset();
        bunnyProvider(true);
        var b = api.post(teacher, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"b.mp4\",\"sizeBytes\":1000,\"contentType\":\"video/mp4\"}".formatted(sec));
        assertThat(b).hasStatus(201);
        String bunny = TenantApi.json(b, "$.itemId");
        publishItem(bunny);
        // incluso READY, un vídeo de Bunny no admite comentarios en esta versión (solo el proveedor S3)
        tenantSql(j -> j.update("UPDATE media_video SET status = 'READY' WHERE id = (SELECT video_id FROM course_item WHERE id = ?::uuid)", bunny));

        for (String item : List.of(youtube, bunny)) {
            for (String token : List.of(student, teacher)) assertIdentical404(byItem(token, item), item, expected);
        }
        assertThat(videoSpacesOfCourse()).isZero();
        assertThat(videoRowsOfCourse()).isZero();
    }

    @Test
    void nonVideoItemsAre404() {
        String sec = section(true);
        var l = api.post(teacher, "/api/tenant/sections/" + sec + "/items", "{\"kind\":\"LINK\",\"title\":\"Guía\",\"url\":\"https://example.org/g\"}");
        assertThat(l).hasStatus(201);
        String link = TenantApi.json(l, "$.id");
        publishItem(link);
        String forumItem = activity("Debate").itemId().toString();
        String expected = notFoundBody();
        for (String item : List.of(link, forumItem, UUID.randomUUID().toString(), sec)) {
            assertIdentical404(byItem(student, item), item, expected);
            assertIdentical404(byItem(teacher, item), item, expected);
        }
        assertThat(videoSpacesOfCourse()).isZero();
    }

    @Test
    void forumViewerWithoutCourseViewGetsTheSame404() {
        String item = visibleVideo();
        String expected = notFoundBody();
        // matriculado, con un rol propio que da forum:view pero NO course:view (antes el ítem respondía 403 por el control de material)
        UUID viewerId = UUID.fromString(api.createUser(admin, "soloforo"));
        enrol(viewerId, "student");
        tenantSql(j -> {
            UUID role = UUID.randomUUID();
            j.update("DELETE FROM role_assignment WHERE user_id = ?", viewerId);
            j.update("INSERT INTO role (id, tenant_id, code, name) VALUES (?, ?, 'solo_foro', 'Solo foro')", role, t.tenantId());
            j.update("INSERT INTO role_capability (id, tenant_id, role_id, capability_code, node_id, permission) "
                    + "SELECT gen_random_uuid(), ?, ?, 'forum:view', node_id, 1 FROM course WHERE id = ?::uuid", t.tenantId(), role, courseId);
            j.update("INSERT INTO role_assignment (id, tenant_id, user_id, role_id, node_id) "
                    + "SELECT gen_random_uuid(), ?, ?, ?, node_id FROM course WHERE id = ?::uuid", t.tenantId(), viewerId, role, courseId);
        });
        String viewer = api.login("soloforo", "ClaveUser123");
        assertThat(api.get(viewer, forum() + "/topics")).as("puede ver el foro").hasStatusOk();
        assertIdentical404(byItem(viewer, item), item, expected);
        assertThat(videoSpacesOfCourse()).as("el 404 no crea filas").isZero();
    }

    @Test
    void videoNotReadyIs404() {
        bunnyProvider(false);
        String sec = section(true);
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"clase.mp4\",\"sizeBytes\":3,\"contentType\":\"video/mp4\"}".formatted(sec));
        assertThat(r).hasStatus(201);
        String item = TenantApi.json(r, "$.itemId");   // subida sin completar: no está READY
        publishItem(item);
        String expected = notFoundBody();
        assertIdentical404(byItem(student, item), item, expected);
        assertIdentical404(byItem(teacher, item), item, expected);
        assertThat(videoSpacesOfCourse()).isZero();
    }

    @Test
    void draftVideoIs404ForStudentsAndOkForTeacher() {
        String sec = section(true);
        String item = s3Video(sec);   // ítem en borrador
        String expected = notFoundBody();
        assertIdentical404(byItem(student, item), item, expected);
        assertThat(videoSpacesOfCourse()).as("el 404 del alumno no crea filas").isZero();
        assertThat(byItem(teacher, item)).hasStatusOk();   // quien edita el material sí lo abre
        assertThat(videoSpacesOfCourse()).isEqualTo(1);

        // una vez creado, el alumno sigue sin verlo mientras sea borrador (la visibilidad se evalúa siempre)
        assertIdentical404(byItem(student, item), item, expected);
        publishItem(item);
        assertThat(byItem(student, item)).hasStatusOk();

        // sección en borrador: tampoco
        String draftSec = section(false);
        String other = s3Video(draftSec);
        publishItem(other);
        assertIdentical404(byItem(student, other), other, expected);
    }

    @Test
    void otherCourseItemIs404() {
        String item = visibleVideo();
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FOR2\",\"fullName\":\"Foro 2\"}"), "$.id");
        for (UUID u : List.of(teacherId, studentId)) {
            assertThat(api.post(admin, "/api/tenant/courses/" + other + "/enrollments",
                    "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(u, u.equals(teacherId) ? "teacher" : "student"))).hasStatus(201);
        }
        String expected = notFoundBody();
        assertIdentical404(api.get(student, "/api/tenant/courses/" + other + "/forum/video/by-item/" + item), item, expected);
        assertIdentical404(api.get(teacher, "/api/tenant/courses/" + other + "/forum/video/by-item/" + item), item, expected);
        assertThat(count("SELECT count(*) FROM forum_video WHERE item_id = ?::uuid", item)).isZero();
    }

    @Test
    void otherTenantItemIs404() {
        var other = fixtures.provision("oth");
        var otherApi = new TenantApi(mvc, other.host());
        String token = otherApi.login(other.adminEmail(), other.adminPassword());
        String oc = TenantApi.json(otherApi.post(token, "/api/tenant/courses", "{\"shortName\":\"X1\",\"fullName\":\"Otro\"}"), "$.id");
        String os = TenantApi.json(otherApi.post(token, "/api/tenant/courses/" + oc + "/sections", "{\"title\":\"S\"}"), "$.id");
        String foreign = TenantApi.json(otherApi.post(token, "/api/tenant/sections/" + os + "/items",
                "{\"kind\":\"VIDEO\",\"url\":\"https://youtu.be/dQw4w9WgXcQ\"}"), "$.id");
        String expected = notFoundBody();
        assertIdentical404(byItem(teacher, foreign), foreign, expected);
        assertIdentical404(byItem(student, foreign), foreign, expected);
        // el curso de la otra institución, desde esta: el curso no existe aquí
        assertThat(api.get(teacher, "/api/tenant/courses/" + oc + "/forum/video/by-item/" + foreign)).hasStatus(404);
        // y en la otra institución no se creó nada para ese ítem
        tenantSqlOf(other.tenantId(), j -> assertThat(j.queryForObject(
                "SELECT count(*) FROM forum_video WHERE item_id = ?::uuid", Integer.class, foreign)).isZero());
        assertThat(videoSpacesOfCourse()).isZero();
    }

    private void tenantSqlOf(UUID tenantId, Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.support.JdbcTransactionManager(dataSource))
                .executeWithoutResult(s -> {
                    jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenantId.toString());
                    work.accept(jdbc);
                });
    }

    @Test
    void unenrolledUserIs404AndCreatesNothing() {
        String item = visibleVideo();
        String expected = notFoundBody();
        assertIdentical404(byItem(outsider, item), item, expected);
        assertThat(videoSpacesOfCourse()).isZero();
    }

    // ---------------------------------------------------------------- lectura y escritura

    @Test
    void studentCanReadTheSpaceTopicsList() {
        String item = visibleVideo();
        String spaceId = TenantApi.json(byItem(student, item), "$.spaceId");
        var r = api.get(student, forum() + "/spaces/" + spaceId + "/topics");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(r, "$.items")).isEmpty();
    }

    @Test
    void spaceIsHiddenOnceTheItemIsNoLongerVisible() {
        String item = visibleVideo();
        String spaceId = TenantApi.json(byItem(student, item), "$.spaceId");
        assertThat(api.put(teacher, "/api/tenant/items/" + item + "/publication", "{\"status\":\"DRAFT\"}")).hasStatusOk();
        assertThat(api.get(student, forum() + "/spaces/" + spaceId + "/topics")).hasStatus(404);
        assertThat(api.get(teacher, forum() + "/spaces/" + spaceId + "/topics")).hasStatusOk();
    }

    @Test
    void writableFollowsTheCourseEnd() {
        String item = visibleVideo();
        Instant end = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"endAt\":\"%s\"}".formatted(end))).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(byItem(student, item), "$.writable")).isFalse();
    }

    // ---------------------------------------------------------------- limpieza

    @Test
    void deletingTheItemDeletesTheSpace() {
        String item = visibleVideo();
        String spaceId = TenantApi.json(byItem(student, item), "$.spaceId");
        assertThat(api.delete(teacher, "/api/tenant/items/" + item)).hasStatus(204);
        assertThat(count("SELECT count(*) FROM forum_space WHERE id = ?::uuid", spaceId)).isZero();
        assertThat(count("SELECT count(*) FROM forum_video WHERE space_id = ?::uuid", spaceId)).isZero();
        assertThat(videoSpacesOfCourse()).isZero();
    }

    @Test
    void deletingTheSectionDeletesItsVideoSpaces() {
        String sec = section(true);
        String item = s3Video(sec);
        publishItem(item);
        String spaceId = TenantApi.json(byItem(student, item), "$.spaceId");
        String keptItem = visibleVideo();
        String keptSpace = TenantApi.json(byItem(student, keptItem), "$.spaceId");
        assertThat(api.delete(teacher, "/api/tenant/sections/" + sec)).hasStatus(204);
        assertThat(count("SELECT count(*) FROM forum_space WHERE id = ?::uuid", spaceId)).isZero();
        assertThat(count("SELECT count(*) FROM forum_space WHERE id = ?::uuid", keptSpace)).as("el otro vídeo conserva su espacio").isEqualTo(1);
    }

    @Test
    void deletingTheCourseDeletesTheSpace() {
        String item = visibleVideo();
        String spaceId = TenantApi.json(byItem(student, item), "$.spaceId");
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId)).hasStatus(204);
        assertThat(count("SELECT count(*) FROM forum_space WHERE id = ?::uuid", spaceId)).isZero();
        assertThat(count("SELECT count(*) FROM forum_video WHERE space_id = ?::uuid", spaceId)).isZero();
    }

    // ---------------------------------------------------------------- aislamiento de rutas

    @Test
    void videoSpaceIsNotReachableThroughActivityRoutes() {
        String item = visibleVideo();
        String spaceId = TenantApi.json(byItem(teacher, item), "$.spaceId");
        String acts = forum() + "/activities/" + spaceId;
        assertThat(api.put(teacher, acts, "{\"title\":\"X\"}")).hasStatus(404);
        assertThat(api.get(teacher, acts + "/participation")).hasStatus(404);
        assertThat(api.get(teacher, acts + "/participation.csv")).hasStatus(404);
        assertThat(api.get(teacher, forum() + "/activities/by-item/" + item)).hasStatus(404);
        var acc = api.put(teacher, forum() + "/spaces/" + spaceId + "/topics/" + UUID.randomUUID() + "/accepted",
                "{\"postId\":\"" + UUID.randomUUID() + "\"}");
        assertThat(acc.getResponse().getStatus()).isIn(404, 409);
        // y no aparece en el muro
        assertThat(TenantApi.<List<Object>>json(listTopics(student, ""), "$.items")).isEmpty();
        assertThat(TenantApi.<String>json(api.get(student, forum() + "/space"), "$.kind")).isEqualTo("WALL");
    }

    @Test
    void wallAndActivitiesStillBehaveTheSame() {
        String topicId = topic(student, "GENERAL", "En el muro");
        assertThat(TenantApi.<List<Object>>json(listTopics(student2, ""), "$.items[*].id")).containsExactly(topicId);
        var act = activity("Debate");
        var r = api.get(student, forum() + "/activities/by-item/" + act.itemId());
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.space.kind")).isEqualTo("ACTIVITY");
        assertThat(api.get(student, forum() + "/spaces/" + act.spaceId() + "/topics")).hasStatusOk();
        assertThat(byItem(student, act.itemId().toString())).hasStatus(404);
    }
}
