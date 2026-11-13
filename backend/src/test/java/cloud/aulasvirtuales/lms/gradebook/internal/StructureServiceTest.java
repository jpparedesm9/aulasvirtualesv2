package cloud.aulasvirtuales.lms.gradebook.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.gradebook.GradingScheme;
import cloud.aulasvirtuales.lms.material.ItemDeleted;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Estructura del libro del curso por la API: árbol por defecto, colocación virtual de las tareas, métodos y porcentajes, plantilla,
 * publicación, limpieza al borrar una tarea y puertas de acceso (spec frente E §4-§7).
 */
class StructureServiceTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired javax.sql.DataSource dataSource;
    @Autowired org.springframework.context.ApplicationEventPublisher events;
    @Autowired SettingsService settingsService;
    @Autowired org.springframework.transaction.PlatformTransactionManager txManager;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin, teacher, assistant, student;
    String courseId, sectionId, studentId;

    @BeforeEach
    void seed() {
        t = fixtures.provision("gbstruct");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"LIB1\",\"fullName\":\"Libro 1\"}"), "$.id");
        String teacherId = api.createUser(admin, "profe");
        String assistantId = api.createUser(admin, "ayudante");
        studentId = api.createUser(admin, "alumna");
        enrol(teacherId, "teacher");
        enrol(assistantId, "assistant");
        enrol(studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        assistant = api.login("ayudante", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        sectionId = TenantApi.json(api.post(teacher, base() + "/sections", "{\"title\":\"Unidad 1\"}"), "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    // ---- por defecto y colocación virtual

    @Test
    void withoutATemplateTheFirstReadCreatesTheDefaultSumRoot() {
        MvcTestResult r = api.get(teacher, structure());
        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.root.kind").isEqualTo("ROOT");
        assertThat(r).bodyJson().extractingPath("$.root.method").isEqualTo("SUM");
        assertThat(r).bodyJson().extractingPath("$.root.categories").asList().isEmpty();
        assertThat(r).bodyJson().extractingPath("$.root.items").asList().isEmpty();
        assertThat(count("gradebook_category")).isEqualTo(1);
        api.get(teacher, structure());
        assertThat(count("gradebook_category")).isEqualTo(1);
    }

    /** Ruling 8 (revisado): la plantilla se aplica al crear el curso, en la misma transacción, sin que nadie abra su libro. */
    @Test
    void aCourseCreatedAfterTheTemplateGetsItWhenItIsCreated() {
        saveTemplate(true, "[" + tnode(null, "BLOCK", "Trimestre 1", "SUM", "60", null, null) + "," + tnode(null, "BLOCK", "Trimestre 2", "SUM", "40", null, null) + "]");
        String stored = TenantApi.json(api.get(admin, "/api/tenant/grading/template"), "$.nodes[0].id");
        String fresh = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"LIB2\",\"fullName\":\"Libro 2\"}"), "$.id");
        assertThat(count("gradebook_category WHERE course_id = '" + fresh + "' AND kind = 'ROOT' AND method = 'PERCENT'")).isEqualTo(1);
        assertThat(count("gradebook_category WHERE course_id = '" + fresh + "' AND kind = 'BLOCK'")).isEqualTo(2);
        assertThat(count("gradebook_category WHERE course_id = '" + fresh + "' AND template_block_id = '" + stored + "'")).isEqualTo(1);
        MvcTestResult r = api.get(admin, "/api/tenant/courses/" + fresh + "/gradebook/structure");
        assertThat(r).bodyJson().extractingPath("$.root.method").isEqualTo("PERCENT");
        assertThat(r).bodyJson().extractingPath("$.root.categories.length()").isEqualTo(2);
        assertThat(r).bodyJson().extractingPath("$.root.categories[1].weight").isEqualTo(40.0);
        assertThat(r).bodyJson().extractingPath("$.root.categories[0].templateBlockId").isEqualTo(stored);
        // cambiar la plantilla después no toca un libro que ya existe
        saveTemplate(true, "[" + tnode(null, "BLOCK", "Otro", "SUM", "100", null, null) + "]");
        assertThat(api.get(admin, "/api/tenant/courses/" + fresh + "/gradebook/structure")).bodyJson().extractingPath("$.root.categories[0].name")
                .isEqualTo("Trimestre 1");
    }

    /**
     * Ruling 8 (revisado): un curso que ya existía y nunca abrió su libro sigue con la raíz «Suma de puntos» sobre todas sus tareas (spec
     * §5) aunque la institución guarde después una plantilla; «Aplicar la plantilla» sigue disponible para él.
     */
    @Test
    void aTemplateSavedLaterLeavesAnUntouchedCourseOnTheDefaultSumAndItCanStillBeApplied() {
        String a = assignment("Ensayo", 10, null);
        saveTemplate(true, "[" + tnode(null, "BLOCK", "Trimestre 1", "SUM", "60", null, null) + "," + tnode(null, "BLOCK", "Trimestre 2", "SUM", "40", null, null) + "]");
        assertThat(count("gradebook_category WHERE course_id = '" + courseId + "'")).isZero();
        MvcTestResult r = api.get(assistant, structure());       // quien lee primero materializa la raíz por defecto, sea quien sea
        assertThat(r).bodyJson().extractingPath("$.root.method").isEqualTo("SUM");
        assertThat(r).bodyJson().extractingPath("$.root.categories").asList().isEmpty();
        assertThat(ids(r, "$.root.items[*].activityItemId")).containsExactly(a);
        assertThat(count("gradebook_category WHERE course_id = '" + courseId + "' AND kind = 'ROOT' AND method = 'SUM'")).isEqualTo(1);
        assertThat(count("gradebook_category WHERE course_id = '" + courseId + "' AND kind = 'BLOCK'")).isZero();

        MvcTestResult applied = api.post(teacher, structure() + "/template/apply", "{}");
        assertThat(applied).hasStatusOk();
        assertThat(applied).bodyJson().extractingPath("$.root.method").isEqualTo("PERCENT");
        assertThat(applied).bodyJson().extractingPath("$.root.categories.length()").isEqualTo(2);
    }

    @Test
    void activitiesAppearWithoutRowsAndTheFirstWriteCreatesTheRoot() {
        String a = assignment("Ensayo", 10, null);
        String b = assignment("Informe", 20, null);
        MvcTestResult r = api.get(teacher, structure());
        assertThat(r).bodyJson().extractingPath("$.root.items.length()").isEqualTo(2);
        assertThat(r).bodyJson().extractingPath("$.root.items[0].activityItemId").isEqualTo(a);
        assertThat(r).bodyJson().extractingPath("$.root.items[0].source").isEqualTo("ACTIVITY");
        assertThat(r).bodyJson().extractingPath("$.root.items[0].virtual").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.root.items[0].published").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.root.items[1].activityItemId").isEqualTo(b);
        assertThat(r).bodyJson().extractingPath("$.root.items[1].maxPoints").isEqualTo(20.0);
        assertThat(count("gradebook_item")).isZero();

        assertThat(api.post(teacher, structure() + "/items", manual(null, "Participación", 5))).hasStatus(201);
        assertThat(count("gradebook_category WHERE kind = 'ROOT'")).isEqualTo(1);
        assertThat(count("gradebook_item")).isEqualTo(1);        // la tarea sigue sin fila
    }

    @Test
    void anActivityIsPlacedVirtuallyInTheBlockWhoseDatesContainItsDueDate() {
        String t1 = block("Trimestre 1", "2026-01-01", "2026-03-31");
        String t2 = block("Trimestre 2", "2026-04-01", "2026-06-30");
        String inT1 = assignment("De marzo", 10, Instant.parse("2026-03-31T12:00:00Z"));
        String inT2 = assignment("De abril", 10, Instant.parse("2026-04-01T12:00:00Z"));
        String loose = assignment("Fuera de fechas", 10, Instant.parse("2027-01-10T12:00:00Z"));
        String undated = assignment("Sin fecha", 10, null);

        MvcTestResult r = api.get(teacher, structure());
        assertThat(ids(r, "$.root.categories[?(@.id=='" + t1 + "')].items[*].activityItemId")).containsExactly(inT1);
        assertThat(ids(r, "$.root.categories[?(@.id=='" + t2 + "')].items[*].activityItemId")).containsExactly(inT2);
        assertThat(ids(r, "$.root.items[*].activityItemId")).containsExactly(loose, undated);
    }

    @Test
    void anActivityUnderAPercentParentHasZeroPercentAndIsFlaggedUnweighted() {
        setRootMethod("PERCENT");
        assignment("Suelta", 10, null);
        MvcTestResult r = api.get(teacher, structure());
        assertThat(r).bodyJson().extractingPath("$.root.items[0].weight").isEqualTo(0.0);
        assertThat(r).bodyJson().extractingPath("$.root.items[0].unweighted").isEqualTo(true);
    }

    // ---- métodos, porcentajes y profundidad

    @Test
    void percentagesMustSumExactly100() {
        setRootMethod("PERCENT");
        String x = category(null, "Tareas", "SUM");
        String y = category(null, "Exámenes", "SUM");

        MvcTestResult bad = weights(null, w(x, "40.00"), w(y, "59.99"));
        assertThat(bad).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(bad).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("weights_must_sum_100");
        assertThat(api.get(teacher, structure())).bodyJson().extractingPath("$.root.categories[0].weight").isEqualTo(0.0);

        assertThat(weights(null, w(x, "40.00"), w(y, "60.00"))).hasStatusOk();
        MvcTestResult ok = api.get(teacher, structure());
        assertThat(ok).bodyJson().extractingPath("$.root.categories[0].weight").isEqualTo(40.0);
        assertThat(ok).bodyJson().extractingPath("$.root.categories[1].weight").isEqualTo(60.0);
        assertThat(ok).bodyJson().extractingPath("$.root.weightsSum").isEqualTo(100.0);
        // 0.00 está permitido y no cuenta
        assertThat(weights(null, w(x, "100.00"), w(y, "0.00"))).hasStatusOk();
    }

    @Test
    void weightsAreRejectedUnderASumParentAndForUnknownOrMissingChildren() {
        String c = category(null, "Solo", "SUM");        // la raíz sigue en SUM: no admite categorías
        assertThat(c).isNull();
        setRootMethod("PERCENT");
        String x = category(null, "Tareas", "SUM");
        String y = category(null, "Exámenes", "SUM");
        assertThat(weights(null, w(x, "100.00"))).hasStatus(422);                                      // falta un hijo
        assertThat(weights(null, w(x, "50.00"), w(UUID.randomUUID().toString(), "50.00"))).hasStatus(422);   // hijo desconocido
        assertThat(weights(x, w(y, "100.00"))).hasStatus(422);                                         // x es SUM y y no es su hijo
    }

    @Test
    void aNewManualItemUnderAPercentCategoryEntersAtZeroFlagged() {
        setRootMethod("PERCENT");
        String blk = block("Trimestre 1", null, null);
        setMethod(blk, "BLOCK", "Trimestre 1", "PERCENT");
        String item = item(blk, "Cuaderno", 10);
        MvcTestResult r = api.get(teacher, structure());
        assertThat(r).bodyJson().extractingPath("$.root.categories[0].items[0].id").isEqualTo(item);
        assertThat(r).bodyJson().extractingPath("$.root.categories[0].items[0].weight").isEqualTo(0.0);
        assertThat(r).bodyJson().extractingPath("$.root.categories[0].items[0].unweighted").isEqualTo(true);
    }

    @Test
    void aCategoryInsideASumParentIsRejected() {
        MvcTestResult r = api.post(teacher, structure() + "/categories", cat(null, "CATEGORY", "Sola", "SUM"));
        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(r).bodyJson().extractingPath("$.errors[0].field").isEqualTo("parentId");
        assertThat(r).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("sum_has_categories");
    }

    @Test
    void depthThreeIsRejectedAndSwitchingToSumWithCategoriesToo() {
        setRootMethod("PERCENT");
        String blk = block("Bloque", null, null);
        setMethod(blk, "BLOCK", "Bloque", "PERCENT");
        String inner = category(blk, "Interna", "PERCENT");
        MvcTestResult r = api.post(teacher, structure() + "/categories", cat(inner, "CATEGORY", "Demasiado", "SUM"));
        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("too_deep");
        // un bloque solo cuelga de la raíz
        MvcTestResult nested = api.post(teacher, structure() + "/categories", cat(blk, "BLOCK", "Bloque2", "SUM"));
        assertThat(nested).hasStatus(422);
        // un contenedor con categorías no puede volver a SUM
        MvcTestResult sum = api.put(teacher, structure() + "/categories/" + blk, "{\"name\":\"Bloque\",\"method\":\"SUM\"}");
        assertThat(sum).hasStatus(422).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("sum_has_categories");
    }

    @Test
    void switchingACategoryWithChildrenToPercentNeedsTheWeightsInTheSameRequest() {
        setRootMethod("PERCENT");
        String cat = category(null, "Tareas", "SUM");
        String i1 = item(cat, "Uno", 10);
        String i2 = item(cat, "Dos", 10);
        MvcTestResult without = api.put(teacher, structure() + "/categories/" + cat, "{\"name\":\"Tareas\",\"method\":\"PERCENT\"}");
        assertThat(without).hasStatus(422).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("weights_must_sum_100");
        MvcTestResult with = api.put(teacher, structure() + "/categories/" + cat, ("{\"name\":\"Tareas\",\"method\":\"PERCENT\",\"weights\":["
                + "{\"id\":\"%s\",\"weight\":30},{\"id\":\"%s\",\"weight\":70}]}").formatted(i1, i2));
        assertThat(with).hasStatusOk();
        assertThat(with).bodyJson().extractingPath("$.root.categories[0].items[1].weight").isEqualTo(70.0);
    }

    @Test
    void manualAndQualitativeItemsAreValidated() {
        assertThat(api.post(teacher, structure() + "/items", manual(null, "Cero", 0))).hasStatus(422);
        assertThat(api.post(teacher, structure() + "/items", manual(null, "Mucho", 1001))).hasStatus(422);
        assertThat(api.post(teacher, structure() + "/items", manual(null, "Decimales", 1.234))).hasStatus(422);
        assertThat(api.post(teacher, structure() + "/items", manual(null, "Mil", 1000))).hasStatus(201);
        assertThat(api.post(teacher, structure() + "/items", qualitative(null, "Conducta", "A"))).hasStatus(422);
        assertThat(api.post(teacher, structure() + "/items", qualitative(null, "Conducta", "A", "B", "A"))).hasStatus(422);
        MvcTestResult ok = api.post(teacher, structure() + "/items", qualitative(null, "Conducta", "A", "B", "C"));
        assertThat(ok).hasStatus(201);
        assertThat(ok).bodyJson().extractingPath("$.root.items[?(@.name=='Conducta')].published").asList().containsExactly(false);
        assertThat(api.post(teacher, structure() + "/items",
                "{\"source\":\"ACTIVITY\",\"name\":\"X\"}")).hasStatus(422);
    }

    // ---- ítems de actividad y la V55

    @Test
    void movingAnActivityCreatesItsRowWithNullMaxPointsAndItCanMoveAgain() {
        setRootMethod("PERCENT");
        String a = assignment("Ensayo", 10, null);
        String blk = block("Trimestre 1", null, null);
        String blk2 = block("Trimestre 2", null, null);
        assertThat(api.put(teacher, structure() + "/items/" + a + "/move", "{\"categoryId\":\"%s\"}".formatted(blk))).hasStatusOk();
        assertThat(count("gradebook_item WHERE source = 'ACTIVITY' AND activity_item_id = '" + a + "' AND max_points IS NULL AND published")).isEqualTo(1);
        MvcTestResult r = api.get(teacher, structure());
        assertThat(ids(r, "$.root.categories[?(@.id=='" + blk + "')].items[*].activityItemId")).containsExactly(a);
        assertThat(r).bodyJson().extractingPath("$.root.categories[0].items[0].virtual").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.root.categories[0].items[0].maxPoints").isEqualTo(10.0);

        // y se mueve otra vez, ya por el id de su fila
        String row = TenantApi.json(r, "$.root.categories[0].items[0].id");
        assertThat(api.put(teacher, structure() + "/items/" + row + "/move", "{\"categoryId\":\"%s\"}".formatted(blk2))).hasStatusOk();
        assertThat(count("gradebook_item WHERE activity_item_id = '" + a + "' AND category_id = '" + blk2 + "'")).isEqualTo(1);
        assertThat(count("gradebook_item WHERE activity_item_id = '" + a + "'")).isEqualTo(1);
    }

    @Test
    void activityItemsCannotBeEditedOrPublishedOrHidden() {
        String a = assignment("Ensayo", 10, null);
        MvcTestResult p = api.put(teacher, structure() + "/items/" + a + "/publication", "{\"published\":false}");
        assertThat(p).hasStatus(422).bodyJson().extractingPath("$.errors[0].field").isEqualTo("source");
        assertThat(api.put(teacher, structure() + "/items/" + a, "{\"name\":\"Otro\",\"maxPoints\":5}")).hasStatus(422);
        assertThat(count("gradebook_item")).isZero();
    }

    @Test
    void manualItemsPublishAndHide() {
        String m = item(null, "Cuaderno", 10);
        MvcTestResult on = api.put(teacher, structure() + "/items/" + m + "/publication", "{\"published\":true}");
        assertThat(on).hasStatusOk();
        assertThat(on).bodyJson().extractingPath("$.root.items[0].published").isEqualTo(true);
        MvcTestResult off = api.put(teacher, structure() + "/items/" + m + "/publication", "{\"published\":false}");
        assertThat(off).bodyJson().extractingPath("$.root.items[0].published").isEqualTo(false);
    }

    @Test
    void editingAManualItemChangesNameAndMax() {
        String m = item(null, "Cuaderno", 10);
        MvcTestResult r = api.put(teacher, structure() + "/items/" + m, "{\"name\":\"Cuaderno 2\",\"maxPoints\":20}");
        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.root.items[0].name").isEqualTo("Cuaderno 2");
        assertThat(r).bodyJson().extractingPath("$.root.items[0].maxPoints").isEqualTo(20.0);
    }

    // ---- borrado

    /** La cascada de V55 ya se lleva estas filas al borrar la tarea; la prueba del oyente está en {@link #theListenerClearsOnlyAssignments}. */
    @Test
    void deletingAnAssignmentLeavesNoRowsOrCells() {
        String a = assignment("Ensayo", 10, null);
        assertThat(api.put(teacher, structure() + "/items/" + a + "/move", "{\"categoryId\":null}")).hasStatusOk();
        sql("INSERT INTO gradebook_cell(id, tenant_id, activity_item_id, course_id, user_id, exempt, exempt_reason) VALUES ('"
                + UUID.randomUUID() + "', '" + t.tenantId() + "', '" + a + "', '" + courseId + "', '" + studentId + "', true, 'Ingresó tarde')");
        assertThat(count("gradebook_item WHERE activity_item_id = '" + a + "'")).isEqualTo(1);
        assertThat(count("gradebook_cell WHERE activity_item_id = '" + a + "'")).isEqualTo(1);

        assertThat(api.delete(teacher, "/api/tenant/items/" + a)).hasStatus(204);

        assertThat(count("gradebook_item WHERE activity_item_id = '" + a + "'")).isZero();
        assertThat(count("gradebook_cell WHERE activity_item_id = '" + a + "'")).isZero();
        assertThat(api.get(teacher, structure())).bodyJson().extractingPath("$.root.items").asList().isEmpty();
    }

    @Test
    void deletingAnEmptyCategoryReturnsItsActivitiesToTheirVirtualPlace() {
        setRootMethod("PERCENT");
        String a = assignment("Ensayo", 10, null);
        String blk = block("Sin fechas", null, null);
        assertThat(api.put(teacher, structure() + "/items/" + a + "/move", "{\"categoryId\":\"%s\"}".formatted(blk))).hasStatusOk();
        assertThat(api.delete(teacher, structure() + "/categories/" + blk)).hasStatusOk();
        MvcTestResult r = api.get(teacher, structure());
        assertThat(r).bodyJson().extractingPath("$.root.categories").asList().isEmpty();
        assertThat(ids(r, "$.root.items[*].activityItemId")).containsExactly(a);
    }

    @Test
    void aClosedCategoryOrOneWithCellsOrSnapshotsCannotBeDeleted() {
        setRootMethod("PERCENT");
        String closed = block("Cerrado", null, null);
        sql("UPDATE gradebook_category SET status = 'CLOSED', closed_at = now() WHERE id = '" + closed + "'");
        MvcTestResult c = api.delete(teacher, structure() + "/categories/" + closed);
        assertThat(c).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_CATEGORY_IN_USE");

        String withCells = block("Con notas", null, null);
        setMethod(withCells, "BLOCK", "Con notas", "PERCENT");
        String item = item(withCells, "Examen", 10);
        sql("INSERT INTO gradebook_cell(id, tenant_id, item_id, course_id, user_id, points) VALUES ('" + UUID.randomUUID() + "', '"
                + t.tenantId() + "', '" + item + "', '" + courseId + "', '" + studentId + "', 8)");
        assertThat(api.delete(teacher, structure() + "/categories/" + withCells)).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_CATEGORY_IN_USE");
        assertThat(count("gradebook_cell WHERE item_id = '" + item + "'")).isEqualTo(1);

        String withSnapshot = block("Con foto", null, null);
        sql("INSERT INTO gradebook_snapshot(id, tenant_id, category_id, user_id, cells, totals) VALUES ('" + UUID.randomUUID() + "', '"
                + t.tenantId() + "', '" + withSnapshot + "', '" + studentId + "', '[]'::jsonb, '{}'::jsonb)");
        assertThat(api.delete(teacher, structure() + "/categories/" + withSnapshot)).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_CATEGORY_IN_USE");
        assertThat(count("gradebook_snapshot WHERE category_id = '" + withSnapshot + "'")).isEqualTo(1);

        // dentro de una categoría hija de un bloque con notas también
        String inner = category(withCells, "Interna", "SUM");
        assertThat(api.delete(teacher, structure() + "/categories/" + inner)).hasStatusOk();
    }

    @Test
    void theRootCannotBeDeletedOrMoved() {
        item(null, "Algo", 10);
        String root = TenantApi.json(api.get(teacher, structure()), "$.root.id");
        assertThat(api.delete(teacher, structure() + "/categories/" + root)).hasStatus(422);
        assertThat(api.put(teacher, structure() + "/categories/" + root + "/move", "{\"parentId\":null}")).hasStatus(422);
    }

    @Test
    void aBlockCanBeMovedBetweenPositionsAndACategoryUnderAnotherBlock() {
        setRootMethod("PERCENT");
        String b1 = block("B1", null, null);
        String b2 = block("B2", null, null);
        setMethod(b2, "BLOCK", "B2", "PERCENT");
        setMethod(b1, "BLOCK", "B1", "PERCENT");
        String c = category(b1, "Cat", "SUM");
        assertThat(api.put(teacher, structure() + "/categories/" + c + "/move", "{\"parentId\":\"%s\"}".formatted(b2))).hasStatusOk();
        assertThat(ids(api.get(teacher, structure()), "$.root.categories[?(@.id=='" + b2 + "')].categories[*].id")).containsExactly(c);
        assertThat(api.put(teacher, structure() + "/categories/" + b2 + "/move", "{\"parentId\":null,\"position\":0}")).hasStatusOk();
        assertThat(api.get(teacher, structure())).bodyJson().extractingPath("$.root.categories[0].id").isEqualTo(b2);
        // un bloque no entra en otra categoría ni una categoría en su propia descendencia
        assertThat(api.put(teacher, structure() + "/categories/" + b1 + "/move", "{\"parentId\":\"%s\"}".formatted(b2))).hasStatus(422);
        assertThat(api.put(teacher, structure() + "/categories/" + b2 + "/move", "{\"parentId\":\"%s\"}".formatted(c))).hasStatus(422);
    }

    // ---- plantilla

    @Test
    void applyingTheTemplateCopiesTheBlocksWithTheirTemplateIds() {
        String t1 = UUID.randomUUID().toString();
        saveTemplate(true, "[" + tnode(t1, "BLOCK", "Trimestre 1", "PERCENT", "50", "2026-01-01", "2026-03-31",
                tnode(null, "CATEGORY", "Formativa", "SUM", "70", null, null) + "," + tnode(null, "CATEGORY", "Sumativa", "SUM", "30", null, null))
                + "," + tnode(null, "BLOCK", "Trimestre 2", "SUM", "50", "2026-04-01", "2026-06-30") + "]");
        String stored = TenantApi.json(api.get(admin, "/api/tenant/grading/template"), "$.nodes[0].id");
        MvcTestResult r = api.post(teacher, structure() + "/template/apply", "{}");
        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.root.method").isEqualTo("PERCENT");
        assertThat(r).bodyJson().extractingPath("$.root.categories[0].name").isEqualTo("Trimestre 1");
        assertThat(r).bodyJson().extractingPath("$.root.categories[0].kind").isEqualTo("BLOCK");
        assertThat(r).bodyJson().extractingPath("$.root.categories[0].weight").isEqualTo(50.0);
        assertThat(r).bodyJson().extractingPath("$.root.categories[0].templateBlockId").isEqualTo(stored);
        assertThat(r).bodyJson().extractingPath("$.root.categories[0].categories[1].name").isEqualTo("Sumativa");
        assertThat(r).bodyJson().extractingPath("$.root.categories[0].categories[1].weight").isEqualTo(30.0);
        assertThat(count("gradebook_category WHERE course_id = '" + courseId + "' AND template_block_id IS NOT NULL")).isEqualTo(4);
        // y las tareas se colocan en el bloque por su fecha
        String a = assignment("De febrero", 10, Instant.parse("2026-02-10T12:00:00Z"));
        assertThat(ids(api.get(teacher, structure()), "$.root.categories[0].items[*].activityItemId")).containsExactly(a);
    }

    @Test
    void theTemplateIsOnlyAppliedWhileThereAreNoManualItemsOrCells() {
        saveTemplate(true, "[" + tnode(null, "BLOCK", "T1", "SUM", "100", null, null) + "]");
        String m = item(null, "Examen", 10);
        MvcTestResult r = api.post(teacher, structure() + "/template/apply", "{}");
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_TEMPLATE_NOT_APPLICABLE");
        // el curso existía antes que la plantilla (Ruling 8 revisado): sigue con su raíz por defecto y su ítem, sin aplicar nada a medias
        assertThat(count("gradebook_category WHERE kind <> 'ROOT'")).isZero();
        assertThat(count("gradebook_item WHERE id = '" + m + "'")).isEqualTo(1);
    }

    @Test
    void applyingWithoutATemplateIs422() {
        assertThat(api.post(teacher, structure() + "/template/apply", "{}")).hasStatus(422);
    }

    @Test
    void aLockedTemplateRefusesRenamesWeightsAndNewCategoriesButAcceptsItems() {
        saveTemplate(false, "[" + tnode(null, "BLOCK", "Trimestre 1", "PERCENT", "60", null, null,
                tnode(null, "CATEGORY", "Tareas", "SUM", "100", null, null)) + "," + tnode(null, "BLOCK", "Trimestre 2", "SUM", "40", null, null) + "]");
        MvcTestResult applied = api.post(teacher, structure() + "/template/apply", "{}");
        assertThat(applied).hasStatusOk();
        String t1 = TenantApi.json(applied, "$.root.categories[0].id");
        String t2 = TenantApi.json(applied, "$.root.categories[1].id");
        String tareas = TenantApi.json(applied, "$.root.categories[0].categories[0].id");

        assertLocked(api.put(teacher, structure() + "/categories/" + t1, "{\"name\":\"Renombrado\",\"method\":\"PERCENT\"}"));
        assertLocked(api.put(teacher, structure() + "/categories/" + t2, "{\"name\":\"Trimestre 2\",\"method\":\"PERCENT\"}"));
        assertLocked(weights(null, w(t1, "50.00"), w(t2, "50.00")));
        assertLocked(api.post(teacher, structure() + "/categories", cat(t1, "CATEGORY", "Extra", "SUM")));
        assertLocked(api.delete(teacher, structure() + "/categories/" + tareas));
        assertLocked(api.put(teacher, structure() + "/categories/" + tareas + "/move", "{\"parentId\":null}"));
        // las fechas también son de la plantilla; los ítems no
        assertLocked(api.put(teacher, structure() + "/categories/" + t2, "{\"name\":\"Trimestre 2\",\"method\":\"SUM\",\"startsOn\":\"2026-05-01\"}"));
        assertThat(api.post(teacher, structure() + "/items", manual(tareas, "Cuaderno", 10))).hasStatus(201);
    }

    @Test
    void anEditableTemplateLetsTeachersChangeEverything() {
        saveTemplate(true, "[" + tnode(null, "BLOCK", "Trimestre 1", "SUM", "100", null, null) + "]");
        MvcTestResult applied = api.post(teacher, structure() + "/template/apply", "{}");
        String t1 = TenantApi.json(applied, "$.root.categories[0].id");
        assertThat(api.put(teacher, structure() + "/categories/" + t1, "{\"name\":\"Primer trimestre\",\"method\":\"SUM\"}")).hasStatusOk();
    }

    // ---- puertas

    @Test
    void aClosedPeriodMakesEveryWriteA409ButReadsStillWork() {
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, base(), "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        String m = item(null, "Antes", 10);
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();

        for (MvcTestResult r : List.of(
                api.post(teacher, structure() + "/items", manual(null, "Nuevo", 10)),
                api.put(teacher, structure() + "/items/" + m, "{\"name\":\"X\",\"maxPoints\":3}"),
                api.put(teacher, structure() + "/items/" + m + "/publication", "{\"published\":true}"),
                api.put(teacher, structure() + "/weights", "{\"parentId\":null,\"weights\":[]}"),
                api.post(teacher, structure() + "/template/apply", "{}"))) {
            assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
        }
        assertThat(api.get(teacher, structure())).hasStatusOk();
        // el permiso va antes que el periodo
        assertThat(api.post(assistant, structure() + "/items", manual(null, "Nuevo", 10))).hasStatus(403);
    }

    @Test
    void writingNeedsCourseUpdateAndReadingNeedsAGradingCapability() {
        assertThat(api.get(admin, structure())).hasStatusOk();
        assertThat(api.get(teacher, structure())).hasStatusOk();
        assertThat(api.get(assistant, structure())).hasStatusOk();         // califica, no edita
        assertThat(api.get(student, structure())).hasStatus(403);
        assertThat(api.post(assistant, structure() + "/items", manual(null, "No", 10))).hasStatus(403);
        assertThat(api.post(assistant, structure() + "/categories", cat(null, "CATEGORY", "No", "SUM"))).hasStatus(403);
        assertThat(api.put(assistant, structure() + "/weights", "{\"parentId\":null,\"weights\":[]}")).hasStatus(403);
        assertThat(api.post(assistant, structure() + "/template/apply", "{}")).hasStatus(403);
        assertThat(api.post(student, structure() + "/items", manual(null, "No", 10))).hasStatus(403);
        assertThat(api.get(teacher, "/api/tenant/courses/" + UUID.randomUUID() + "/gradebook/structure")).hasStatus(404);
        assertThat(count("gradebook_item")).isZero();
    }

    @Test
    void aClosedBlockRefusesNewItemsAndMovesWithBlockClosed() {
        setRootMethod("PERCENT");
        String blk = block("Cerrado", null, null);
        String other = block("Abierto", null, null);
        String m = item(other, "Suelto", 10);
        sql("UPDATE gradebook_category SET status = 'CLOSED', closed_at = now() WHERE id = '" + blk + "'");
        assertThat(api.post(teacher, structure() + "/items", manual(blk, "Nuevo", 10))).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_BLOCK_CLOSED");
        assertThat(api.put(teacher, structure() + "/items/" + m + "/move", "{\"categoryId\":\"%s\"}".formatted(blk))).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_BLOCK_CLOSED");
    }

    // ---- ronda de correcciones: porcentajes que salen, bloques cerrados, versiones, zona, borrado de ítems

    @Test
    void deletingAWeightedCategoryFromAPercentParentNeedsTheNewWeights() {
        setRootMethod("PERCENT");
        String x = category(null, "Tareas", "SUM");
        String y = category(null, "Exámenes", "SUM");
        assertThat(weights(null, w(x, "40.00"), w(y, "60.00"))).hasStatusOk();

        MvcTestResult refused = api.delete(teacher, structure() + "/categories/" + x);
        assertThat(refused).hasStatus(422).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("weights_must_sum_100");
        assertThat(refused).bodyJson().extractingPath("$.errors[0].sum").isEqualTo(60.0);
        assertThat(count("gradebook_category WHERE id = '" + x + "'")).isEqualTo(1);

        // el reparto nuevo debe sumar 100
        assertThat(api.deleteJson(teacher, structure() + "/categories/" + x, "{\"weights\":[" + w(y, "99.99") + "]}")).hasStatus(422);
        MvcTestResult ok = api.deleteJson(teacher, structure() + "/categories/" + x, "{\"weights\":[" + w(y, "100.00") + "]}");
        assertThat(ok).hasStatusOk();
        assertThat(ok).bodyJson().extractingPath("$.root.categories.length()").isEqualTo(1);
        assertThat(ok).bodyJson().extractingPath("$.root.categories[0].weight").isEqualTo(100.0);
    }

    @Test
    void aZeroPercentChildLeavesAPercentParentFreely() {
        setRootMethod("PERCENT");
        String x = category(null, "Tareas", "SUM");
        String y = category(null, "Exámenes", "SUM");
        assertThat(weights(null, w(x, "0.00"), w(y, "100.00"))).hasStatusOk();
        assertThat(api.delete(teacher, structure() + "/categories/" + x)).hasStatusOk();
    }

    @Test
    void movingAWeightedCategoryOutOfAPercentParentNeedsTheNewWeights() {
        setRootMethod("PERCENT");
        String blk = block("Bloque", null, null);
        setMethod(blk, "BLOCK", "Bloque", "PERCENT");
        String x = category(null, "Tareas", "SUM");
        String y = category(null, "Exámenes", "SUM");
        assertThat(weights(null, w(blk, "20.00"), w(x, "30.00"), w(y, "50.00"))).hasStatusOk();

        MvcTestResult refused = api.put(teacher, structure() + "/categories/" + x + "/move", "{\"parentId\":\"%s\"}".formatted(blk));
        assertThat(refused).hasStatus(422).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("weights_must_sum_100");
        assertThat(refused).bodyJson().extractingPath("$.errors[0].sum").isEqualTo(70.0);
        assertThat(count("gradebook_category WHERE id = '" + x + "' AND parent_id = '" + rootId() + "'")).isEqualTo(1);

        MvcTestResult ok = api.put(teacher, structure() + "/categories/" + x + "/move",
                "{\"parentId\":\"%s\",\"sourceWeights\":[%s,%s]}".formatted(blk, w(blk, "40.00"), w(y, "60.00")));
        assertThat(ok).hasStatusOk();
        assertThat(ids(ok, "$.root.categories[?(@.id=='" + blk + "')].categories[*].id")).containsExactly(x);
        assertThat(ok).bodyJson().extractingPath("$.root.categories[?(@.id=='" + blk + "')].weight").asList().containsExactly(40.0);
        assertThat(ok).bodyJson().extractingPath("$..categories[?(@.id=='" + x + "')].weight").asList().containsExactly(0.0);
    }

    @Test
    void movingAndDeletingAWeightedItemOutOfAPercentCategoryNeedsTheNewWeights() {
        setRootMethod("PERCENT");
        String p = block("Origen", null, null);
        String q = block("Destino", null, null);
        setMethod(p, "BLOCK", "Origen", "PERCENT");
        String i1 = item(p, "Uno", 10);
        String i2 = item(p, "Dos", 10);
        assertThat(weights(p, w(i1, "30.00"), w(i2, "70.00"))).hasStatusOk();

        assertThat(api.put(teacher, structure() + "/items/" + i1 + "/move", "{\"categoryId\":\"%s\"}".formatted(q))).hasStatus(422)
                .bodyJson().extractingPath("$.errors[0].reason").isEqualTo("weights_must_sum_100");
        MvcTestResult refusedDelete = api.delete(teacher, structure() + "/items/" + i1);
        assertThat(refusedDelete).hasStatus(422).bodyJson().extractingPath("$.errors[0].sum").isEqualTo(70.0);
        assertThat(count("gradebook_item WHERE id = '" + i1 + "' AND category_id = '" + p + "'")).isEqualTo(1);

        assertThat(api.put(teacher, structure() + "/items/" + i1 + "/move",
                "{\"categoryId\":\"%s\",\"sourceWeights\":[%s]}".formatted(q, w(i2, "100.00")))).hasStatusOk();
        assertThat(api.deleteJson(teacher, structure() + "/items/" + i2, "{\"weights\":[]}")).hasStatusOk();   // ya no queda ningún hermano
    }

    @Test
    void deletingAManualItemRemovesItsCellsAndLeavesAHistoryRow() {
        String m = item(null, "Cuaderno", 10);
        sql("INSERT INTO gradebook_cell(id, tenant_id, item_id, course_id, user_id, points) VALUES ('" + UUID.randomUUID() + "', '"
                + t.tenantId() + "', '" + m + "', '" + courseId + "', '" + studentId + "', 8)");
        MvcTestResult r = api.delete(teacher, structure() + "/items/" + m);
        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.root.items").asList().isEmpty();
        assertThat(count("gradebook_cell WHERE course_id = '" + courseId + "'")).isZero();
        assertThat(count("gradebook_cell_history WHERE ref = '" + m + "' AND user_id = '" + studentId + "' AND source = 'SYSTEM' AND after IS NULL AND before IS NOT NULL")).isEqualTo(1);
        assertThat(api.delete(teacher, structure() + "/items/" + m)).hasStatus(404);
    }

    @Test
    void itemDeletionHonoursActivitiesClosedBlocksAndPermissions() {
        setRootMethod("PERCENT");
        String a = assignment("Ensayo", 10, null);
        assertThat(api.delete(teacher, structure() + "/items/" + a)).hasStatus(422);
        String blk = block("Cerrado", null, null);
        String m = item(blk, "Dentro", 10);
        sql("UPDATE gradebook_category SET status = 'CLOSED', closed_at = now() WHERE id = '" + blk + "'");
        assertThat(api.delete(teacher, structure() + "/items/" + m)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_BLOCK_CLOSED");
        assertThat(api.delete(assistant, structure() + "/items/" + m)).hasStatus(403);
    }

    @Test
    void aVirtualTaskInAClosedBlockCannotBeMovedOut() {
        block("Trimestre 1", "2026-01-01", "2026-03-31");
        String blk = ids(api.get(teacher, structure()), "$.root.categories[0].id").get(0);
        String inside = assignment("De febrero", 10, Instant.parse("2026-02-10T12:00:00Z"));
        sql("UPDATE gradebook_category SET status = 'CLOSED', closed_at = now() WHERE id = '" + blk + "'");
        MvcTestResult r = api.put(teacher, structure() + "/items/" + inside + "/move", "{\"categoryId\":null}");
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_BLOCK_CLOSED");
        assertThat(count("gradebook_item")).isZero();
    }

    @Test
    void duePlacementUsesThePlatformZoneNotUtc() {
        String t1 = block("Trimestre 1", "2026-01-01", "2026-03-31");
        block("Trimestre 2", "2026-04-01", "2026-06-30");
        // 23:30 del 31 de marzo en Guayaquil (UTC-5) = 04:30 del 1 de abril en UTC
        String late = assignment("A última hora", 10, Instant.parse("2026-04-01T04:30:00Z"));
        assertThat(ids(api.get(teacher, structure()), "$.root.categories[?(@.id=='" + t1 + "')].items[*].activityItemId")).containsExactly(late);
    }

    @Test
    void switchingToPercentWithOnlyVirtualTasksKeepsThemAtZero() {
        assignment("Ensayo", 10, null);
        assignment("Informe", 10, null);
        setRootMethod("PERCENT");
        MvcTestResult r = api.get(teacher, structure());
        assertThat(r).bodyJson().extractingPath("$.root.method").isEqualTo("PERCENT");
        assertThat(r).bodyJson().extractingPath("$.root.items[0].unweighted").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.root.items[1].weight").isEqualTo(0.0);
        assertThat(count("gradebook_item")).isZero();
    }

    @Test
    void siblingBlocksCannotOverlapInDates() {
        block("T1", "2026-01-01", "2026-03-31");
        MvcTestResult clash = api.post(teacher, structure() + "/categories",
                "{\"parentId\":null,\"kind\":\"BLOCK\",\"name\":\"Choque\",\"method\":\"SUM\",\"startsOn\":\"2026-03-31\",\"endsOn\":\"2026-05-01\"}");
        assertThat(clash).hasStatus(422).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("overlaps_block");
        String t2 = block("T2", "2026-04-01", "2026-06-30");
        MvcTestResult moved = api.put(teacher, structure() + "/categories/" + t2, "{\"name\":\"T2\",\"method\":\"SUM\",\"startsOn\":\"2026-03-01\",\"endsOn\":\"2026-06-30\"}");
        assertThat(moved).hasStatus(422).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("overlaps_block");
        assertThat(api.put(teacher, structure() + "/categories/" + t2, "{\"name\":\"T2\",\"method\":\"SUM\",\"startsOn\":\"2026-04-02\",\"endsOn\":\"2026-06-30\"}")).hasStatusOk();
    }

    @Test
    void publishingInAClosedBlockIsA409() {
        String blk = block("Cerrado", null, null);
        String m = item(blk, "Dentro", 10);
        sql("UPDATE gradebook_category SET status = 'CLOSED', closed_at = now() WHERE id = '" + blk + "'");
        assertThat(api.put(teacher, structure() + "/items/" + m + "/publication", "{\"published\":true}")).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_BLOCK_CLOSED");
    }

    @Test
    void categoryWritesBumpTheVersionAndAStaleVersionIsAConflict() {
        setRootMethod("PERCENT");
        String blk = block("Bloque", null, null);
        long v0 = version(blk);
        MvcTestResult first = api.put(teacher, structure() + "/categories/" + blk,
                "{\"name\":\"Bloque 1\",\"method\":\"SUM\",\"version\":%d}".formatted(v0));
        assertThat(first).hasStatusOk();
        assertThat(first).bodyJson().extractingPath("$.root.categories[0].version").isEqualTo((int) v0 + 1);
        MvcTestResult stale = api.put(teacher, structure() + "/categories/" + blk, "{\"name\":\"Otro\",\"method\":\"SUM\",\"version\":%d}".formatted(v0));
        assertThat(stale).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_CONFLICT");
        assertThat(api.put(teacher, structure() + "/categories/" + blk + "/move", "{\"parentId\":null,\"version\":%d}".formatted(v0))).hasStatus(409);
        assertThat(api.deleteJson(teacher, structure() + "/categories/" + blk, "{\"version\":%d}".formatted(v0))).hasStatus(409);
        assertThat(api.get(teacher, structure())).bodyJson().extractingPath("$.root.categories[0].name").isEqualTo("Bloque 1");
        // reordenar y repartir también suben la versión
        String other = block("Otro bloque", null, null);
        long before = version(blk);
        assertThat(api.put(teacher, structure() + "/categories/" + other + "/move", "{\"parentId\":null,\"position\":0}")).hasStatusOk();
        long after = version(blk);
        assertThat(after).isGreaterThan(before);
    }

    @Test
    void anItemCannotDropBelowAGradeOrLoseALabelInUse() {
        String m = item(null, "Examen", 10);
        sql("INSERT INTO gradebook_cell(id, tenant_id, item_id, course_id, user_id, points) VALUES ('" + UUID.randomUUID() + "', '"
                + t.tenantId() + "', '" + m + "', '" + courseId + "', '" + studentId + "', 8)");
        MvcTestResult low = api.put(teacher, structure() + "/items/" + m, "{\"name\":\"Examen\",\"maxPoints\":5}");
        assertThat(low).hasStatus(422).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("below_existing_grades");
        assertThat(api.put(teacher, structure() + "/items/" + m, "{\"name\":\"Examen\",\"maxPoints\":8}")).hasStatusOk();

        MvcTestResult q = api.post(teacher, structure() + "/items", qualitative(null, "Conducta", "A", "B", "C"));
        String qid = ids(q, "$..items[?(@.name=='Conducta')].id").get(0);
        sql("INSERT INTO gradebook_cell(id, tenant_id, item_id, course_id, user_id, label) VALUES ('" + UUID.randomUUID() + "', '"
                + t.tenantId() + "', '" + qid + "', '" + courseId + "', '" + studentId + "', 'A')");
        MvcTestResult dropped = api.put(teacher, structure() + "/items/" + qid, "{\"name\":\"Conducta\",\"labels\":[\"B\",\"C\"]}");
        assertThat(dropped).hasStatus(422).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("label_in_use");
        assertThat(api.put(teacher, structure() + "/items/" + qid, "{\"name\":\"Conducta\",\"labels\":[\"A\",\"C\",\"D\"]}")).hasStatusOk();
    }

    @Test
    void aGradesViewAllOnlyRoleReadsButDoesNotWrite() {
        UUID viewerId = UUID.fromString(api.createUser(admin, "lector"));
        tenantSql(jdbc -> {
            UUID role = UUID.randomUUID();
            jdbc.update("INSERT INTO role (id, tenant_id, code, name) VALUES (?, ?, 'solo_notas', 'Solo notas')", role, t.tenantId());
            jdbc.update("INSERT INTO role_capability (id, tenant_id, role_id, capability_code, node_id, permission) "
                    + "SELECT gen_random_uuid(), ?, ?, 'grades:viewall', node_id, 1 FROM course WHERE id = ?::uuid", t.tenantId(), role, courseId);
            jdbc.update("INSERT INTO role_assignment (id, tenant_id, user_id, role_id, node_id) "
                    + "SELECT gen_random_uuid(), ?, ?, ?, node_id FROM course WHERE id = ?::uuid", t.tenantId(), viewerId, role, courseId);
        });
        String viewer = api.login("lector", "ClaveUser123");
        assertThat(api.get(viewer, structure())).hasStatusOk();
        assertThat(api.post(viewer, structure() + "/items", manual(null, "No", 10))).hasStatus(403);
    }

    @Test
    void twoConcurrentFirstWritesShareOneRoot() throws Exception {
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var go = new java.util.concurrent.CountDownLatch(1);
            List<java.util.concurrent.Future<Integer>> calls = new java.util.ArrayList<>();
            for (String name : List.of("Uno", "Dos")) {
                calls.add(pool.submit(() -> {
                    go.await();
                    return api.post(teacher, structure() + "/items", manual(null, name, 10)).getResponse().getStatus();
                }));
            }
            go.countDown();
            for (var f : calls) assertThat(f.get(60, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(201);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("gradebook_category WHERE kind = 'ROOT'")).isEqualTo(1);
        assertThat(count("gradebook_item")).isEqualTo(2);
    }

    @Test
    void theListenerClearsOnlyAssignments() {
        String a = assignment("Ensayo", 10, null);
        assertThat(api.put(teacher, structure() + "/items/" + a + "/move", "{\"categoryId\":null}")).hasStatusOk();
        sql("INSERT INTO gradebook_cell(id, tenant_id, activity_item_id, course_id, user_id, exempt, exempt_reason) VALUES ('"
                + UUID.randomUUID() + "', '" + t.tenantId() + "', '" + a + "', '" + courseId + "', '" + studentId + "', true, 'Motivo')");
        // el ítem del curso sigue ahí (no hay cascada): solo el evento puede limpiar
        publish(new ItemDeleted(UUID.fromString(courseId), UUID.fromString(a), ItemKind.FORUM));
        assertThat(count("gradebook_item WHERE activity_item_id = '" + a + "'")).isEqualTo(1);
        publish(new ItemDeleted(UUID.fromString(courseId), UUID.fromString(a), ItemKind.ASSIGNMENT));
        assertThat(count("gradebook_item WHERE activity_item_id = '" + a + "'")).isZero();
        assertThat(count("gradebook_cell WHERE activity_item_id = '" + a + "'")).isZero();
    }

    // ---- ronda 2: plantilla sin solapes, salida del último hijo con porcentaje, ajuste del curso

    @Test
    void aTemplateWithOverlappingBlocksIsRejected() {
        MvcTestResult r = api.put(admin, "/api/tenant/grading/template", "{\"editable\":true,\"nodes\":[" + tnode(null, "BLOCK", "T1", "SUM", "50", "2026-01-01", "2026-03-31")
                + "," + tnode(null, "BLOCK", "T2", "SUM", "50", "2026-03-31", "2026-06-30") + "]}");
        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("overlaps_block");
        assertThat(r).bodyJson().extractingPath("$.errors[0].field").isEqualTo("nodes[1].startsOn");
        saveTemplate(true, "[" + tnode(null, "BLOCK", "T1", "SUM", "50", "2026-01-01", "2026-03-31") + "," + tnode(null, "BLOCK", "T2", "SUM", "50", "2026-04-01", "2026-06-30") + "]");
    }

    @Test
    void theLastWeightedChildMayLeaveWhenOnlyVirtualTasksRemain() {
        setRootMethod("PERCENT");
        assignment("Ensayo", 10, null);
        String x = category(null, "Tareas", "SUM");
        assertThat(weights(null, w(x, "100.00"))).hasStatusOk();
        MvcTestResult r = api.delete(teacher, structure() + "/categories/" + x);
        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.root.categories").asList().isEmpty();
        assertThat(r).bodyJson().extractingPath("$.root.items[0].unweighted").isEqualTo(true);
    }

    @Test
    void courseSettingsInheritByDefault() {
        MvcTestResult r = api.get(teacher, base() + "/gradebook/settings");
        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.scale").isNull();
        assertThat(r).bodyJson().extractingPath("$.passing").isNull();
        assertThat(r).bodyJson().extractingPath("$.effectiveScale").isEqualTo(10);
        assertThat(r).bodyJson().extractingPath("$.effectivePassing").isEqualTo(7.0);
        assertThat(r).bodyJson().extractingPath("$.courseMayOverride").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.institutionScale").isEqualTo(10);
        assertThat(r).bodyJson().extractingPath("$.institutionPassing").isEqualTo(7.0);
        assertThat(api.get(student, base() + "/gradebook/settings")).hasStatus(403);
    }

    @Test
    void aCourseOverridesScaleAndPassingAndCanGoBackToInheriting() {
        assertThat(api.put(admin, "/api/tenant/grading/scheme", "{\"scale\":10,\"passing\":7,\"bands\":[{\"from\":0,\"to\":6.99,\"label\":\"Bajo\"},{\"from\":7,\"to\":10,\"label\":\"Alto\"}]}")).hasStatusOk();
        String url = base() + "/gradebook/settings";
        MvcTestResult both = api.put(teacher, url, "{\"scale\":100,\"passing\":60}");
        assertThat(both).hasStatusOk();
        assertThat(both).bodyJson().extractingPath("$.effectiveScale").isEqualTo(100);
        assertThat(both).bodyJson().extractingPath("$.effectivePassing").isEqualTo(60.0);
        assertThat(both).bodyJson().extractingPath("$.version").isEqualTo(1);
        // lo que se hereda se sigue viendo aunque el curso tenga su propio ajuste
        assertThat(both).bodyJson().extractingPath("$.institutionScale").isEqualTo(10);
        assertThat(both).bodyJson().extractingPath("$.institutionPassing").isEqualTo(7.0);
        GradingScheme eff = TenantContext.runAs(t.tenantId(), () -> settingsService.effectiveScheme(UUID.fromString(courseId)));
        assertThat(eff.scale()).isEqualTo(100);
        assertThat(eff.passing()).isEqualByComparingTo("60");
        assertThat(eff.bands()).isEmpty();       // las equivalencias de la institución son de otra escala

        // solo la escala: la nota mínima por defecto de esa escala
        assertThat(api.put(teacher, url, "{\"scale\":100}")).hasStatusOk().bodyJson().extractingPath("$.effectivePassing").isEqualTo(70.0);
        // solo la nota mínima, en la escala de la institución
        MvcTestResult onlyPassing = api.put(teacher, url, "{\"passing\":8.5}");
        assertThat(onlyPassing).bodyJson().extractingPath("$.effectiveScale").isEqualTo(10);
        assertThat(onlyPassing).bodyJson().extractingPath("$.effectivePassing").isEqualTo(8.5);
        GradingScheme sameScale = TenantContext.runAs(t.tenantId(), () -> settingsService.effectiveScheme(UUID.fromString(courseId)));
        assertThat(sameScale.bands()).hasSize(2);

        MvcTestResult cleared = api.put(teacher, url, "{}");
        assertThat(cleared).hasStatusOk().bodyJson().extractingPath("$.scale").isNull();
        assertThat(cleared).bodyJson().extractingPath("$.effectivePassing").isEqualTo(7.0);
    }

    /**
     * Una nota mínima propia que quedó por encima de la escala vigente (la institución pasó de 100 a 10) no rige: vuelve la de la
     * institución. El ajuste guardado se sigue viendo para que el docente lo corrija.
     */
    @Test
    void aCoursePassingGradeAboveTheEffectiveScaleFallsBackToTheInstitutions() {
        assertThat(api.put(admin, "/api/tenant/grading/scheme", "{\"scale\":100,\"passing\":70,\"courseMayOverride\":true,\"bands\":[]}")).hasStatusOk();
        String url = base() + "/gradebook/settings";
        assertThat(api.put(teacher, url, "{\"passing\":60}")).hasStatusOk().bodyJson().extractingPath("$.effectivePassing").isEqualTo(60.0);
        assertThat(api.put(admin, "/api/tenant/grading/scheme", "{\"scale\":10,\"passing\":6,\"courseMayOverride\":true,\"bands\":[]}")).hasStatusOk();

        MvcTestResult r = api.get(teacher, url);
        assertThat(r).bodyJson().extractingPath("$.passing").isEqualTo(60.0);
        assertThat(r).bodyJson().extractingPath("$.effectiveScale").isEqualTo(10);
        assertThat(r).bodyJson().extractingPath("$.effectivePassing").isEqualTo(6.0);
        GradingScheme eff = TenantContext.runAs(t.tenantId(), () -> settingsService.effectiveScheme(UUID.fromString(courseId)));
        assertThat(eff.scale()).isEqualTo(10);
        assertThat(eff.passing()).isEqualByComparingTo("6");
    }

    @Test
    void courseSettingsAreValidatedAndVersioned() {
        String url = base() + "/gradebook/settings";
        assertThat(api.put(teacher, url, "{\"scale\":20}")).hasStatus(422).bodyJson().extractingPath("$.errors[0].field").isEqualTo("scale");
        for (String bad : List.of("{\"passing\":0}", "{\"passing\":11}", "{\"passing\":7.123}", "{\"scale\":100,\"passing\":101}")) {
            assertThat(api.put(teacher, url, bad)).as(bad).hasStatus(422).bodyJson().extractingPath("$.errors[0].field").isEqualTo("passing");
        }
        assertThat(api.put(teacher, url, "{\"scale\":100,\"passing\":100}")).hasStatusOk();
        assertThat(api.put(teacher, url, "{\"passing\":5,\"version\":0}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_CONFLICT");
        assertThat(api.put(assistant, url, "{\"passing\":5}")).hasStatus(403);
        assertThat(count("gradebook_category WHERE scale IS NOT NULL")).isEqualTo(1);
    }

    @Test
    void anInstitutionThatForbidsOverridesRefusesThemButStillAllowsClearing() {
        String url = base() + "/gradebook/settings";
        assertThat(api.put(teacher, url, "{\"scale\":100}")).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/grading/scheme", "{\"scale\":10,\"courseMayOverride\":false}")).hasStatusOk();
        assertThat(api.put(teacher, url, "{\"passing\":5}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_OVERRIDE_FORBIDDEN");
        // un ajuste anterior deja de regir
        assertThat(api.get(teacher, url)).bodyJson().extractingPath("$.effectiveScale").isEqualTo(10);
        assertThat(TenantContext.runAs(t.tenantId(), () -> settingsService.effectiveScheme(UUID.fromString(courseId))).scale()).isEqualTo(10);
        assertThat(api.put(teacher, url, "{}")).hasStatusOk();
    }

    // ---- ayudas

    String base() { return "/api/tenant/courses/" + courseId; }

    String structure() { return base() + "/gradebook/structure"; }

    void enrol(String userId, String role) {
        assertThat(api.post(admin, base() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    String assignment(String title, int maxPoints, Instant dueAt) {
        var r = api.post(teacher, base() + "/assignments/sections/" + sectionId,
                ("{\"title\":\"%s\",\"instructions\":\"Escribe.\",\"acceptFiles\":false,\"acceptText\":true,\"acceptLink\":false,"
                        + "\"maxPoints\":%d,\"dueAt\":%s}").formatted(title, maxPoints, dueAt == null ? "null" : "\"" + dueAt + "\""));
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.itemId");
        assertThat(api.put(teacher, "/api/tenant/items/" + id + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return id;
    }

    static String cat(String parentId, String kind, String name, String method) {
        return "{\"parentId\":%s,\"kind\":\"%s\",\"name\":\"%s\",\"method\":\"%s\"}"
                .formatted(parentId == null ? "null" : "\"" + parentId + "\"", kind, name, method);
    }

    /** Crea un bloque bajo la raíz (que pasa a PERCENT); devuelve su id. Los nombres de las pruebas son únicos. */
    String block(String name, String startsOn, String endsOn) {
        if (!"PERCENT".equals(rootMethod())) setRootMethod("PERCENT");
        MvcTestResult r = api.post(teacher, structure() + "/categories", ("{\"parentId\":null,\"kind\":\"BLOCK\",\"name\":\"%s\",\"method\":\"SUM\",\"startsOn\":%s,\"endsOn\":%s}")
                .formatted(name, startsOn == null ? "null" : "\"" + startsOn + "\"", endsOn == null ? "null" : "\"" + endsOn + "\""));
        assertThat(r).hasStatus(201);
        return ids(r, "$..categories[?(@.name=='" + name + "')].id").get(0);
    }

    /** Crea una categoría bajo {@code parentId} (o la raíz) y devuelve su id, o {@code null} si la API la rechazó. */
    String category(String parentId, String name, String method) {
        MvcTestResult r = api.post(teacher, structure() + "/categories", cat(parentId, "CATEGORY", name, method));
        if (r.getResponse().getStatus() != 201) return null;
        return ids(r, "$..categories[?(@.name=='" + name + "')].id").get(0);
    }

    void setRootMethod(String method) {
        assertThat(api.put(teacher, structure() + "/categories/" + rootId(), "{\"name\":\"Libro 1\",\"method\":\"" + method + "\"}")).hasStatusOk();
    }

    void setMethod(String id, String kind, String name, String method) {
        assertThat(api.put(teacher, structure() + "/categories/" + id, "{\"name\":\"" + name + "\",\"method\":\"" + method + "\"}")).hasStatusOk();
    }

    /** La raíz tiene id desde la primera lectura, aunque su fila se cree con la primera escritura. */
    String rootId() { return TenantApi.json(api.get(teacher, structure()), "$.root.id"); }

    long version(String categoryId) {
        Object v = TenantApi.json(api.get(teacher, structure()), "$..categories[?(@.id=='" + categoryId + "')].version");
        return ((Number) ((List<?>) v).get(0)).longValue();
    }

    String rootMethod() { return TenantApi.json(api.get(teacher, structure()), "$.root.method"); }

    static String manual(String categoryId, String name, Number max) {
        return "{\"categoryId\":%s,\"source\":\"MANUAL\",\"name\":\"%s\",\"maxPoints\":%s}"
                .formatted(categoryId == null ? "null" : "\"" + categoryId + "\"", name, max);
    }

    static String qualitative(String categoryId, String name, String... labels) {
        return "{\"categoryId\":%s,\"source\":\"QUALITATIVE\",\"name\":\"%s\",\"labels\":[%s]}".formatted(categoryId == null ? "null" : "\"" + categoryId + "\"",
                name, String.join(",", java.util.Arrays.stream(labels).map(l -> "\"" + l + "\"").toList()));
    }

    /** Crea un ítem manual y devuelve el id de su fila (por su nombre, único en las pruebas). */
    String item(String categoryId, String name, Number max) {
        MvcTestResult r = api.post(teacher, structure() + "/items", manual(categoryId, name, max));
        assertThat(r).hasStatus(201);
        return ids(r, "$..items[?(@.name=='" + name + "')].id").get(0);
    }

    static String w(String id, String weight) { return "{\"id\":\"%s\",\"weight\":%s}".formatted(id, weight); }

    MvcTestResult weights(String parentId, String... entries) {
        return api.put(teacher, structure() + "/weights", "{\"parentId\":%s,\"weights\":[%s]}"
                .formatted(parentId == null ? "null" : "\"" + parentId + "\"", String.join(",", entries)));
    }

    void saveTemplate(boolean editable, String nodes) {
        assertThat(api.put(admin, "/api/tenant/grading/template", "{\"editable\":" + editable + ",\"nodes\":" + nodes + "}")).hasStatusOk();
    }

    static String tnode(String id, String kind, String name, String method, String weight, String starts, String ends, String... children) {
        return "{" + (id == null ? "" : "\"id\":\"" + id + "\",") + "\"kind\":\"" + kind + "\",\"name\":\"" + name + "\",\"method\":\"" + method
                + "\",\"weight\":" + weight + (starts == null ? "" : ",\"startsOn\":\"" + starts + "\"") + (ends == null ? "" : ",\"endsOn\":\"" + ends + "\"")
                + ",\"children\":[" + String.join(",", children) + "]}";
    }

    static void assertLocked(MvcTestResult r) {
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_TEMPLATE_LOCKED");
    }

    @SuppressWarnings("unchecked")
    static List<String> ids(MvcTestResult r, String path) {
        Object v = TenantApi.json(r, path);
        return v instanceof List<?> l ? (List<String>) l : List.of((String) v);
    }

    int count(String fromAndWhere) {
        int[] n = new int[1];
        tenantSql(j -> n[0] = j.queryForObject("SELECT count(*) FROM " + fromAndWhere, Integer.class));
        return n[0];
    }

    /** Publica el evento en el contexto de la institución y dentro de una transacción, como lo hace el borrado de un ítem. */
    void publish(Object event) {
        cloud.aulasvirtuales.lms.shared.tenant.TenantContext.runAs(t.tenantId(), () -> new org.springframework.transaction.support.TransactionTemplate(txManager)
                .execute(st -> { events.publishEvent(event); return null; }));
    }

    void sql(String statement) { tenantSql(j -> j.execute(statement)); }

    void tenantSql(java.util.function.Consumer<JdbcTemplate> work) {
        new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.support.JdbcTransactionManager(dataSource))
                .executeWithoutResult(st -> {
                    var jdbc = new JdbcTemplate(dataSource);
                    jdbc.execute("SELECT set_config('app.tenant_id', '" + t.tenantId() + "', true)");
                    work.accept(jdbc);
                });
    }
}
