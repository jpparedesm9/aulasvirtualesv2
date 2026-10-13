package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.forum.ForumActivityFixture;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Institución con un curso, una docente (rol teacher), dos alumnas (student) y una persona sin matrícula; S3 en memoria para
 * crear adjuntos directamente con {@link Assets} (los endpoints de subida del foro llegan en otra tarea).
 */
@Import(ForumFlowSupport.MemoryStorage.class)
abstract class ForumFlowSupport extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;
    @Autowired Assets assets;
    @Autowired DataSource dataSource;
    @Autowired Materials materials;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String teacher;
    String student;
    String student2;
    String outsider;
    String courseId;
    UUID teacherId;
    UUID studentId;
    UUID student2Id;
    UUID outsiderId;

    @BeforeEach
    void seedCourse() {
        t = fixtures.provision("foro");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"FOR1\",\"fullName\":\"Foro 1\"}"), "$.id");
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        student2Id = UUID.fromString(api.createUser(admin, "alumno2"));
        outsiderId = UUID.fromString(api.createUser(admin, "visita"));
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        enrol(student2Id, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        student2 = api.login("alumno2", "ClaveUser123");
        outsider = api.login("visita", "ClaveUser123");
    }

    void enrol(UUID userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    String forum() { return "/api/tenant/courses/" + courseId + "/forum"; }

    /**
     * Actividad de foro COMPLETA en el curso de prueba, creada por la docente (sección e ítem FORUM publicados, espacio
     * {@code ACTIVITY} y fila {@code forum_activity} con política OPEN); ver {@link ForumActivityFixture}. Devuelve su espacio.
     */
    ForumActivityFixture.Activity activity(String title) {
        return new ForumActivityFixture(api, materials, dataSource, t.tenantId()).create(UUID.fromString(courseId), teacherId, teacher, title);
    }

    /**
     * Ítem de vídeo S3 en estado READY, publicado en una sección publicada (visible para las alumnas), creado por la docente: ticket
     * de subida con Bunny desactivado, PUT en el almacenamiento en memoria y {@code complete}. Devuelve el id del ítem.
     */
    String visibleS3Video() {
        tenantSql(j -> j.update("""
                INSERT INTO tenant_quota(tenant_id, bunny_enabled) VALUES (?, false)
                ON CONFLICT (tenant_id) DO UPDATE SET bunny_enabled = false""", t.tenantId()));
        var s = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Semana\"}");
        assertThat(s).hasStatus(201);
        String sectionId = TenantApi.json(s, "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"clase.mp4\",\"sizeBytes\":3,\"contentType\":\"video/mp4\"}".formatted(sectionId));
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        String itemId = TenantApi.json(r, "$.itemId");
        storage.put("t/" + t.tenantId() + "/prv/" + java.time.Year.now() + "/" + TenantApi.json(r, "$.assetId"), "video/mp4", new byte[] {1, 2, 3});
        assertThat(api.post(teacher, "/api/tenant/items/" + itemId + "/video-upload/complete", "{}")).hasStatusOk();
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return itemId;
    }

    /** Atajo de {@link #activity}: solo el id del espacio. */
    UUID activitySpace(String title) { return activity(title).spaceId(); }

    MvcTestResult createTopic(String token, String category, String title, String body, List<UUID> attachmentIds) {
        return api.post(token, forum() + "/topics", "{\"category\":\"%s\",\"title\":\"%s\",\"body\":\"%s\",\"attachmentIds\":%s}"
                .formatted(category, title, body, ids(attachmentIds)));
    }

    /** Crea un tema y devuelve su id. */
    String topic(String token, String category, String title) {
        var r = createTopic(token, category, title, "Cuerpo de " + title, List.of());
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.topic.id");
    }

    /** Id del mensaje raíz de un tema. */
    String rootPost(String token, String topicId) {
        return TenantApi.json(openTopic(token, topicId), "$.posts[0].id");
    }

    MvcTestResult openTopic(String token, String topicId) { return api.get(token, forum() + "/topics/" + topicId); }

    MvcTestResult reply(String token, String topicId, String parentId, String body, List<UUID> attachmentIds) {
        return api.post(token, forum() + "/topics/" + topicId + "/posts", "{\"parentId\":%s,\"body\":\"%s\",\"attachmentIds\":%s}"
                .formatted(parentId == null ? "null" : "\"" + parentId + "\"", body, ids(attachmentIds)));
    }

    /** Responde y devuelve el id del mensaje nuevo. */
    String replyOk(String token, String topicId, String parentId, String body) {
        var r = reply(token, topicId, parentId, body, List.of());
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    MvcTestResult listTopics(String token, String query) { return api.get(token, forum() + "/topics" + query); }

    /** Valor de un campo del tema en el muro (null si no aparece en la primera página). */
    Object wallField(String token, String topicId, String field) {
        List<Object> values = TenantApi.json(listTopics(token, ""), "$.items[?(@.id=='" + topicId + "')]." + field);
        return values.isEmpty() ? null : values.get(0);
    }

    /** Adjunto del foro creado directamente con {@code Assets} en la institución dada; READY si se pide (PUT en memoria + complete). */
    UUID attachment(UUID tenantId, UUID ownerId, String filename, String contentType, boolean ready) {
        return attachment(tenantId, ownerId, filename, contentType, ready, AssetPurpose.FORUM_ATTACHMENT);
    }

    UUID attachment(UUID tenantId, UUID ownerId, String filename, String contentType, boolean ready, AssetPurpose purpose) {
        byte[] bytes = ("contenido de " + filename).getBytes(StandardCharsets.UTF_8);
        return TenantContext.runAs(tenantId, () -> {
            UploadTicket ticket = assets.requestUpload(
                    new UploadRequest(filename, contentType, bytes.length, UploadRequest.Visibility.PRIVATE, purpose), ownerId);
            if (ready) {
                storage.put(ticket.uploadUrl().substring("memory://put/".length()), contentType, bytes);
                assets.complete(ticket.assetId());
            }
            return ticket.assetId();
        });
    }

    UUID attachment(UUID ownerId, String filename) { return attachment(t.tenantId(), ownerId, filename, "image/png", true); }

    /** Tipos de los avisos de la campana del usuario. */
    List<Object> notificationTypes(String token) { return TenantApi.json(api.get(token, "/api/tenant/notifications"), "$.items[*].type"); }

    /** Parámetros (JSON) de los avisos de un tipo que recibió el usuario, del más antiguo al más reciente. */
    List<String> notificationParams(UUID userId, String type) {
        List<String> out = new java.util.ArrayList<>();
        tenantSql(j -> out.addAll(j.queryForList("SELECT params::text FROM notification WHERE user_id = ? AND type = ? ORDER BY created_at, id",
                String.class, userId, type)));
        return out;
    }

    /** SQL directo con el rol de la aplicación y el tenant fijado (respeta la RLS). */
    void tenantSql(Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            work.accept(jdbc);
        });
    }

    static String ids(List<UUID> ids) {
        return ids.stream().map(id -> "\"" + id + "\"").collect(Collectors.joining(",", "[", "]"));
    }
}
