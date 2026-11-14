package cloud.aulasvirtuales.lms.quiz;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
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
 * Institución con un curso, una docente (rol teacher), una alumna (student) y una persona sin matrícula; S3 en memoria. Mismo
 * esquema que {@code AssignmentFlowSupport}, con ayudas para el banco de preguntas y para sembrar cuestionarios por SQL.
 */
@Import(QuizFlowSupport.MemoryStorage.class)
public abstract class QuizFlowSupport extends AbstractIntegrationTest {

    @TestConfiguration
    public static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired protected MockMvcTester mvc;
    @Autowired protected TestFixtures fixtures;
    @Autowired protected InMemoryObjectStorage storage;
    @Autowired protected DataSource dataSource;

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
    void seedCourse() {
        t = fixtures.provision("quiz");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = course("CUE1", "Cuestionarios 1");
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        studentId = UUID.fromString(api.createUser(admin, "alumna"));
        api.createUser(admin, "visita");
        enrol(courseId, teacherId, "teacher");
        enrol(courseId, studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        outsider = api.login("visita", "ClaveUser123");
    }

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

    protected String bank(String course) { return "/api/tenant/courses/" + course + "/question-bank"; }

    protected String bank() { return bank(courseId); }

    /** Sección del curso (por la API, como la docente); devuelve su id. */
    protected String section(String course) {
        var s = api.post(teacher, "/api/tenant/courses/" + course + "/sections", "{\"title\":\"Unidad\"}");
        assertThat(s).hasStatus(201);
        return TenantApi.json(s, "$.id");
    }

    /** SQL directo con el rol de la aplicación y el tenant fijado (respeta la RLS). */
    protected void tenantSql(Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            work.accept(jdbc);
        });
    }

    /** Ítem QUIZ con su configuración, sembrado por SQL en una sección del curso (crear cuestionarios llega en la Tarea 7). */
    protected UUID quizItem(String course, String title) {
        UUID item = UUID.randomUUID();
        UUID sectionId = UUID.fromString(section(course));
        tenantSql(j -> {
            j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position) VALUES (?, ?, ?::uuid, ?, 'QUIZ', ?, 0)",
                    item, t.tenantId(), course, sectionId, title);
            j.update("INSERT INTO quiz_activity(item_id, tenant_id) VALUES (?, ?)", item, t.tenantId());
        });
        return item;
    }

    /** Casilla fija del cuestionario con la pregunta dada. */
    protected void slot(UUID item, String questionId, int position) {
        tenantSql(j -> j.update("INSERT INTO quiz_slot(id, tenant_id, item_id, position, question_id) VALUES (?, ?, ?, ?, ?::uuid)",
                UUID.randomUUID(), t.tenantId(), item, position, questionId));
    }

    protected String quizzes(String course) { return "/api/tenant/courses/" + course + "/quizzes"; }

    protected String quiz(String itemId) { return quizzes(courseId) + "/" + itemId; }

    /** Cuestionario nuevo por la API (la docente, en una sección nueva del curso); devuelve el id del ítem. */
    protected String newQuiz(String course, String title) {
        var r = api.post(teacher, quizzes(course) + "/sections/" + section(course), "{\"title\":\"%s\"}".formatted(title));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.itemId");
    }

    /** Pregunta del banco del curso (la docente); {@code categoryId} nulo = la categoría por omisión. Devuelve su id. */
    protected String newQuestion(String course, String type, String name, String categoryId) {
        String data = switch (type) {
            case "TRUE_FALSE" -> "{\"type\":\"trueFalse\",\"correct\":true}";
            case "DESCRIPTION" -> "{\"type\":\"description\"}";
            case "ESSAY" -> "{\"type\":\"essay\"}";
            default -> throw new IllegalArgumentException(type);
        };
        String category = categoryId == null ? "" : ",\"categoryId\":\"" + categoryId + "\"";
        var r = api.post(teacher, bank(course) + "/questions", """
                {"type":"%s","name":"%s","textMd":"Enunciado de %s","data":%s%s}""".formatted(type, name, name, data, category));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    /** Categoría nueva del banco del curso; devuelve su id. */
    protected String newCategory(String course, String name) {
        var r = api.post(teacher, bank(course) + "/categories", "{\"name\":\"" + name + "\"}");
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    /** Cierra el periodo del curso: queda de solo lectura. */
    protected void closeCoursePeriod() {
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
    }

    /** 422 {@code VALIDATION} con ese campo y motivo entre sus errores. */
    protected static void assertInvalid(MvcTestResult r, String field, String reason) {
        assertThat(r).hasStatus(422);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("VALIDATION");
        List<Map<String, String>> errors = TenantApi.json(r, "$.errors");
        assertThat(errors).as(TenantApi.body(r)).contains(Map.of("field", field, "reason", reason));
    }

    /** Un único valor de una consulta SQL con el tenant fijado. */
    protected <T> T tenantQuery(Class<T> type, String sql, Object... args) {
        AtomicReference<T> out = new AtomicReference<>();
        tenantSql(j -> out.set(j.queryForObject(sql, type, args)));
        return out.get();
    }

    /** Pregunta del banco con un {@code data} cualquiera (JSON); {@code categoryId} nulo = la categoría por omisión. Devuelve su id. */
    protected String question(String course, String type, String name, String dataJson, String categoryId) {
        String category = categoryId == null ? "" : ",\"categoryId\":\"" + categoryId + "\"";
        var r = api.post(teacher, bank(course) + "/questions", """
                {"type":"%s","name":"%s","textMd":"Enunciado de %s","generalFeedbackMd":"General de %s","data":%s%s}"""
                .formatted(type, name, name, name, dataJson, category));
        assertThat(r).as(TenantApi.body(r)).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    /** Reemplaza la estructura del cuestionario (lista JSON de casillas) como la docente. */
    protected void structure(String itemId, String slotsJson) {
        var r = api.put(teacher, quiz(itemId) + "/structure", slotsJson);
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
    }

    /** Publica el cuestionario y su sección: lo ven los estudiantes. */
    protected void publish(String itemId) {
        String section = tenantQuery(String.class, "SELECT section_id::text FROM course_item WHERE id = ?::uuid", itemId);
        assertThat(api.put(teacher, "/api/tenant/sections/" + section + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        assertThat(api.put(teacher, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    /** Estudiante nuevo matriculado en el curso; devuelve su id (entra con {@code ClaveUser123}). */
    protected UUID newStudent(String username) {
        UUID id = UUID.fromString(api.createUser(admin, username));
        enrol(courseId, id, "student");
        return id;
    }

    /** Empieza (o retoma) por la API el intento de {@code token} en el cuestionario; devuelve su id. */
    protected String startAttemptAs(String token, String itemId) {
        var r = api.post(token, quiz(itemId) + "/attempts", "{}");
        assertThat(r.getResponse().getStatus()).as(TenantApi.body(r)).isIn(200, 201);
        return TenantApi.json(r, "$.attemptId");
    }

    /** La clave opaca, en ese intento, de la opción con ese texto en la pregunta {@code position}. */
    protected String optionKeyAs(String token, String itemId, String attemptId, int position, String text) {
        List<String> keys = TenantApi.json(api.get(token, quiz(itemId) + "/attempts/" + attemptId),
                "$.questions[" + position + "].options[?(@.text=='" + text + "')].id");
        assertThat(keys).hasSize(1);
        return keys.getFirst();
    }

    /** Guarda una respuesta (JSON de {@code Response}, con las claves del intento) con la secuencia 1. */
    protected void answerAs(String token, String itemId, String attemptId, int position, String responseJson) {
        var r = api.put(token, quiz(itemId) + "/attempts/" + attemptId + "/answers/" + position,
                "{\"response\":%s,\"seq\":1}".formatted(responseJson));
        assertThat(r).as(TenantApi.body(r)).hasStatus(204);
    }

    /** Envía el intento por la API. */
    protected void submitAs(String token, String itemId, String attemptId) {
        var r = api.post(token, quiz(itemId) + "/attempts/" + attemptId + "/submit", "{}");
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
    }

    /** Intento ya enviado de la alumna (vista previa o real); devuelve su id. */
    protected UUID attempt(UUID item, String course, int number, boolean preview) {
        UUID id = UUID.randomUUID();
        tenantSql(j -> j.update("""
                INSERT INTO quiz_attempt(id, tenant_id, item_id, course_id, user_id, number, state, preview, started_at)
                VALUES (?, ?, ?, ?::uuid, ?, ?, 'GRADED', ?, now())""", id, t.tenantId(), item, course, studentId, number, preview));
        return id;
    }
}
