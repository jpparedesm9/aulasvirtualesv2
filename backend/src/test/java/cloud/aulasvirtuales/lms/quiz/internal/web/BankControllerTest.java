package cloud.aulasvirtuales.lms.quiz.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Banco de preguntas por curso: categorías, preguntas de los nueve tipos, versiones, archivo, imágenes, copia y permisos. */
class BankControllerTest extends QuizFlowSupport {

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    /** Un {@code data} válido de cada tipo (los límites de la Tarea 4). */
    private static final Map<String, String> DATA = new LinkedHashMap<>();
    static {
        DATA.put("SINGLE_CHOICE", """
                {"type":"choice","shuffle":true,"options":[{"id":"a","text":"Cuatro","fraction":1,"feedbackMd":"**Bien**"},
                 {"id":"b","text":"Cinco","fraction":0}]}""");
        DATA.put("MULTI_CHOICE", """
                {"type":"choice","shuffle":false,"options":[{"id":"a","text":"Dos","fraction":0.5},{"id":"b","text":"Tres","fraction":0.5},
                 {"id":"c","text":"Cuatro","fraction":-1}]}""");
        DATA.put("TRUE_FALSE", """
                {"type":"trueFalse","correct":true,"feedbackTrueMd":"sí","feedbackFalseMd":"no"}""");
        DATA.put("SHORT_ANSWER", """
                {"type":"shortAnswer","answers":[{"text":"Quito","fraction":1},{"text":"quit*","fraction":0.3333333}],
                 "caseSensitive":false,"ignoreAccents":true}""");
        DATA.put("NUMERICAL", """
                {"type":"numerical","answers":[{"value":3.14,"tolerance":0.01,"fraction":1,"feedbackMd":"π"}]}""");
        DATA.put("MATCHING", """
                {"type":"matching","pairs":[{"id":"p1","prompt":"Ecuador","answer":"Quito"},{"id":"p2","prompt":"Perú","answer":"Lima"}],
                 "distractors":["Bogotá"]}""");
        DATA.put("ORDERING", """
                {"type":"ordering","items":[{"id":"i1","text":"uno"},{"id":"i2","text":"dos"},{"id":"i3","text":"tres"}]}""");
        DATA.put("ESSAY", """
                {"type":"essay","minWords":10,"maxWords":500,"graderInfoMd":"rúbrica"}""");
        DATA.put("DESCRIPTION", """
                {"type":"description"}""");
    }

    // ------------------------------------------------------------------ ayudas

    private static String body(Map<String, ?> m) {
        return JSON.writeValueAsString(m);
    }

