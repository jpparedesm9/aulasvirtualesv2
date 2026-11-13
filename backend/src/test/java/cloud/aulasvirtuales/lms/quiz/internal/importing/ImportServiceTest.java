package cloud.aulasvirtuales.lms.quiz.internal.importing;

import static cloud.aulasvirtuales.lms.quiz.internal.importing.GiftParserTest.fixture;
import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/**
 * Importar Moodle XML y GIFT al banco: la vista previa no escribe nada en el banco, confirmar crea las preguntas ({@code origin=IMPORT}),
 * sus categorías y sus imágenes; el token es de quien lo pidió y vence a los 15 minutos; los límites del archivo.
 */
class ImportServiceTest extends QuizFlowSupport {

    @Autowired ProblemAdvice problems;

    // ------------------------------------------------------------------ ayudas

    private MvcTestResult preview(String token, String course, String filename, byte[] content) {
        return mvc.post().uri(bank(course) + "/import/preview").header("Host", t.host()).header("Authorization", "Bearer " + token)
                .multipart().file(new MockMultipartFile("file", filename, "application/octet-stream", content)).exchange();
    }

    private String previewToken(String token, String course, String filename, byte[] content) {
        var r = preview(token, course, filename, content);
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.token");
    }

    private MvcTestResult confirm(String token, String course, String importToken, String targetCategoryId) {
        String body = targetCategoryId == null ? "{\"token\":\"%s\"}".formatted(importToken)
                : "{\"token\":\"%s\",\"targetCategoryId\":\"%s\"}".formatted(importToken, targetCategoryId);
        return api.post(token, bank(course) + "/import/confirm", body);
    }

    private int count(String sql) {
        int[] n = new int[1];
        tenantSql(j -> n[0] = j.queryForObject(sql, Integer.class));
        return n[0];
    }

