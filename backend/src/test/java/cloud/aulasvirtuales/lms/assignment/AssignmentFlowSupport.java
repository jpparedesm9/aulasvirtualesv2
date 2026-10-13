package cloud.aulasvirtuales.lms.assignment;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Institución con un curso, una docente (rol teacher), dos alumnas (student) y una persona sin matrícula; S3 en memoria. Mismo
 * esquema que {@code ForumFlowSupport}, con ayudas para crear tareas y subir archivos de entrega.
 */
@Import(AssignmentFlowSupport.MemoryStorage.class)
public abstract class AssignmentFlowSupport extends AbstractIntegrationTest {

    @TestConfiguration
    public static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired protected MockMvcTester mvc;
    @Autowired protected TestFixtures fixtures;
    @Autowired protected InMemoryObjectStorage storage;
    @Autowired protected Assets assets;
    @Autowired protected DataSource dataSource;
    @Autowired protected Materials materials;

    protected TestFixtures.ProvisionedTenant t;
    protected TenantApi api;
    protected String admin;
    protected String teacher;
    protected String student;
    protected String student2;
    protected String outsider;
    protected String courseId;
    protected UUID teacherId;
    protected UUID studentId;
    protected UUID student2Id;
    protected UUID outsiderId;

    @BeforeEach
    void seedCourse() {
        t = fixtures.provision("tarea");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"TAR1\",\"fullName\":\"Tareas 1\"}"), "$.id");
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

    /** Matricula a la persona y devuelve el id de la matrícula. */
    protected String enrol(UUID userId, String role) {
        var r = api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$[0].id");
    }

    protected String assignments() { return "/api/tenant/courses/" + courseId + "/assignments"; }

    protected String assignment(String itemId) { return assignments() + "/" + itemId; }

    /** Sección del curso; publicada si se pide. */
    protected String section(String title, boolean published) {
        var s = api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"" + title + "\"}");
        assertThat(s).hasStatus(201);
        String id = TenantApi.json(s, "$.id");
        if (published) assertThat(api.put(teacher, "/api/tenant/sections/" + id + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return id;
    }

    /** Cuerpo de creación válido (los tres tipos, 10 puntos, sin fechas); se modifica por clave antes de enviarlo. */
    protected static Map<String, Object> cfg() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", "Ensayo");
        m.put("instructions", "Escribe un ensayo.");
        m.put("acceptFiles", true);
        m.put("acceptText", true);
        m.put("acceptLink", true);
        m.put("maxPoints", 10);
        return m;
    }

    protected static String json(Map<String, ?> map) {
        try {
            return JSON.writeValueAsString(map);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    protected MvcTestResult create(String token, String sectionId, Map<String, Object> body) {
        return api.post(token, assignments() + "/sections/" + sectionId, json(body));
    }

    /** Crea la tarea con la docente en una sección y devuelve su ítem (en borrador). */
    protected String createDraft(String sectionId, Map<String, Object> body) {
        var r = create(teacher, sectionId, body);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.itemId");
    }

    protected void publishItem(String itemId) {
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    /** Tarea publicada (sección e ítem) visible para las alumnas; devuelve el ítem. */
    protected String published(Map<String, Object> body) {
        String item = createDraft(section("Unidad", true), body);
        publishItem(item);
        return item;
    }

    protected MvcTestResult submit(String token, String itemId, String text, String link, List<String> assetIds) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("text", text);
        m.put("linkUrl", link);
        m.put("assetIds", assetIds);
        return api.put(token, assignment(itemId) + "/submission", json(m));
    }

    protected MvcTestResult submitText(String token, String itemId, String text) { return submit(token, itemId, text, null, List.of()); }

    protected String key(String assetId) { return "t/" + t.tenantId() + "/prv/" + java.time.Year.now() + "/" + assetId; }

    /** Ticket + PUT en memoria + complete por los endpoints de la tarea; devuelve el id del asset READY. */
    protected String uploadFile(String token, String itemId, String filename, byte[] bytes) {
        var r = api.post(token, assignment(itemId) + "/attachments",
                "{\"filename\":\"%s\",\"contentType\":\"application/pdf\",\"sizeBytes\":%d}".formatted(filename, bytes.length));
        assertThat(r).hasStatus(201);
        String assetId = TenantApi.json(r, "$.assetId");
        storage.put(key(assetId), "application/pdf", bytes);
        assertThat(api.post(token, assignment(itemId) + "/attachments/" + assetId + "/complete", "{}")).hasStatusOk();
        return assetId;
    }

    protected String uploadFile(String token, String itemId, String filename) {
        return uploadFile(token, itemId, filename, ("contenido de " + filename).getBytes(StandardCharsets.UTF_8));
    }

    /** Asset READY creado directamente con {@code Assets} (otro propósito o dueño), en la institución de prueba. */
    protected UUID directAsset(UUID ownerId, String filename, AssetPurpose purpose) {
        byte[] bytes = ("contenido de " + filename).getBytes(StandardCharsets.UTF_8);
        return TenantContext.runAs(t.tenantId(), () -> {
            UploadTicket ticket = assets.requestUpload(
                    new UploadRequest(filename, "application/pdf", bytes.length, UploadRequest.Visibility.PRIVATE, purpose), ownerId);
            storage.put(ticket.uploadUrl().substring("memory://put/".length()), "application/pdf", bytes);
            assets.complete(ticket.assetId());
            return ticket.assetId();
        });
    }

    protected boolean assetExists(String assetId) {
        return TenantContext.runAs(t.tenantId(), () -> assets.find(UUID.fromString(assetId)).isPresent());
    }

    /** ¿Sigue el objeto de S3 (en memoria) del asset? Se borra después del commit de quien borra el asset. */
    protected boolean objectExists(String assetId) { return storage.exists(key(assetId)); }

    /** Valor del campo o {@code null} si falta o es nulo. */
    protected static <T> T field(MvcTestResult r, String path) {
        try {
            return TenantApi.json(r, path);
        } catch (com.jayway.jsonpath.PathNotFoundException e) {
            return null;
        }
    }

    /** SQL directo con el rol de la aplicación y el tenant fijado (respeta la RLS). */
    protected void tenantSql(Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            work.accept(jdbc);
        });
    }
}