    /** Cuerpo de una pregunta del tipo dado con su {@code data} de ejemplo. */
    private static Map<String, Object> question(String type, String name) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("name", name);
        m.put("textMd", "Enunciado de *" + name + "*");
        m.put("defaultPoints", "DESCRIPTION".equals(type) ? 0 : 2.5);
        m.put("generalFeedbackMd", "Retro de " + name);
        m.put("data", JSON.readTree(DATA.get(type)));
        m.put("images", List.of());
        return m;
    }

    private MvcTestResult create(String token, String course, Map<String, Object> q) {
        return api.post(token, bank(course) + "/questions", body(q));
    }

    /** Crea la pregunta con la docente en este curso y devuelve su id. */
    private String created(Map<String, Object> q) { return created(courseId, q); }

    private String created(String course, Map<String, Object> q) {
        var r = create(teacher, course, q);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String questionUri(String id) { return bank() + "/questions/" + id; }

    private static JsonNode tree(MvcTestResult r) { return JSON.readTree(TenantApi.body(r)); }

    private static QuestionData data(JsonNode node) { return JSON.treeToValue(node, QuestionData.class); }

    private static void validation(MvcTestResult r, String field, String reason) {
        assertThat(r).hasStatus(422);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("VALIDATION");
        List<Map<String, String>> errors = TenantApi.json(r, "$.errors");
        assertThat(errors).as(TenantApi.body(r)).contains(Map.of("field", field, "reason", reason));
    }

    private static void readOnly(MvcTestResult r) {
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
    }

    private List<String> listedIds(String query) {
        return TenantApi.json(api.get(teacher, bank() + "/questions" + query), "$.items[*].id");
    }

    private String category(String course, String name) {
        var r = api.post(teacher, bank(course) + "/categories", "{\"name\":\"" + name + "\"}");
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    private String general(String course) {
        List<String> ids = TenantApi.json(api.get(teacher, bank(course) + "/categories"), "$[?(@.name == 'General')].id");
        assertThat(ids).hasSize(1);
        return ids.getFirst();
    }

    private String key(String assetId) { return "t/" + t.tenantId() + "/prv/" + java.time.Year.now() + "/" + assetId; }

    /** Ticket + PUT en memoria + complete por los endpoints del banco; devuelve el id del asset READY. */
    private String uploadImage(String course, byte[] bytes) {
        var r = api.post(teacher, bank(course) + "/images",
                "{\"filename\":\"figura.png\",\"contentType\":\"image/png\",\"sizeBytes\":%d}".formatted(bytes.length));
        assertThat(r).hasStatus(201);
        String assetId = TenantApi.json(r, "$.assetId");
        storage.put(key(assetId), "image/png", bytes);
        assertThat(api.post(teacher, bank(course) + "/images/" + assetId + "/complete", "{}")).hasStatusOk();
        return assetId;
    }

    private int assetRows(String assetId) {
        int[] n = new int[1];
        tenantSql(j -> n[0] = j.queryForObject("SELECT count(*) FROM asset WHERE id = ?::uuid", Integer.class, assetId));
        return n[0];
    }

    private void closePeriod() {
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
    }

    private void setFileQuota(long limit) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            jdbc.update("""
                    INSERT INTO tenant_quota(tenant_id, file_bytes_limit, max_file_bytes) VALUES (?, ?, NULL)
                    ON CONFLICT (tenant_id) DO UPDATE SET file_bytes_limit = EXCLUDED.file_bytes_limit""", t.tenantId(), limit);
        });
    }

    // ------------------------------------------------------------------ categorías

    @Test
    void generalIsCreatedOnFirstAccess() {
        var first = api.get(teacher, bank() + "/categories");
        assertThat(first).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(first, "$[*].name")).containsExactly("General");
        assertThat(TenantApi.<List<Integer>>json(first, "$[*].questionCount")).containsExactly(0);
        assertThat(TenantApi.<List<String>>json(api.get(teacher, bank() + "/categories"), "$[*].name")).containsExactly("General");
    }

    @Test
    void categoriesAreCreatedRenamedAndCountActiveQuestions() {
        String unit = category(courseId, "Unidad 1");
        validation(api.post(teacher, bank() + "/categories", "{\"name\":\"Unidad 1\"}"), "name", "taken");
        validation(api.post(teacher, bank() + "/categories", "{\"name\":\"  \"}"), "name", "length");
        validation(api.post(teacher, bank() + "/categories", body(Map.of("name", "x".repeat(101)))), "name", "length");

        Map<String, Object> q = question("TRUE_FALSE", "VF");
        q.put("categoryId", unit);
        created(q);
        created(question("ESSAY", "Ensayo"));   // sin categoría ⇒ General

        var list = api.get(teacher, bank() + "/categories");
        assertThat(TenantApi.<List<String>>json(list, "$[*].name")).containsExactly("General", "Unidad 1");
        assertThat(TenantApi.<List<Integer>>json(list, "$[*].questionCount")).containsExactly(1, 1);

        var renamed = api.patch(teacher, bank() + "/categories/" + unit, "{\"name\":\"Fracciones\"}");
        assertThat(renamed).hasStatusOk();
        assertThat(TenantApi.<String>json(renamed, "$.name")).isEqualTo("Fracciones");
        validation(api.patch(teacher, bank() + "/categories/" + unit, "{\"name\":\"General\"}"), "name", "taken");
        assertThat(api.patch(teacher, bank() + "/categories/" + UUID.randomUUID(), "{\"name\":\"X\"}")).hasStatus(404);
    }

    @Test
    void deleteCategoryWithQuestionsIsRefused() {
        String unit = category(courseId, "Unidad 1");
        Map<String, Object> q = question("TRUE_FALSE", "VF");
        q.put("categoryId", unit);
        String id = created(q);

        validation(api.delete(teacher, bank() + "/categories/" + unit), "category", "notEmpty");

        // Archivada pero en uso por un cuestionario: tampoco se puede borrar la categoría.
        UUID quiz = quizItem(courseId, "Parcial");
        slot(quiz, id, 0);
        assertThat(api.delete(teacher, questionUri(id))).hasStatusOk();
        validation(api.delete(teacher, bank() + "/categories/" + unit), "category", "notEmpty");

        String empty = category(courseId, "Vacía");
        assertThat(api.delete(teacher, bank() + "/categories/" + empty)).hasStatus(204);
        assertThat(TenantApi.<List<String>>json(api.get(teacher, bank() + "/categories"), "$[*].name")).doesNotContain("Vacía");
    }

    @Test
    void aCategoryWithOnlyUnusedArchivedQuestionsCanBeDeleted() {
        String unit = category(courseId, "Unidad 1");
        Map<String, Object> q = question("TRUE_FALSE", "VF");
        q.put("categoryId", unit);
        String id = created(q);
        tenantSql(j -> j.update("UPDATE quiz_question SET archived_at = now() WHERE id = ?::uuid", id));
        assertThat(api.delete(teacher, bank() + "/categories/" + unit)).hasStatus(204);
        assertThat(api.get(teacher, questionUri(id))).hasStatus(404);
    }

    // ------------------------------------------------------------------ preguntas

    @Test
    void crudOfEveryTypeRoundTripsTheData() {
        for (String type : DATA.keySet()) {
            Map<String, Object> q = question(type, "P " + type);
            var r = create(teacher, courseId, q);
            assertThat(r).as(type + ": " + TenantApi.body(r)).hasStatus(201);
            String id = TenantApi.json(r, "$.id");

            var got = api.get(teacher, questionUri(id));
            assertThat(got).hasStatusOk();
            JsonNode node = tree(got);
            assertThat(node.get("type").asString()).isEqualTo(type);
            assertThat(node.get("name").asString()).isEqualTo("P " + type);
            assertThat(node.get("textMd").asString()).isEqualTo("Enunciado de *P " + type + "*");
            assertThat(node.get("generalFeedbackMd").asString()).isEqualTo("Retro de P " + type);
            assertThat(node.get("defaultPoints").decimalValue()).isEqualByComparingTo("DESCRIPTION".equals(type) ? "0" : "2.5");
            assertThat(node.get("version").asInt()).isEqualTo(1);
            assertThat(node.get("origin").asString()).isEqualTo("MANUAL");
            assertThat(node.get("categoryId").asString()).isEqualTo(general(courseId));
            assertThat(node.get("usedInQuizzesWithAttempts").isEmpty()).isTrue();
            assertThat(data(node.get("data"))).as(type).isEqualTo(data(JSON.readTree(DATA.get(type))));

            assertThat(listedIds("")).contains(id);
            var deleted = api.delete(teacher, questionUri(id));
            assertThat(deleted).hasStatusOk();
            assertThat(TenantApi.<Boolean>json(deleted, "$.archived")).isFalse();
            assertThat(api.get(teacher, questionUri(id))).hasStatus(404);
        }
    }

    @Test
    void invalidQuestionsAreRefusedWithTheirFields() {
        Map<String, Object> blank = question("ESSAY", " ");
        blank.put("textMd", "");
        var r = create(teacher, courseId, blank);
        validation(r, "name", "length");
        validation(r, "textMd", "length");

        Map<String, Object> longFeedback = question("ESSAY", "E");
        longFeedback.put("generalFeedbackMd", "x".repeat(5001));
        validation(create(teacher, courseId, longFeedback), "generalFeedbackMd", "length");

        Map<String, Object> mismatch = question("SINGLE_CHOICE", "S");
        mismatch.put("data", JSON.readTree(DATA.get("TRUE_FALSE")));
        validation(create(teacher, courseId, mismatch), "data", "invalid");

        Map<String, Object> unknown = question("SINGLE_CHOICE", "S");
        unknown.put("data", JSON.readTree("{\"type\":\"nada\"}"));
        validation(create(teacher, courseId, unknown), "data", "invalid");

        Map<String, Object> noCredit = question("SINGLE_CHOICE", "S");
        noCredit.put("data", JSON.readTree("{\"type\":\"choice\",\"shuffle\":false,\"options\":[{\"id\":\"a\",\"text\":\"A\",\"fraction\":0.5},{\"id\":\"b\",\"text\":\"B\",\"fraction\":0}]}"));
        validation(create(teacher, courseId, noCredit), "data.options", "needs-full-credit");

        Map<String, Object> badType = question("ESSAY", "E");
        badType.put("type", "CLOZE");
        validation(create(teacher, courseId, badType), "type", "invalid");

        for (Object points : new Object[] {0, -1, 100.01, "2.555"}) {
            Map<String, Object> q = question("ESSAY", "E");
            q.put("defaultPoints", points);
            validation(create(teacher, courseId, q), "defaultPoints", "range");
        }
        Map<String, Object> describedWithPoints = question("DESCRIPTION", "D");
        describedWithPoints.put("defaultPoints", 1);
        validation(create(teacher, courseId, describedWithPoints), "defaultPoints", "range");

        Map<String, Object> tooManyImages = question("ESSAY", "E");
        List<String> six = new ArrayList<>();
        for (int i = 0; i < 6; i++) six.add(UUID.randomUUID().toString());
        tooManyImages.put("images", six);
        validation(create(teacher, courseId, tooManyImages), "images", "size");

        Map<String, Object> foreignCategory = question("ESSAY", "E");
        foreignCategory.put("categoryId", UUID.randomUUID().toString());
        validation(create(teacher, courseId, foreignCategory), "categoryId", "invalid");

        assertThat(listedIds("")).isEmpty();
    }

    @Test
    void defaultPointsDefaultToOneOrZeroForDescriptions() {
        Map<String, Object> essay = question("ESSAY", "E");
        essay.remove("defaultPoints");
        Map<String, Object> description = question("DESCRIPTION", "D");
        description.remove("defaultPoints");
        assertThat(tree(api.get(teacher, questionUri(created(essay)))).get("defaultPoints").decimalValue()).isEqualByComparingTo("1");
        assertThat(tree(api.get(teacher, questionUri(created(description)))).get("defaultPoints").decimalValue()).isEqualByComparingTo("0");
    }

    @Test
    void editingBumpsVersion() {
        String id = created(question("SINGLE_CHOICE", "Suma"));
        Map<String, Object> edit = question("SINGLE_CHOICE", "Suma editada");
        edit.put("defaultPoints", 4);
        var r = api.put(teacher, questionUri(id), body(edit));
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Integer>json(r, "$.version")).isEqualTo(2);
        assertThat(TenantApi.<String>json(r, "$.name")).isEqualTo("Suma editada");
        assertThat(TenantApi.<Integer>json(api.put(teacher, questionUri(id), body(edit)), "$.version")).isEqualTo(3);
        var got = tree(api.get(teacher, questionUri(id)));
        assertThat(got.get("version").asInt()).isEqualTo(3);
        assertThat(got.get("defaultPoints").decimalValue()).isEqualByComparingTo("4");

        Map<String, Object> otherType = question("TRUE_FALSE", "VF");
        validation(api.put(teacher, questionUri(id), body(otherType)), "type", "immutable");
        assertThat(api.put(teacher, questionUri(UUID.randomUUID().toString()), body(edit))).hasStatus(404);
    }

    @Test
    void saveAsNewKeepsTheOriginal() {
        String unit = category(courseId, "Unidad 1");
        Map<String, Object> original = question("SINGLE_CHOICE", "Original");
        original.put("categoryId", unit);
        String id = created(original);
        Map<String, Object> edit = question("SINGLE_CHOICE", "Copia editada");
        edit.put("categoryId", unit);
        var r = api.put(teacher, questionUri(id) + "?asNew=true", body(edit));
        assertThat(r).hasStatus(201);
        String newId = TenantApi.json(r, "$.id");
        assertThat(newId).isNotEqualTo(id);
        assertThat(TenantApi.<Integer>json(r, "$.version")).isEqualTo(1);
        assertThat(TenantApi.<String>json(r, "$.categoryId")).isEqualTo(unit);

        var old = tree(api.get(teacher, questionUri(id)));
        assertThat(old.get("name").asString()).isEqualTo("Original");
        assertThat(old.get("version").asInt()).isEqualTo(1);
        assertThat(listedIds("")).containsExactlyInAnyOrder(id, newId);
    }

    @Test
    void deletingAUsedQuestionArchivesIt() {
        String id = created(question("ESSAY", "Usada"));
        UUID quiz = quizItem(courseId, "Parcial");
        slot(quiz, id, 0);
        var r = api.delete(teacher, questionUri(id));
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.archived")).isTrue();
        Object[] archivedAt = new Object[1];
        tenantSql(j -> archivedAt[0] = j.queryForObject("SELECT archived_at FROM quiz_question WHERE id = ?::uuid", Object.class, id));
        assertThat(archivedAt[0]).isNotNull();
        // Sigue legible para los cuestionarios que la usan, pero ya no se edita.
        var got = tree(api.get(teacher, questionUri(id)));
        assertThat(got.get("archivedAt").isNull()).isFalse();
        assertThat(api.put(teacher, questionUri(id), body(question("ESSAY", "x")))).hasStatus(404);
    }

    @Test
    void archivedQuestionsAreNotListed() {
        String used = created(question("ESSAY", "Usada"));
        String kept = created(question("ESSAY", "Libre"));
        slot(quizItem(courseId, "Parcial"), used, 0);
        assertThat(api.delete(teacher, questionUri(used))).hasStatusOk();
        assertThat(listedIds("")).containsExactly(kept);
        assertThat(TenantApi.<List<Integer>>json(api.get(teacher, bank() + "/categories"), "$[*].questionCount")).containsExactly(1);
    }

    @Test
    void usedInQuizzesWithAttemptsListsOnlyQuizzesWithRealAttempts() {
        String id = created(question("ESSAY", "Pregunta"));
        UUID withAttempt = quizItem(courseId, "Con intentos");
        slot(withAttempt, id, 0);
        attempt(withAttempt, courseId, 1, false);
        UUID previewOnly = quizItem(courseId, "Solo vista previa");
        slot(previewOnly, id, 0);
        attempt(previewOnly, courseId, 1, true);
        slot(quizItem(courseId, "Sin intentos"), id, 0);

        var got = api.get(teacher, questionUri(id));
        assertThat(TenantApi.<List<String>>json(got, "$.usedInQuizzesWithAttempts[*].itemId")).containsExactly(withAttempt.toString());
        assertThat(TenantApi.<List<String>>json(got, "$.usedInQuizzesWithAttempts[*].title")).containsExactly("Con intentos");
    }

    @Test
    void listingFiltersAndPagesByFifty() {
        String unit = category(courseId, "Unidad 1");
        for (int i = 0; i < 55; i++) created(question("ESSAY", "Ensayo %02d".formatted(i)));
        Map<String, Object> tf = question("TRUE_FALSE", "Capital verdadera");
        tf.put("categoryId", unit);
        String tfId = created(tf);

        var page1 = api.get(teacher, bank() + "/questions");
        List<String> first = TenantApi.json(page1, "$.items[*].id");
        assertThat(first).hasSize(50);
        String cursor = TenantApi.json(page1, "$.nextCursor");
        assertThat(cursor).isNotBlank();
        var page2 = api.get(teacher, bank() + "/questions?cursor=" + cursor);
        List<String> second = TenantApi.json(page2, "$.items[*].id");
        assertThat(second).hasSize(6).doesNotContainAnyElementsOf(first);
        assertThat(TenantApi.<Object>json(page2, "$.nextCursor")).isNull();
        assertThat(TenantApi.<List<String>>json(page1, "$.items[*].name")).startsWith("Capital verdadera", "Ensayo 00");

        assertThat(listedIds("?type=TRUE_FALSE")).containsExactly(tfId);
        assertThat(listedIds("?category=" + unit)).containsExactly(tfId);
        assertThat(listedIds("?q=capital")).containsExactly(tfId);
        assertThat(listedIds("?q=Ensayo 0")).hasSize(10);
        assertThat(api.get(teacher, bank() + "/questions?type=NADA")).hasStatus(422);
        assertThat(api.get(teacher, bank() + "/questions?cursor=basura")).hasStatus(422);
    }

    // ------------------------------------------------------------------ imágenes

    @Test
    void imagesAreUploadedAttachedAndCleanedUp() {
        byte[] png = "png de la figura".getBytes(StandardCharsets.UTF_8);
        String image = uploadImage(courseId, png);
        Map<String, Object> q = question("ESSAY", "Con figura");
        q.put("images", List.of(image));
        String id = created(q);
        var got = api.get(teacher, questionUri(id));
        assertThat(TenantApi.<List<String>>json(got, "$.images[*].assetId")).containsExactly(image);
        assertThat(TenantApi.<List<String>>json(got, "$.images[*].url")).allMatch(u -> u.startsWith("memory://get/"));

        // Un asset que no es imagen de pregunta, o que subió otra persona, no se adjunta.
        validation(create(teacher, courseId, withImages("Ajena", UUID.randomUUID().toString())), "images[0]", "invalid");
        validation(create(teacher, courseId, withImages("Repetida", image, image)), "images", "duplicate");

        // Quitarla de la pregunta borra el asset que ya nadie usa.
        Map<String, Object> edit = question("ESSAY", "Sin figura");
        assertThat(api.put(teacher, questionUri(id), body(edit))).hasStatusOk();
        assertThat(assetRows(image)).isZero();

        assertThat(api.post(student, bank() + "/images", "{\"filename\":\"a.png\",\"contentType\":\"image/png\",\"sizeBytes\":3}")).hasStatus(403);
        assertThat(api.post(teacher, bank() + "/images", "{\"filename\":\"a.svg\",\"contentType\":\"image/svg+xml\",\"sizeBytes\":3}"))
                .hasStatus(422);
    }

    private static Map<String, Object> withImages(String name, String... ids) {
        Map<String, Object> q = question("ESSAY", name);
        q.put("images", List.of(ids));
        return q;
    }

    @Test
    void quizImagesCountInTheFileQuota() {
        byte[] png = "0123456789".getBytes(StandardCharsets.UTF_8);
        uploadImage(courseId, png);
        assertThat(TenantApi.<Integer>json(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota"), "$.fileBytesUsed"))
                .isEqualTo(10);

        setFileQuota(1_000L);
        String ticket = "{\"filename\":\"a.png\",\"contentType\":\"image/png\",\"sizeBytes\":600}";
        assertThat(api.post(teacher, bank() + "/images", ticket)).hasStatus(201);   // PENDING: nunca se completa
        var r = api.post(teacher, bank() + "/images", ticket);
        assertThat(r).hasStatus(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("QUOTA_EXCEEDED");
        assertThat(TenantApi.<Integer>json(r, "$.availableBytes")).isEqualTo(390);
        // La imagen pendiente también resta a la cuota del material (una sola cuota de archivos).
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/material/uploads",
                "{\"filename\":\"a.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":600}")).hasStatus(409);
    }

    // ------------------------------------------------------------------ copia

    @Test
    void copySourcesAreTheOtherCoursesTheCallerEdits() {
        String mine = course("OTRO", "Otro curso");
        enrol(mine, teacherId, "teacher");
        String foreign = course("AJENO", "Curso ajeno");
        List<String> ids = TenantApi.json(api.get(teacher, bank() + "/copy-sources"), "$[*].id");
        assertThat(ids).contains(mine).doesNotContain(courseId, foreign);
        assertThat(api.get(student, bank() + "/copy-sources")).hasStatus(403);
    }

    @Test
    void copyFromAnotherCourseRequiresCourseUpdateThere() {
        String foreign = course("AJENO", "Curso ajeno");
        String foreignQuestion = created(foreign, adminQuestion(), admin);
        var r = api.post(teacher, bank() + "/copy", body(Map.of("fromCourseId", foreign, "questionIds", List.of(foreignQuestion))));
        assertThat(r).hasStatus(403);
        assertThat(listedIds("")).isEmpty();
        assertThat(api.post(teacher, bank() + "/copy", body(Map.of("fromCourseId", UUID.randomUUID().toString(),
                "questionIds", List.of(foreignQuestion))))).hasStatus(404);
    }

    /** Pregunta creada por la administración (tiene {@code course:update} en toda la institución). */
    private Map<String, Object> adminQuestion() { return question("ESSAY", "De la administración"); }

    private String created(String course, Map<String, Object> q, String token) {
        var r = create(token, course, q);
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.id");
    }

    @Test
    void copyDuplicatesImages() {
        String source = course("OTRO", "Otro curso");
        enrol(source, teacherId, "teacher");
        byte[] png = "figura original".getBytes(StandardCharsets.UTF_8);
        String image = uploadImage(source, png);
        Map<String, Object> withFigure = question("SINGLE_CHOICE", "Con figura");
        withFigure.put("images", List.of(image));
        String sourceQuestion = created(source, withFigure);
        String unit = category(source, "Unidad");
        Map<String, Object> inUnit = question("ORDERING", "En la unidad");
        inUnit.put("categoryId", unit);
        created(source, inUnit);
        String target = category(courseId, "Copiadas");

        var r = api.post(teacher, bank() + "/copy", body(Map.of("fromCourseId", source, "questionIds", List.of(sourceQuestion),
                "categoryIds", List.of(unit), "targetCategoryId", target)));
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Integer>json(r, "$.copied")).isEqualTo(2);

        List<String> copies = listedIds("?category=" + target);
        assertThat(copies).hasSize(2);
        String copyId = TenantApi.<List<String>>json(api.get(teacher, bank() + "/questions?q=figura"), "$.items[*].id").getFirst();
        JsonNode copy = tree(api.get(teacher, questionUri(copyId)));
        assertThat(copy.get("origin").asString()).isEqualTo("COPY");
        assertThat(copy.get("version").asInt()).isEqualTo(1);
        assertThat(copy.get("categoryId").asString()).isEqualTo(target);
        assertThat(data(copy.get("data"))).isEqualTo(data(JSON.readTree(DATA.get("SINGLE_CHOICE"))));
        String copiedImage = copy.get("images").get(0).get("assetId").asString();
        assertThat(copiedImage).isNotEqualTo(image);
        assertThat(storage.bytes(key(copiedImage))).isEqualTo(png);

        // Borrar la pregunta original (y su imagen) no toca la copia.
        assertThat(api.delete(teacher, bank(source) + "/questions/" + sourceQuestion)).hasStatusOk();
        assertThat(assetRows(image)).isZero();
        assertThat(assetRows(copiedImage)).isEqualTo(1);

        validation(api.post(teacher, bank() + "/copy", body(Map.of("fromCourseId", source))), "questionIds", "required");
        validation(api.post(teacher, bank() + "/copy", body(Map.of("fromCourseId", source, "questionIds", List.of(UUID.randomUUID().toString())))),
                "questionIds", "invalid");
        validation(api.post(teacher, bank() + "/copy", body(Map.of("fromCourseId", courseId, "questionIds", List.of(copyId)))),
                "fromCourseId", "sameCourse");
    }

    // ------------------------------------------------------------------ permisos, solo lectura y aislamiento

    @Test
    void studentGets403() {
        String id = created(question("ESSAY", "E"));
        assertThat(api.get(student, bank() + "/categories")).hasStatus(403);
        assertThat(api.post(student, bank() + "/categories", "{\"name\":\"X\"}")).hasStatus(403);
        assertThat(api.get(student, bank() + "/questions")).hasStatus(403);
        assertThat(api.get(student, questionUri(id))).hasStatus(403);
        assertThat(create(student, courseId, question("ESSAY", "E"))).hasStatus(403);
        assertThat(api.put(student, questionUri(id), body(question("ESSAY", "E")))).hasStatus(403);
        assertThat(api.delete(student, questionUri(id))).hasStatus(403);
        assertThat(api.get(outsider, bank() + "/categories")).hasStatus(403);
        assertThat(api.get(teacher, bank(UUID.randomUUID().toString()) + "/categories")).hasStatus(404);
    }

    @Test
    void readOnlyCourseGets409() {
        String id = created(question("ESSAY", "E"));
        String unit = category(courseId, "Unidad");
        String source = course("OTRO", "Otro curso");
        enrol(source, teacherId, "teacher");
        String sourceQuestion = created(source, question("ESSAY", "Fuente"));
        closePeriod();

        readOnly(create(teacher, courseId, question("ESSAY", "Nueva")));
        readOnly(api.put(teacher, questionUri(id), body(question("ESSAY", "Cambio"))));
        readOnly(api.put(teacher, questionUri(id) + "?asNew=true", body(question("ESSAY", "Cambio"))));
        readOnly(api.delete(teacher, questionUri(id)));
        readOnly(api.post(teacher, bank() + "/categories", "{\"name\":\"Otra\"}"));
        readOnly(api.patch(teacher, bank() + "/categories/" + unit, "{\"name\":\"Otra\"}"));
        readOnly(api.delete(teacher, bank() + "/categories/" + unit));
        readOnly(api.post(teacher, bank() + "/images", "{\"filename\":\"a.png\",\"contentType\":\"image/png\",\"sizeBytes\":3}"));
        readOnly(api.post(teacher, bank() + "/copy", body(Map.of("fromCourseId", source, "questionIds", List.of(sourceQuestion)))));

        // Las lecturas siguen.
        assertThat(api.get(teacher, bank() + "/categories")).hasStatusOk();
        assertThat(listedIds("")).containsExactly(id);
        assertThat(api.get(teacher, questionUri(id))).hasStatusOk();
    }

    @Test
    void otherTenantIsInvisible() {
        String mine = created(question("ESSAY", "Mía"));
        TestFixtures.ProvisionedTenant other = fixtures.provision("otroquiz");
        var otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        String otherCourse = TenantApi.json(otherApi.post(otherAdmin, "/api/tenant/courses", "{\"shortName\":\"X1\",\"fullName\":\"X\"}"), "$.id");
        var r = otherApi.post(otherAdmin, bank(otherCourse) + "/questions", body(question("ESSAY", "Ajena")));
        assertThat(r).hasStatus(201);
        String theirs = TenantApi.json(r, "$.id");

        assertThat(api.get(teacher, questionUri(theirs))).hasStatus(404);
        assertThat(api.delete(teacher, questionUri(theirs))).hasStatus(404);
        assertThat(api.get(admin, bank(otherCourse) + "/categories")).hasStatus(404);
        assertThat(listedIds("")).containsExactly(mine);
        assertThat(otherApi.get(otherAdmin, bank(otherCourse) + "/questions/" + mine)).hasStatus(404);
        assertThat(api.post(admin, bank() + "/copy", body(Map.of("fromCourseId", otherCourse, "questionIds", List.of(theirs))))).hasStatus(404);
    }
}
