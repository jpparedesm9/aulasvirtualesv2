package cloud.aulasvirtuales.lms.scorm;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.scorm.internal.PackageProcessor;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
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
 * Institución con un curso, una docente (rol teacher), una alumna (student) y una persona sin matrícula; S3 en memoria. Crea
 * actividades SCORM y sube sus paquetes <b>por la API</b> (ticket, objeto en {@link InMemoryObjectStorage} y {@code complete}) y los
 * procesa en el acto con {@link PackageProcessor} (en las pruebas no hay programador). {@link #readyActivity} deja una actividad con un
 * paquete vigente {@code READY} a partir de una carpeta de {@code src/test/resources/scorm/}. La usan las pruebas del módulo desde la
 * Tarea 5.
 */
@Import(ScormFixtures.MemoryStorage.class)
public abstract class ScormFixtures extends AbstractIntegrationTest {

    @TestConfiguration
    public static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired protected MockMvcTester mvc;
    @Autowired protected TestFixtures fixtures;
    @Autowired protected InMemoryObjectStorage storage;
    @Autowired protected DataSource dataSource;
    @Autowired protected PackageProcessor processor;

    protected TestFixtures.ProvisionedTenant t;
    protected TenantApi api;
    protected String admin;
    protected String teacher;
    protected String student;
    protected String outsider;
    protected String courseId;
    protected UUID teacherId;
    protected UUID studentId;

    @BeforeEach
    void seedScormCourse() {
        t = fixtures.provision("scorm");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = course("SCO1", "SCORM 1");
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        api.createUser(admin, "visita");
        enrol(courseId, teacherId, "teacher");
        enrol(courseId, studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        outsider = api.login("visita", "ClaveUser123");
    }

    // ------------------------------------------------------------------ curso

    /** Curso nuevo de la institución (lo crea la administración); devuelve su id. */
    protected String course(String shortName, String fullName) {
        var r = api.post(admin, "/api/tenant/courses", "{\"shortName\":\"%s\",\"fullName\":\"%s\"}".formatted(shortName, fullName));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    protected void enrol(String course, UUID userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + course + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    /** Estudiante nuevo matriculado en el curso; devuelve su id (entra con {@code ClaveUser123}). */
    protected UUID newStudent(String username) {
        UUID id = UUID.fromString(api.createUser(admin, username));
        enrol(courseId, id, "student");
        return id;
    }

    /** Sección del curso (por la API, como la docente); devuelve su id. */
    protected String section(String course) {
        var s = api.post(teacher, "/api/tenant/courses/" + course + "/sections", "{\"title\":\"Unidad\"}");
        assertThat(s).hasStatus(201);
        return TenantApi.json(s, "$.id");
    }

    /** Cierra el periodo del curso: queda de solo lectura. */
    protected void closeCoursePeriod() {
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
    }

    /** Publica el ítem y su sección: lo ven los estudiantes. */
    protected void publish(String itemId) {
        String section = tenantQuery(String.class, "SELECT section_id::text FROM course_item WHERE id = ?::uuid", itemId);
        assertThat(api.put(teacher, "/api/tenant/sections/" + section + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    // ------------------------------------------------------------------ actividad y paquete

    protected String scorms(String course) { return "/api/tenant/courses/" + course + "/scorm"; }

    protected String scorm(String itemId) { return scorms(courseId) + "/" + itemId; }

    /** Actividad SCORM nueva por la API (la docente, en una sección nueva del curso); devuelve el id del ítem. */
    protected String newScorm(String title) {
        var r = api.post(teacher, scorms(courseId) + "/sections/" + section(courseId), "{\"title\":\"%s\"}".formatted(title));
        assertThat(r).as(TenantApi.body(r)).hasStatus(201);
        return TenantApi.json(r, "$.itemId");
    }

    /** Pide el ticket de subida del {@code .zip} como {@code token}. */
    protected MvcTestResult requestUpload(String token, String itemId, String filename, String contentType, long sizeBytes) {
        return api.post(token, scorm(itemId) + "/package/upload",
                "{\"filename\":\"%s\",\"contentType\":\"%s\",\"sizeBytes\":%d}".formatted(filename, contentType, sizeBytes));
    }

    /** Pide el ticket como la docente y deja el {@code .zip} en el almacén; devuelve el id del asset (aún sin completar). */
    protected String stageZip(String itemId, Path zip) {
        byte[] bytes = bytes(zip);
        var ticket = requestUpload(teacher, itemId, "paquete.zip", "application/zip", bytes.length);
        assertThat(ticket).as(TenantApi.body(ticket)).hasStatus(201);
        String url = TenantApi.json(ticket, "$.uploadUrl");
        assertThat(url).startsWith("memory://put/");
        storage.put(url.substring("memory://put/".length()), "application/zip", bytes);
        return TenantApi.json(ticket, "$.assetId");
    }

    /** Completa la subida de un asset como {@code token}. */
    protected MvcTestResult complete(String token, String itemId, String assetId) {
        return api.post(token, scorm(itemId) + "/package/" + assetId + "/complete", "{}");
    }

    /** Sube el {@code .zip} entero como la docente (ticket, objeto y {@code complete}); devuelve el id del paquete nuevo. */
    protected String upload(String itemId, Path zip) {
        var r = complete(teacher, itemId, stageZip(itemId, zip));
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        return TenantApi.json(r, "$.id");
    }

    /** Procesa en el acto el paquete (lo que haría el trabajo de fondo). */
    protected void process(String packageId) {
        TenantContext.runAs(t.tenantId(), () -> processor.process(UUID.fromString(packageId)));
    }

    /** Sube la carpeta de prueba como paquete y lo procesa; devuelve el id del paquete. */
    protected String uploadReady(String itemId, String folder) {
        String pkg = upload(itemId, ScormTestZips.zip(folder));
        process(pkg);
        assertThat(packageStatus(pkg)).isEqualTo("READY");
        return pkg;
    }

    /** Actividad nueva con el paquete de esa carpeta ({@code una-12}, {@code dos-2004-3a}…) vigente y {@code READY}; devuelve el ítem. */
    protected String readyActivity(String title, String folder) {
        String item = newScorm(title);
        uploadReady(item, folder);
        return item;
    }

    protected String packageStatus(String packageId) {
        return tenantQuery(String.class, "SELECT status FROM scorm_package WHERE id = ?::uuid", packageId);
    }

    /** El id del paquete vigente de la actividad (o nulo). */
    protected String currentPackage(String itemId) {
        List<String> ids = tenantList("SELECT id::text FROM scorm_package WHERE item_id = ?::uuid AND is_current", itemId);
        return ids.isEmpty() ? null : ids.getFirst();
    }

    /** Como {@link #readyActivity} y además publicada (ítem y sección): la ven y la juegan los estudiantes. */
    protected String playableActivity(String title, String folder) {
        String item = readyActivity(title, folder);
        publish(item);
        return item;
    }

    /** Cambia la configuración como la docente (exige 200). */
    protected void configure(String itemId, String json) {
        var r = api.patch(teacher, scorm(itemId), json);
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
    }

    // ------------------------------------------------------------------ jugar

    /** {@code POST /launch} como {@code token}; con {@code newAttempt} pide un intento nuevo. */
    protected MvcTestResult launch(String token, String itemId, boolean newAttempt) {
        return api.post(token, scorm(itemId) + "/launch", newAttempt ? "{\"newAttempt\":true}" : "{}");
    }

    /** Lanza (sin pedir intento nuevo) y exige 200. */
    protected MvcTestResult launched(String token, String itemId) {
        var r = launch(token, itemId, false);
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        return r;
    }

    /** {@code GET /me} como {@code token}. */
    protected MvcTestResult me(String token, String itemId) {
        return api.get(token, scorm(itemId) + "/me");
    }

    /** {@code PUT} de un {@code commit}: {@code changes} es el objeto JSON de los elementos cambiados. */
    protected MvcTestResult commit(String token, String itemId, String attemptId, String scoId, int seq, String changes, boolean terminate) {
        return api.put(token, scorm(itemId) + "/attempts/" + attemptId + "/scos/" + scoId,
                "{\"seq\":%d,\"changes\":%s,\"terminate\":%s}".formatted(seq, changes, terminate));
    }

    /** Como {@link #commit} y exige 200. */
    protected MvcTestResult committed(String token, String itemId, String attemptId, String scoId, int seq, String changes) {
        var r = commit(token, itemId, attemptId, scoId, seq, changes, false);
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        return r;
    }

    /** El id del módulo con ese {@code identifier} en el paquete. */
    protected String scoId(String packageId, String identifier) {
        return tenantQuery(String.class, "SELECT id::text FROM scorm_sco WHERE package_id = ?::uuid AND identifier = ?", packageId, identifier);
    }

    /** El id del módulo con ese {@code identifier} en el paquete vigente de la actividad. */
    protected String currentSco(String itemId, String identifier) {
        return scoId(currentPackage(itemId), identifier);
    }

    /** Un {@code count(*)} con el tenant fijado. */
    protected int rows(String sql, Object... args) { return tenantQuery(Integer.class, sql, args); }

    // ------------------------------------------------------------------ SQL y aserciones

    /** SQL directo con el rol de la aplicación y el tenant fijado (respeta la RLS). */
    protected void tenantSql(Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            work.accept(jdbc);
        });
    }

    /** Un único valor de una consulta SQL con el tenant fijado. */
    protected <T> T tenantQuery(Class<T> type, String sql, Object... args) {
        AtomicReference<T> out = new AtomicReference<>();
        tenantSql(j -> out.set(j.queryForObject(sql, type, args)));
        return out.get();
    }

    /** Una columna de texto de una consulta SQL con el tenant fijado. */
    protected List<String> tenantList(String sql, Object... args) {
        AtomicReference<List<String>> out = new AtomicReference<>();
        tenantSql(j -> out.set(j.queryForList(sql, String.class, args)));
        return out.get();
    }

    /** 422 {@code VALIDATION} con ese campo y motivo entre sus errores. */
    protected static void assertInvalid(MvcTestResult r, String field, String reason) {
        assertThat(r).hasStatus(422);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("VALIDATION");
        List<Map<String, String>> errors = TenantApi.json(r, "$.errors");
        assertThat(errors).as(TenantApi.body(r)).contains(Map.of("field", field, "reason", reason));
    }

    protected static byte[] bytes(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