    private String category(String course, String name) {
        var r = api.post(teacher, bank(course) + "/categories", "{\"name\":\"" + name + "\"}");
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private static void fileInvalid(MvcTestResult r, String reason) {
        assertThat(r).hasStatus(422);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("IMPORT_FILE_INVALID");
        assertThat(TenantApi.<String>json(r, "$.reason")).isEqualTo(reason);
    }

    // ------------------------------------------------------------------ vista previa

    @Test
    void thePreviewReportsAndWritesNothingToTheBank() {
        var r = preview(teacher, courseId, "banco.xml", fixture("todos-los-tipos.xml"));
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.token")).isNotBlank();
        assertThat(TenantApi.<String>json(r, "$.format")).isEqualTo("XML");
        assertThat(TenantApi.<Integer>json(r, "$.total")).isEqualTo(10);
        assertThat(TenantApi.<Integer>json(r, "$.byType.NUMERICAL")).isEqualTo(2);
        assertThat(TenantApi.<Integer>json(r, "$.byType.SINGLE_CHOICE")).isEqualTo(1);
        assertThat(TenantApi.<List<String>>json(r, "$.categories")).containsExactly("Unidad 1 / Fracciones", "Unidad 2");
        assertThat(TenantApi.<List<Integer>>json(r, "$.simplified[*].index")).containsExactly(6, 9);
        assertThat(TenantApi.<List<String>>json(r, "$.simplified[*].name")).containsExactly("Distancia", "Fotosíntesis");
        assertThat(TenantApi.<List<Object>>json(r, "$.skipped")).isEmpty();

        assertThat(count("SELECT count(*) FROM quiz_question")).isZero();
        assertThat(count("SELECT count(*) FROM quiz_question_category")).isZero();
        assertThat(count("SELECT count(*) FROM asset WHERE purpose = 'QUIZ_IMAGE'")).isZero();
    }

    @Test
    void theGiftFormatIsDetectedAndUnsupportedOnesAreReported() {
        var gift = preview(teacher, courseId, "preguntas.txt", fixture("todos-los-tipos.gift"));
        assertThat(gift).hasStatusOk();
        assertThat(TenantApi.<String>json(gift, "$.format")).isEqualTo("GIFT");
        assertThat(TenantApi.<Integer>json(gift, "$.total")).isEqualTo(9);

        var xml = preview(teacher, courseId, "exportado", fixture("no-soportados.xml"));
        assertThat(xml).hasStatusOk();
        assertThat(TenantApi.<String>json(xml, "$.format")).isEqualTo("XML");
        assertThat(TenantApi.<List<Map<String, Object>>>json(xml, "$.skipped")).containsExactly(
                Map.of("index", 1, "name", "Área calculada", "reason", "unsupportedType:calculated"),
                Map.of("index", 2, "name", "Cloze", "reason", "unsupportedType:multianswer"));
    }

    // ------------------------------------------------------------------ confirmar

    @Test
    void confirmingCreatesTheQuestionsCategoriesAndImages() {
        String existing = category(courseId, "Unidad 2");
        String token = previewToken(teacher, courseId, "banco.xml", fixture("todos-los-tipos.xml"));

        var r = confirm(teacher, courseId, token, null);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Integer>json(r, "$.imported")).isEqualTo(10);
        assertThat(TenantApi.<Integer>json(r, "$.categoriesCreated")).isEqualTo(1);   // «Unidad 2» ya existía

        assertThat(count("SELECT count(*) FROM quiz_question WHERE origin = 'IMPORT'")).isEqualTo(10);
        assertThat(count("SELECT count(*) FROM quiz_question WHERE origin <> 'IMPORT'")).isZero();
        assertThat(count("SELECT count(*) FROM quiz_question q JOIN quiz_question_category c ON c.id = q.category_id"
                + " WHERE c.name = 'Unidad 1 / Fracciones'")).isEqualTo(9);
        assertThat(count("SELECT count(*) FROM quiz_question WHERE category_id = '" + existing + "'")).isEqualTo(1);

        var categories = api.get(teacher, bank() + "/categories");
        assertThat(TenantApi.<List<String>>json(categories, "$[*].name")).containsExactlyInAnyOrder("General", "Unidad 2", "Unidad 1 / Fracciones");

        String half = TenantApi.<List<String>>json(api.get(teacher, bank() + "/questions?q=Mitad"), "$.items[*].id").getFirst();
        var q = api.get(teacher, bank() + "/questions/" + half);
        assertThat(TenantApi.<String>json(q, "$.origin")).isEqualTo("IMPORT");
        assertThat(TenantApi.<String>json(q, "$.textMd")).isEqualTo("¿Cuánto es **la mitad** de 8?");
        assertThat(TenantApi.<List<String>>json(q, "$.images[*].url")).hasSize(1).allMatch(u -> u != null && !u.isBlank());
        assertThat(count("SELECT count(*) FROM asset WHERE purpose = 'QUIZ_IMAGE' AND status = 'READY'"
                + " AND owner_user_id = '" + teacherId + "'")).isEqualTo(1);

        assertThat(confirm(teacher, courseId, token, null)).as("el token se consume").hasStatus(404);
    }

    @Test
    void questionsWithoutCategoryGoToTheTargetOrToGeneral() {
        byte[] gift = "::A::Uno {T}\n\n::B::Dos {F}\n".getBytes(StandardCharsets.UTF_8);
        String target = category(courseId, "Destino");
        var r = confirm(teacher, courseId, previewToken(teacher, courseId, "a.gift", gift), target);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Integer>json(r, "$.categoriesCreated")).isZero();
        assertThat(count("SELECT count(*) FROM quiz_question WHERE category_id = '" + target + "'")).isEqualTo(2);

        assertThat(confirm(teacher, courseId, previewToken(teacher, courseId, "a.gift", gift), null)).hasStatusOk();
        assertThat(count("SELECT count(*) FROM quiz_question q JOIN quiz_question_category c ON c.id = q.category_id"
                + " WHERE c.name = 'General'")).isEqualTo(2);

