package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Year;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Institución con un curso, una docente (rol teacher), una alumna (student) y una persona sin matrícula. Cada subclase lleva
 * {@code @Import(MaterialFlowSupport.MemoryStorage.class)} (así todas comparten el mismo contexto de Spring).
 */
abstract class MaterialFlowSupport extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;
    @Autowired DataSource dataSource;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    String teacher;
    String student;
    String outsider;
    String courseId;
    String teacherId;
    String studentId;
    String outsiderId;

    @BeforeEach
    void seedCourse() {
        t = fixtures.provision("mat");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT1\",\"fullName\":\"Material 1\"}"), "$.id");
        teacherId = api.createUser(admin, "profe");
        studentId = api.createUser(admin, "alumna");
        outsiderId = api.createUser(admin, "visita");
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        outsider = api.login("visita", "ClaveUser123");
    }

    void enrol(String userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    MvcTestResult getMaterial(String token, boolean asStudent) {
        return api.get(token, "/api/tenant/courses/" + courseId + "/material" + (asStudent ? "?view=student" : ""));
    }

    List<Object> sectionTitles(String token) { return TenantApi.json(getMaterial(token, false), "$.sections[*].title"); }

    List<Object> sectionPositions(String token) { return TenantApi.json(getMaterial(token, false), "$.sections[*].position"); }

    List<Object> itemTitles(String token, String sectionId) {
        return TenantApi.json(getMaterial(token, false), "$.sections[?(@.id=='" + sectionId + "')].items[*].title");
    }

    String section(String title) {
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"%s\"}".formatted(title));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    String link(String sectionId, String title, String url) {
        var r = api.post(teacher, "/api/tenant/sections/" + sectionId + "/items",
                "{\"kind\":\"LINK\",\"title\":\"%s\",\"url\":\"%s\"}".formatted(title, url));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    String youtube(String sectionId, String url) {
        var r = api.post(teacher, "/api/tenant/sections/" + sectionId + "/items", "{\"kind\":\"VIDEO\",\"url\":\"%s\"}".formatted(url));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    MvcTestResult requestTicket(String token, String filename, String contentType, long size) {
        return api.post(token, "/api/tenant/courses/" + courseId + "/material/uploads",
                "{\"filename\":\"%s\",\"contentType\":\"%s\",\"sizeBytes\":%d}".formatted(filename, contentType, size));
    }

    String ticket(String token, String filename, String contentType, long size) {
        var r = requestTicket(token, filename, contentType, size);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.assetId");
    }

    MvcTestResult createFile(String token, String sectionId, String assetId, String title) {
        return api.post(token, "/api/tenant/sections/" + sectionId + "/items",
                "{\"kind\":\"FILE\",\"assetId\":\"%s\",\"title\":\"%s\"}".formatted(assetId, title));
    }

    /** Subida completa como la hace el navegador: ticket → PUT a S3 (en memoria) → crear el ítem (HEAD incluido). */
    String uploadFile(String sectionId, String filename, String contentType, byte[] bytes) {
        String assetId = ticket(teacher, filename, contentType, bytes.length);
        storage.put(key(assetId), contentType, bytes);
        var r = createFile(teacher, sectionId, assetId, filename.replaceAll("\\.[^.]+$", ""));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    String key(String assetId) { return "t/" + t.tenantId() + "/prv/" + Year.now() + "/" + assetId; }

    void publishSection(String sectionId) {
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    void publishItem(String itemId) {
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    /**
     * Crea un periodo, se lo asigna al curso y lo cierra: el curso queda de solo lectura. Devuelve el id del periodo. Todo lo que la
     * prueba necesite crear en el curso va antes (con el periodo cerrado, cambiar el curso responde 409).
     */
    String closeCourse() {
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        periodStatus(period, "CLOSED");
        return period;
    }

    void periodStatus(String periodId, String status) {
        assertThat(api.put(admin, "/api/tenant/periods/" + periodId + "/status", "{\"status\":\"%s\"}".formatted(status))).hasStatusOk();
    }

    static void readOnly(MvcTestResult r) {
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
    }

    /** SQL directo con el rol de la aplicación y el tenant fijado (respeta la RLS). */
    void tenantSql(Consumer<JdbcTemplate> work) { tenantSql(t.tenantId(), work); }

    /** Igual, para otra institución (pruebas de aislamiento entre instituciones). */
    void tenantSql(UUID tenantId, Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenantId.toString());
            work.accept(jdbc);
        });
    }

    /** Lleva al pasado la fecha programada (simula que llegó la hora sin esperar). */
    void backdate(String table, String id) {
        assertThat(Set.of("course_section", "course_item")).contains(table);
        tenantSql(jdbc -> assertThat(jdbc.update("UPDATE " + table + " SET publish_at = now() - interval '1 minute' WHERE id = ?::uuid", id)).isEqualTo(1));
    }

    void setQuota(Long fileBytesLimit, Long maxFileBytes) {
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO tenant_quota(tenant_id, file_bytes_limit, max_file_bytes) VALUES (?, ?, ?)
                ON CONFLICT (tenant_id) DO UPDATE SET file_bytes_limit = EXCLUDED.file_bytes_limit, max_file_bytes = EXCLUDED.max_file_bytes""",
                t.tenantId(), fileBytesLimit, maxFileBytes));
    }

    /** Valor de un campo del vídeo de un ítem en el material del docente (null si el ítem no está). */
    Object itemVideo(String itemId, String field) {
        List<Object> values = TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[?(@.id=='" + itemId + "')].video." + field);
        return values.isEmpty() ? null : values.get(0);
    }

    /** Proveedor de vídeo asignado a la institución (null = sin asignar; en producción solo lo cambia el superadmin). */
    void setVideoProvider(MediaProvider provider) { setVideoProvider(t.tenantId(), provider); }

    void setVideoProvider(UUID tenantId, MediaProvider provider) {
        tenantSql(tenantId, jdbc -> jdbc.update("""
                INSERT INTO tenant_quota(tenant_id, video_provider) VALUES (?, ?)
                ON CONFLICT (tenant_id) DO UPDATE SET video_provider = EXCLUDED.video_provider""", tenantId, provider == null ? null : provider.name()));
    }

    void setVideoQuota(Long limit, Long max) {
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO tenant_quota(tenant_id, video_bytes_limit, max_video_bytes) VALUES (?, ?, ?)
                ON CONFLICT (tenant_id) DO UPDATE SET video_bytes_limit = EXCLUDED.video_bytes_limit, max_video_bytes = EXCLUDED.max_video_bytes""",
                t.tenantId(), limit, max));
    }

    /** Un campo de GET …/material/quota visto por la docente. */
    Object quota(String field) {
        return TenantApi.json(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota"), "$." + field);
    }

    MvcTestResult requestS3Video(String token, String sectionId, String filename, String contentType, long size) {
        return api.post(token, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"%s\",\"sizeBytes\":%d,\"contentType\":\"%s\"}".formatted(sectionId, filename, size, contentType));
    }

    MvcTestResult completeVideo(String token, String itemId) {
        return api.post(token, "/api/tenant/items/" + itemId + "/video-upload/complete", "{}");
    }

    /** Vídeo por el camino S3 como lo sube el navegador: ticket → PUT (en memoria) → completar. Devuelve el id del ítem. */
    String s3VideoItem(String sectionId, String filename, byte[] bytes) {
        var r = requestS3Video(teacher, sectionId, filename, "video/mp4", bytes.length);
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        String itemId = TenantApi.json(r, "$.itemId");
        String assetId = TenantApi.json(r, "$.assetId");
        storage.put(key(assetId), "video/mp4", bytes);
        assertThat(completeVideo(teacher, itemId)).hasStatusOk();
        return itemId;
    }

    /** Vídeo S3 insertado a mano (asset + vídeo) con la antigüedad dada, para probar cuota y limpieza sin pasar por la API. */
    void s3Video(String status, long declared, Long size, int hoursAgo) {
        UUID asset = UUID.randomUUID();
        tenantSql(jdbc -> {
            jdbc.update("""
                    INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose, created_at)
                    VALUES (?, ?, ?, 'video/mp4', ?, 'v.mp4', 'PRIVATE', ?, 'COURSE_VIDEO', now() - make_interval(hours => ?))""",
                    asset, t.tenantId(), "t/" + t.tenantId() + "/prv/2026/" + asset, size == null ? declared : size,
                    "READY".equals(status) ? "READY" : "PENDING", hoursAgo);
            jdbc.update("""
                    INSERT INTO media_video(id, tenant_id, provider, external_id, asset_id, title, status, size_bytes, declared_size_bytes, created_at)
                    VALUES (?, ?, 'S3', ?, ?, 'V', ?, ?, ?, now() - make_interval(hours => ?))""",
                    UUID.randomUUID(), t.tenantId(), asset.toString(), asset, status, size, declared, hoursAgo);
        });
    }
}