        String other = course("CUE2", "Otro");
        enrol(other, teacherId, "teacher");
        String foreign = category(other, "Ajena");
        var bad = confirm(teacher, courseId, previewToken(teacher, courseId, "a.gift", gift), foreign);
        assertThat(bad).hasStatus(422);
        assertThat(TenantApi.<List<Map<String, String>>>json(bad, "$.errors")).contains(Map.of("field", "targetCategoryId", "reason", "invalid"));
    }

    // ------------------------------------------------------------------ token

    @Test
    void aTokenOfAnotherPersonOrCourseIsNotFound() {
        String token = previewToken(teacher, courseId, "a.gift", "::A::Uno {T}".getBytes(StandardCharsets.UTF_8));
        assertThat(confirm(admin, courseId, token, null)).hasStatus(404);
        String other = course("CUE3", "Otro");
        enrol(other, teacherId, "teacher");
        assertThat(confirm(teacher, other, token, null)).hasStatus(404);
        assertThat(confirm(teacher, courseId, "no-es-un-token", null)).hasStatus(404);
        assertThat(confirm(teacher, courseId, java.util.UUID.randomUUID().toString(), null)).hasStatus(404);
        assertThat(count("SELECT count(*) FROM quiz_question")).isZero();
        assertThat(confirm(teacher, courseId, token, null)).as("sigue siendo de quien lo pidió").hasStatusOk();
    }

    @Test
    void anExpiredTokenIsAConflict() {
        String token = previewToken(teacher, courseId, "a.gift", "::A::Uno {T}".getBytes(StandardCharsets.UTF_8));
        tenantSql(j -> j.update("UPDATE quiz_import SET expires_at = now() - interval '1 second'"));
        var r = confirm(teacher, courseId, token, null);
        assertThat(r).hasStatus(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("CONFLICT");
        assertThat(TenantApi.<String>json(r, "$.reason")).isEqualTo("expired");
        assertThat(count("SELECT count(*) FROM quiz_question")).isZero();
    }

    // ------------------------------------------------------------------ límites, permisos y cuota

    @Test
    void tooManyQuestionsOrTooLargeFilesAreRejected() {
        StringBuilder many = new StringBuilder();
        for (int i = 0; i <= 2000; i++) many.append("Texto ").append(i).append("\n\n");
        fileInvalid(preview(teacher, courseId, "muchas.gift", many.toString().getBytes(StandardCharsets.UTF_8)), "too-many-questions");

        byte[] large = new byte[10 * 1024 * 1024 + 1];
        java.util.Arrays.fill(large, (byte) 'a');
        fileInvalid(preview(teacher, courseId, "grande.gift", large), "upload-too-large");

        fileInvalid(preview(teacher, courseId, "roto.xml", "<quiz><question>".getBytes(StandardCharsets.UTF_8)), "invalid-xml");
        assertThat(count("SELECT count(*) FROM quiz_import")).isZero();
    }

    @Test
    void aMultipartAboveTheSpringLimitIsTheSame422() throws Exception {
        // MockMvc no pasa por el resolutor multipart: se prueba el manejador que recibe su excepción.
        var r = problems.handleException(new MaxUploadSizeExceededException(10L * 1024 * 1024),
                new ServletWebRequest(new MockHttpServletRequest()));
        assertThat(r).isNotNull();
        assertThat(r.getStatusCode().value()).isEqualTo(422);
        ProblemDetail pd = (ProblemDetail) r.getBody();
        assertThat(pd).isNotNull();
        assertThat(pd.getProperties()).containsEntry("code", "IMPORT_FILE_INVALID").containsEntry("reason", "upload-too-large");
        assertThat(pd.getDetail()).contains("10 MB");
    }

    @Test
    void onlyEditorsOfAWritableCourseImport() {
        byte[] gift = "::A::Uno {T}".getBytes(StandardCharsets.UTF_8);
        assertThat(preview(student, courseId, "a.gift", gift)).hasStatus(403);
        assertThat(preview(outsider, courseId, "a.gift", gift)).hasStatus(403);
        String token = previewToken(teacher, courseId, "a.gift", gift);
        assertThat(confirm(student, courseId, token, null)).hasStatus(403);

        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
        assertThat(preview(teacher, courseId, "a.gift", gift)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
        assertThat(confirm(teacher, courseId, token, null)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
    }

    @Test
    void aQuotaFailureLeavesNoQuestionsNorImages() {
        String token = previewToken(teacher, courseId, "banco.xml", fixture("todos-los-tipos.xml"));
        tenantSql(j -> j.update("""
                INSERT INTO tenant_quota(tenant_id, file_bytes_limit, max_file_bytes) VALUES (?, 10, NULL)
                ON CONFLICT (tenant_id) DO UPDATE SET file_bytes_limit = EXCLUDED.file_bytes_limit""", t.tenantId()));
        var r = confirm(teacher, courseId, token, null);
        assertThat(r).hasStatus(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("QUOTA_EXCEEDED");
        assertThat(count("SELECT count(*) FROM quiz_question")).isZero();
        assertThat(count("SELECT count(*) FROM asset WHERE purpose = 'QUIZ_IMAGE'")).isZero();
    }
}
