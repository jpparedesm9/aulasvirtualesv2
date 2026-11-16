package cloud.aulasvirtuales.lms.gradebook.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.gradebook.GradebookPersonChanged;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Celdas del libro por la API (spec frente E §4-§6, §9, §10): calificar ítems manuales y cualitativos, exonerar cualquier ítem (también
 * una tarea), historial, versión optimista, bloque cerrado y permisos. El bloque cerrado se pone por SQL (Ruling 1: el cierre llega en la
 * Tarea 8).
 */
@RecordApplicationEvents
class CellServiceTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired ApplicationEvents events;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin, teacher, student;
    String courseId, sectionId, teacherId, studentId, student2Id;

    @BeforeEach
    void seed() {
        t = fixtures.provision("gbcells");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CEL1\",\"fullName\":\"Celdas 1\"}"), "$.id");
        teacherId = api.createUser(admin, "profe");
        studentId = api.createUser(admin, "alumna");
        student2Id = api.createUser(admin, "alumno2");
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        enrol(student2Id, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        sectionId = TenantApi.json(api.post(teacher, base() + "/sections", "{\"title\":\"Unidad 1\"}"), "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    // ---- celda manual: escribir, corregir y vaciar, con historial y evento

    @Test
    void aManualCellIsWrittenCorrectedAndClearedWithHistory() {
        String m = manual(null, "Lección", 10);
        events.clear();

        MvcTestResult first = grade(teacher, m, studentId, "8", 0);
        assertThat(first).hasStatusOk();
        assertThat(TenantApi.<Object>json(first, "$.points")).isEqualTo(8.0);
        assertThat(TenantApi.<Object>json(first, "$.version")).isEqualTo(1);
        assertThat(TenantApi.<Object>json(first, "$.ref")).isEqualTo(m);
        assertThat(cell(grid(), studentId, m, "state")).isEqualTo("GRADED");
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(8.0);

        MvcTestResult second = grade(teacher, m, studentId, "9.5", 1);
        assertThat(second).hasStatusOk();
        assertThat(TenantApi.<Object>json(second, "$.version")).isEqualTo(2);
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(9.5);

        MvcTestResult cleared = grade(teacher, m, studentId, "null", 2);
        assertThat(cleared).hasStatusOk();
        assertThat(TenantApi.<Object>json(cleared, "$.points")).isNull();
        assertThat(TenantApi.<Object>json(cleared, "$.version")).isEqualTo(3);        // la fila vaciada sigue: la versión nunca vuelve atrás
        assertThat(cell(grid(), studentId, m, "state")).isEqualTo("PENDING");
        assertThat(cell(grid(), studentId, m, "points")).isNull();
        assertThat(cell(grid(), studentId, m, "version")).isEqualTo(3);              // la cuadrícula la trae para la siguiente escritura
        assertThat(grade(teacher, m, studentId, "7", 3)).hasStatusOk();

        MvcTestResult h = history(teacher, m, studentId);
        assertThat(h).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(h, "$[*].source")).containsExactly("GRID", "GRID", "GRID", "GRID");
        // la más reciente primero
        assertThat(TenantApi.<Object>json(h, "$[0].after.points")).isEqualTo(7.0);
        assertThat(TenantApi.<Object>json(h, "$[1].before.points")).isEqualTo(9.5);
        assertThat(TenantApi.<Object>json(h, "$[1].after.points")).isNull();
        assertThat(TenantApi.<Object>json(h, "$[2].before.points")).isEqualTo(8.0);
        assertThat(TenantApi.<Object>json(h, "$[2].after.points")).isEqualTo(9.5);
        assertThat(TenantApi.<Object>json(h, "$[3].before.points")).isNull();
        assertThat(TenantApi.<Object>json(h, "$[3].before.exempt")).isEqualTo(false);
        assertThat(TenantApi.<Object>json(h, "$[3].after.points")).isEqualTo(8.0);
        assertThat(TenantApi.<Object>json(h, "$[3].actorId")).isEqualTo(teacherId);
        assertThat(TenantApi.<Object>json(h, "$[3].reason")).isNull();

        List<GradebookPersonChanged> published = events.stream(GradebookPersonChanged.class).toList();
        assertThat(published).hasSize(4);
        assertThat(published).allSatisfy(e -> {
            assertThat(e.courseId()).isEqualTo(UUID.fromString(courseId));
            assertThat(e.userId()).isEqualTo(UUID.fromString(studentId));
            assertThat(e.at()).isNotNull();
        });
    }

    @Test
    void aNoOpWriteLeavesNoHistoryKeepsTheVersionAndPublishesNothing() {
        String m = manual(null, "Lección", 10);
        assertThat(grade(teacher, m, studentId, "8", 0)).hasStatusOk();
        events.clear();

        MvcTestResult same = grade(teacher, m, studentId, "8.00", 1);
        assertThat(same).hasStatusOk();
        assertThat(TenantApi.<Object>json(same, "$.version")).isEqualTo(1);
        assertThat(count("gradebook_cell_history WHERE ref = '" + m + "'")).isEqualTo(1);
        // vaciar una celda que no existe y quitar una exoneración que no hay tampoco cambian nada
        assertThat(grade(teacher, m, student2Id, "null", 0)).hasStatusOk();
        assertThat(exempt(teacher, "itemId", m, student2Id, false, null, 0)).hasStatusOk();
        assertThat(count("gradebook_cell WHERE user_id = '" + student2Id + "'")).isZero();
        assertThat(count("gradebook_cell_history WHERE user_id = '" + student2Id + "'")).isZero();
        assertThat(events.stream(GradebookPersonChanged.class)).isEmpty();
    }

    // ---- validación

    @Test
    void aQualitativeCellTakesOnlyOneOfItsLabels() {
        String q = qualitative(null, "Comportamiento", "A", "B", "C");
        String m = manual(null, "Lección", 10);

        MvcTestResult ok = label(teacher, q, studentId, "B", 0);
        assertThat(ok).hasStatusOk();
        assertThat(TenantApi.<Object>json(ok, "$.label")).isEqualTo("B");
        assertThat(cell(grid(), studentId, q, "label")).isEqualTo("B");
        assertThat(cell(grid(), studentId, q, "state")).isEqualTo("GRADED");

        invalid(label(teacher, q, studentId, "Z", 1), "label", "not_a_label");
        invalid(grade(teacher, q, studentId, "3", 1), "points", "not_allowed");          // un cualitativo no lleva puntos
        invalid(label(teacher, m, studentId, "A", 0), "label", "not_allowed");          // un manual no lleva etiqueta
        assertThat(cell(grid(), studentId, q, "label")).isEqualTo("B");
    }

    @Test
    void pointsMustBeBetweenZeroAndTheMaximumWithTwoDecimals() {
        String m = manual(null, "Lección", 10);
        invalid(grade(teacher, m, studentId, "10.01", 0), "points", "above_max");
        invalid(grade(teacher, m, studentId, "8.555", 0), "points", "too_many_decimals");
        invalid(grade(teacher, m, studentId, "-1", 0), "points", "negative");
        assertThat(count("gradebook_cell")).isZero();
        assertThat(grade(teacher, m, studentId, "10", 0)).hasStatusOk();               // el máximo vale
        assertThat(grade(teacher, m, student2Id, "0", 0)).hasStatusOk();
        // sin ítem o con los dos a la vez
        invalid(api.put(teacher, cells(), "{\"userId\":\"%s\",\"points\":1,\"version\":0}".formatted(studentId)), "itemId", "required");
        invalid(api.put(teacher, cells(), "{\"itemId\":\"%s\",\"activityItemId\":\"%s\",\"userId\":\"%s\",\"points\":1}".formatted(m, m, studentId)),
                "itemId", "one_of");
        assertThat(api.put(teacher, cells(), "{\"itemId\":\"%s\",\"userId\":\"%s\",\"points\":1}".formatted(UUID.randomUUID(), studentId))).hasStatus(404);
    }

    @Test
    void aTaskGradeIsReadOnlyInTheBook() {
        String task = assignment("Ensayo", 10, null);
        invalid(api.put(teacher, cells(), "{\"activityItemId\":\"%s\",\"userId\":\"%s\",\"points\":5,\"version\":0}".formatted(task, studentId)),
                "activityItemId", "activity_read_only");
        invalid(grade(teacher, task, studentId, "5", 0), "itemId", "activity_read_only");
        assertThat(count("gradebook_cell")).isZero();
    }

    @Test
    void exemptingNeedsAReasonOfOneTo500Characters() {
        String m = manual(null, "Lección", 10);
        invalid(exempt(teacher, "itemId", m, studentId, true, null, 0), "reason", "required");
        invalid(exempt(teacher, "itemId", m, studentId, true, "   ", 0), "reason", "required");
        invalid(exempt(teacher, "itemId", m, studentId, true, "x".repeat(501), 0), "reason", "too_long");
        invalid(api.put(teacher, cells() + "/exempt", "{\"itemId\":\"%s\",\"userId\":\"%s\",\"reason\":\"Viaje\"}".formatted(m, studentId)),
                "exempt", "required");
        assertThat(exempt(teacher, "itemId", m, studentId, true, "x".repeat(500), 0)).hasStatusOk();
    }

    // ---- exonerar

    @Test
    void exemptingAManualCellKeepsItsPointsAndUnexemptingRestoresThem() {
        String m = manual(null, "Lección", 10);
        assertThat(grade(teacher, m, studentId, "6", 0)).hasStatusOk();
        MvcTestResult ex = exempt(teacher, "itemId", m, studentId, true, " Certificado médico ", 1);
        assertThat(ex).hasStatusOk();
        assertThat(TenantApi.<Object>json(ex, "$.exempt")).isEqualTo(true);
        assertThat(TenantApi.<Object>json(ex, "$.reason")).isEqualTo("Certificado médico");
        assertThat(TenantApi.<Object>json(ex, "$.version")).isEqualTo(2);
        assertThat(cell(grid(), studentId, m, "state")).isEqualTo("EXEMPT");
        assertThat(cell(grid(), studentId, m, "exemptReason")).isEqualTo("Certificado médico");

        MvcTestResult back = exempt(teacher, "itemId", m, studentId, false, null, 2);
        assertThat(back).hasStatusOk();
        assertThat(TenantApi.<Object>json(back, "$.reason")).isNull();
        assertThat(cell(grid(), studentId, m, "state")).isEqualTo("GRADED");
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(6.0);

        MvcTestResult h = history(teacher, m, studentId);
        assertThat(TenantApi.<List<Object>>json(h, "$[*].source")).containsExactly("EXEMPT", "EXEMPT", "GRID");
        assertThat(TenantApi.<Object>json(h, "$[0].before.reason")).isEqualTo("Certificado médico");     // el motivo viejo queda
        assertThat(TenantApi.<Object>json(h, "$[0].after.exempt")).isEqualTo(false);
        assertThat(TenantApi.<Object>json(h, "$[0].after.reason")).isNull();
        assertThat(TenantApi.<Object>json(h, "$[1].reason")).isEqualTo("Certificado médico");
        assertThat(TenantApi.<Object>json(h, "$[1].after.points")).isEqualTo(6.0);
    }

    /** Una tarea exonerada no cuenta como 0 ni como pendiente: sale del total de esa persona (y solo de la suya). */
    @Test
    void exemptingAVirtualTaskTakesItOutOfThatStudentsTotal() {
        String done = assignment("Ensayo", 10, null);
        String missed = assignment("Informe", 10, null);
        String open = assignment("Proyecto", 10, null);
        submitAndGrade(student, done, studentId, "8");
        sql("UPDATE assignment_activity SET due_at = now() - interval '2 days' WHERE item_id = '" + missed + "'");
        MvcTestResult before = grid();
        assertThat(cell(before, studentId, missed, "state")).isEqualTo("MISSED");
        assertThat(rowValue(before, studentId, "official")).isEqualTo(4.0);           // 8 / 20
        assertThat(rowField(before, studentId, "official.pending")).isEqualTo(1);
        events.clear();

        MvcTestResult ex = exempt(teacher, "activityItemId", missed, studentId, true, "Viaje", 0);
        assertThat(ex).hasStatusOk();
        assertThat(TenantApi.<Object>json(ex, "$.ref")).isEqualTo(missed);
        assertThat(exempt(teacher, "activityItemId", open, studentId, true, "Viaje", 0)).hasStatusOk();

        MvcTestResult after = grid();
        assertThat(cell(after, studentId, missed, "state")).isEqualTo("EXEMPT");
        assertThat(cell(after, studentId, missed, "exemptReason")).isEqualTo("Viaje");
        assertThat(cell(after, studentId, missed, "version")).isEqualTo(1);
        assertThat(rowValue(after, studentId, "official")).isEqualTo(8.0);            // ni 0 ni pendiente
        assertThat(rowField(after, studentId, "official.pending")).isEqualTo(0);
        assertThat(rowField(after, studentId, "official.definitive")).isEqualTo(true);
        assertThat(rowValue(after, student2Id, "official")).isEqualTo(0.0);           // la otra persona sigue con su 0
        assertThat(count("gradebook_item")).isZero();                                  // exonerar no le da fila a la tarea
        assertThat(TenantApi.<List<Object>>json(history(teacher, missed, studentId), "$[*].source")).containsExactly("EXEMPT");
        assertThat(events.stream(GradebookPersonChanged.class).count()).isEqualTo(2);

    }

    /** Una tarea o un ítem de otro curso no se califican, exoneran ni consultan desde este: 404. */
    @Test
    void itemsOfAnotherCourseAreNotFound() {
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CEL2\",\"fullName\":\"Celdas 2\"}"), "$.id");
        String otherSection = TenantApi.json(api.post(admin, "/api/tenant/courses/" + other + "/sections", "{\"title\":\"Unidad\"}"), "$.id");
        MvcTestResult created = api.post(admin, "/api/tenant/courses/" + other + "/assignments/sections/" + otherSection,
                "{\"title\":\"Ajena\",\"instructions\":\"Escribe.\",\"acceptFiles\":false,\"acceptText\":true,\"acceptLink\":false,\"maxPoints\":10,\"dueAt\":null}");
        assertThat(created).hasStatus(201);
        String otherTask = TenantApi.json(created, "$.itemId");
        MvcTestResult item = api.post(admin, "/api/tenant/courses/" + other + "/gradebook/structure/items",
                "{\"categoryId\":null,\"source\":\"MANUAL\",\"name\":\"Ajeno\",\"maxPoints\":10}");
        assertThat(item).hasStatus(201);
        String otherManual = TenantApi.<List<String>>json(item, "$..items[?(@.name=='Ajeno')].id").get(0);
        manual(null, "Propio", 10);                    // este curso ya tiene libro

        assertThat(exempt(teacher, "activityItemId", otherTask, studentId, true, "Viaje", 0)).hasStatus(404);
        assertThat(exempt(teacher, "itemId", otherTask, studentId, true, "Viaje", 0)).hasStatus(404);
        assertThat(exempt(teacher, "itemId", otherManual, studentId, true, "Viaje", 0)).hasStatus(404);
        assertThat(grade(teacher, otherManual, studentId, "5", 0)).hasStatus(404);
        assertThat(history(teacher, otherManual, studentId)).hasStatus(404);
        assertThat(history(teacher, otherTask, studentId)).hasStatus(404);
        assertThat(count("gradebook_cell")).isZero();
    }

    @Test
    void aTaskWithARowIsExemptedByItsRowIdAndKeyedByTheTask() {
        String task = assignment("Ensayo", 10, null);
        MvcTestResult moved = api.put(teacher, structure() + "/items/" + task + "/move", "{\"categoryId\":null}");
        assertThat(moved).hasStatusOk();
        String rowId = TenantApi.<List<String>>json(moved, "$.root.items[?(@.activityItemId=='" + task + "')].id").get(0);
        assertThat(rowId).isNotEqualTo(task);

        MvcTestResult ex = exempt(teacher, "itemId", rowId, studentId, true, "Viaje", 0);
        assertThat(ex).hasStatusOk();
        assertThat(TenantApi.<Object>json(ex, "$.ref")).isEqualTo(task);
        assertThat(cell(grid(), studentId, task, "state")).isEqualTo("EXEMPT");
        assertThat(count("gradebook_cell WHERE activity_item_id = '" + task + "' AND item_id IS NULL")).isEqualTo(1);
        // la misma celda por la tarea: la versión ya es 1
        assertThat(exempt(teacher, "activityItemId", task, studentId, false, null, 1)).hasStatusOk();
        assertThat(cell(grid(), studentId, task, "state")).isEqualTo("PENDING");
        // el historial se pide igual por la fila o por la tarea
        assertThat(TenantApi.<List<Object>>json(history(teacher, rowId, studentId), "$[*].source")).containsExactly("EXEMPT", "EXEMPT");
        assertThat(TenantApi.<List<Object>>json(history(teacher, task, studentId), "$[*].source")).containsExactly("EXEMPT", "EXEMPT");
        assertThat(history(teacher, UUID.randomUUID().toString(), studentId)).hasStatus(404);
    }

    // ---- versión optimista (Review Focus 4)

    /** Ruling 21 revisado: vaciar no devuelve la versión a 0, así una pestaña con la versión de antes de vaciar no pisa lo nuevo. */
    @Test
    void aClearedCellKeepsCountingVersionsSoAStaleTabCannotOverwrite() {
        String m = manual(null, "Lección", 10);
        assertThat(grade(teacher, m, studentId, "8", 0)).hasStatusOk();                         // v1: la pestaña A ve 8@v1
        assertThat(TenantApi.<Object>json(grade(teacher, m, studentId, "null", 1), "$.version")).isEqualTo(2);
        assertThat(TenantApi.<Object>json(grade(teacher, m, studentId, "9", 2), "$.version")).isEqualTo(3);

        MvcTestResult stale = grade(teacher, m, studentId, "7", 1);                                // A escribe con su v1
        assertThat(stale).hasStatus(409);
        assertThat(TenantApi.<Object>json(stale, "$.code")).isEqualTo("GRADEBOOK_CONFLICT");
        assertThat(TenantApi.<Object>json(stale, "$.current.points")).isEqualTo(9.0);
        assertThat(TenantApi.<Object>json(stale, "$.current.version")).isEqualTo(3);
        assertThat(grade(teacher, m, studentId, "7", 0)).hasStatus(409);                          // tampoco «como si no existiera»
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(9.0);
    }

    /**
     * Dos primeras escrituras a la vez en la misma celda: la otra transacción la crea y aún no confirma; la petición espera en el índice
     * único, no inserta nada y responde 409 con el valor de la que ganó.
     */
    @Test
    void twoFirstWritesAtOnceLeaveOneWinnerAndA409WithItsValue() throws Exception {
        String m = manual(null, "Lección", 10);
        try (Connection winner = dataSource.getConnection()) {
            winner.setAutoCommit(false);
            int winnerPid;
            try (Statement st = winner.createStatement()) {
                try (var rs = st.executeQuery("SELECT pg_backend_pid()")) { rs.next(); winnerPid = rs.getInt(1); }
                st.execute("SELECT set_config('app.tenant_id', '" + t.tenantId() + "', true)");
                st.execute("INSERT INTO gradebook_cell (id, tenant_id, item_id, course_id, user_id, points, version) VALUES ('" + UUID.randomUUID() + "', '"
                        + t.tenantId() + "', '" + m + "', '" + courseId + "', '" + studentId + "', 5.00, 1)");
            }
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                Future<MvcTestResult> loser = pool.submit(() -> grade(teacher, m, studentId, "8", 0));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                while (!waitingOnACellInsert(winnerPid)) {
                    assertThat(loser.isDone()).as("the second write should wait for the first").isFalse();
                    assertThat(System.nanoTime()).as("the second write never reached the insert").isLessThan(deadline);
                    Thread.sleep(50);
                }
                winner.commit();
                MvcTestResult r = loser.get(20, TimeUnit.SECONDS);
                assertThat(r).hasStatus(409);
                assertThat(TenantApi.<Object>json(r, "$.code")).isEqualTo("GRADEBOOK_CONFLICT");
                assertThat(TenantApi.<Object>json(r, "$.current.points")).isEqualTo(5.0);
                assertThat(TenantApi.<Object>json(r, "$.current.version")).isEqualTo(1);
            } finally {
                pool.shutdownNow();
            }
        }
        assertThat(count("gradebook_cell WHERE item_id = '" + m + "'")).isEqualTo(1);
        assertThat(count("gradebook_cell_history WHERE ref = '" + m + "'")).isZero();
    }

    /** Una celda vaciada no está «en uso»: no impide borrar su categoría ni aplicar la plantilla. */
    @Test
    void anEmptiedCellDoesNotKeepItsCategoryOrTheTemplateFromChanging() {
        percentRoot();
        MvcTestResult cat = api.post(teacher, structure() + "/categories", "{\"parentId\":null,\"kind\":\"CATEGORY\",\"name\":\"Extra\",\"method\":\"SUM\"}");
        assertThat(cat).hasStatus(201);
        String extra = TenantApi.<List<String>>json(cat, "$..categories[?(@.name=='Extra')].id").get(0);
        String m = manual(extra, "Lección", 10);
        assertThat(grade(teacher, m, studentId, "5", 0)).hasStatusOk();
        assertThat(api.delete(teacher, structure() + "/categories/" + extra)).hasStatus(409).bodyJson().extractingPath("$.code")
                .isEqualTo("GRADEBOOK_CATEGORY_IN_USE");
        assertThat(grade(teacher, m, studentId, "null", 1)).hasStatusOk();
        assertThat(count("gradebook_cell WHERE item_id = '" + m + "'")).isEqualTo(1);           // la fila vaciada sigue
        assertThat(api.delete(teacher, structure() + "/categories/" + extra)).hasStatusOk();

        String task = assignment("Ensayo", 10, null);
        assertThat(exempt(teacher, "activityItemId", task, studentId, true, "Viaje", 0)).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/grading/template", "{\"editable\":true,\"nodes\":[{\"kind\":\"BLOCK\",\"name\":\"Trimestre 1\","
                + "\"method\":\"SUM\",\"weight\":100,\"children\":[]}]}")).hasStatusOk();
        assertThat(api.post(teacher, structure() + "/template/apply", "{}")).hasStatus(409).bodyJson().extractingPath("$.code")
                .isEqualTo("GRADEBOOK_TEMPLATE_NOT_APPLICABLE");
        assertThat(exempt(teacher, "activityItemId", task, studentId, false, null, 1)).hasStatusOk();
        assertThat(api.post(teacher, structure() + "/template/apply", "{}")).hasStatusOk();
        assertThat(cell(grid(), studentId, task, "state")).isEqualTo("PENDING");
        assertThat(cell(grid(), studentId, task, "version")).isEqualTo(2);
    }

    @Test
    void aStaleVersionIs409WithTheCurrentValue() {
        String m = manual(null, "Lección", 10);
        assertThat(grade(teacher, m, studentId, "8", 0)).hasStatusOk();

        MvcTestResult stale = grade(teacher, m, studentId, "5", 0);
        assertThat(stale).hasStatus(409);
        assertThat(TenantApi.<Object>json(stale, "$.code")).isEqualTo("GRADEBOOK_CONFLICT");
        assertThat(TenantApi.<Object>json(stale, "$.current.points")).isEqualTo(8.0);
        assertThat(TenantApi.<Object>json(stale, "$.current.label")).isNull();
        assertThat(TenantApi.<Object>json(stale, "$.current.exempt")).isEqualTo(false);
        assertThat(TenantApi.<Object>json(stale, "$.current.reason")).isNull();
        assertThat(TenantApi.<Object>json(stale, "$.current.version")).isEqualTo(1);
        // sin versión es la 0: tampoco pisa la nota
        assertThat(api.put(teacher, cells(), "{\"itemId\":\"%s\",\"userId\":\"%s\",\"points\":5}".formatted(m, studentId))).hasStatus(409);

        assertThat(exempt(teacher, "itemId", m, studentId, true, "Viaje", 1)).hasStatusOk();
        MvcTestResult staleExempt = exempt(teacher, "itemId", m, studentId, false, null, 1);
        assertThat(staleExempt).hasStatus(409);
        assertThat(TenantApi.<Object>json(staleExempt, "$.current.exempt")).isEqualTo(true);
        assertThat(TenantApi.<Object>json(staleExempt, "$.current.reason")).isEqualTo("Viaje");
        assertThat(TenantApi.<Object>json(staleExempt, "$.current.version")).isEqualTo(2);
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(8.0);
    }

    // ---- bloque cerrado

    @Test
    void aClosedBlockRefusesItsCellsAndItsTasks() {
        String t1 = block("Trimestre 1", "PERCENT", "2099-01-01", "2099-06-30");
        String t2 = block("Trimestre 2", "SUM", "2099-07-01", "2099-12-31");
        weights(null, w(t1, "50.00"), w(t2, "50.00"));
        String inner = TenantApi.<List<String>>json(api.post(teacher, structure() + "/categories",
                "{\"parentId\":\"%s\",\"kind\":\"CATEGORY\",\"name\":\"Formativa\",\"method\":\"SUM\"}".formatted(t1)),
                "$..categories[?(@.name=='Formativa')].id").get(0);
        weights(t1, w(inner, "100.00"));
        String inBlock = manual(inner, "Lección", 10);
        String open = manual(t2, "Abierta", 10);
        String task = assignment("De marzo", 10, Instant.parse("2099-03-01T12:00:00Z"));      // en T1 por su fecha, sin fila
        String later = assignment("De agosto", 10, Instant.parse("2099-08-01T12:00:00Z"));
        assertThat(grade(teacher, inBlock, studentId, "7", 0)).hasStatusOk();
        sql("UPDATE gradebook_category SET status = 'CLOSED', closed_at = now() WHERE id = '" + t1 + "'");
        photo(t1, studentId);                                                           // quien tiene foto del bloque (Ruling 44)

        closed(grade(teacher, inBlock, studentId, "9", 1));                             // un antecesor de su categoría está cerrado
        closed(exempt(teacher, "itemId", inBlock, studentId, true, "Viaje", 1));
        closed(exempt(teacher, "activityItemId", task, studentId, true, "Viaje", 0));
        assertThat(grade(teacher, open, studentId, "9", 0)).hasStatusOk();
        assertThat(exempt(teacher, "activityItemId", later, studentId, true, "Viaje", 0)).hasStatusOk();
        // la raíz cerrada cierra todo
        sql("UPDATE gradebook_category SET status = 'CLOSED', closed_at = now() WHERE kind = 'ROOT' AND course_id = '" + courseId + "'");
        photo(TenantApi.json(api.get(teacher, structure()), "$.root.id"), studentId);
        closed(grade(teacher, open, studentId, "8", 1));
        assertThat(count("gradebook_cell_history WHERE ref = '" + inBlock + "'")).isEqualTo(1);
    }

    /**
     * Ruling 44: quien no tiene foto de un bloque cerrado (se matriculó después del cierre, Ruling 16) sí se califica y exonera allí, para
     * que su nota pueda llegar a ser definitiva; quien tiene foto sigue bloqueado. Al cerrar el curso entra en la foto y queda bloqueada.
     */
    @Test
    void aLateEnrolleeWithoutAPhotoOfAClosedBlockMayBeGradedThere() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        weights(null, w(t1, "100.00"));
        String m = manual(t1, "Lección", 10);
        String task = assignment("De marzo", 10, Instant.parse("2099-03-01T12:00:00Z"));
        assertThat(grade(teacher, m, studentId, "7", 0)).hasStatusOk();
        assertThat(api.post(teacher, base() + "/gradebook/blocks/" + t1 + "/close", "{}")).hasStatusOk();
        closed(grade(teacher, m, studentId, "9", 1));
        closed(grade(teacher, m, student2Id, "9", 0));                                // su foto la dejó en 0
        closed(exempt(teacher, "activityItemId", task, student2Id, true, "Viaje", 0));

        String lateId = api.createUser(admin, "tardia");
        enrol(lateId, "student");
        events.clear();
        assertThat(grade(teacher, m, lateId, "9", 0)).hasStatusOk();
        assertThat(exempt(teacher, "activityItemId", task, lateId, true, "Viaje", 0)).hasStatusOk();
        assertThat(events.stream(cloud.aulasvirtuales.lms.gradebook.GradebookPersonChanged.class)).hasSize(2);
        assertThat(cell(grid(), lateId, m, "points")).isEqualTo(9.0);
        assertThat(cell(grid(), lateId, m, "closed")).isEqualTo(false);              // sin foto: se calcula en vivo

        assertThat(api.post(teacher, base() + "/gradebook/close", "{}")).hasStatusOk();
        closed(grade(teacher, m, lateId, "8", 1));
    }

    // ---- permisos

    @Test
    void aPersonOutsideTheGradersGroupsOrNotAStudentIs404() {
        String m = manual(null, "Lección", 10);
        String groupA = TenantApi.json(api.post(admin, base() + "/groups", "{\"name\":\"A\"}"), "$.id");
        String groupB = TenantApi.json(api.post(admin, base() + "/groups", "{\"name\":\"B\"}"), "$.id");
        String profeAId = api.createUser(admin, "profea");
        enrol(profeAId, "assistant");
        members(groupA, studentId, profeAId);
        members(groupB, student2Id);
        assertThat(api.put(admin, base() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        String profeA = api.login("profea", "ClaveUser123");

        assertThat(grade(profeA, m, studentId, "8", 0)).hasStatusOk();
        assertThat(grade(profeA, m, student2Id, "8", 0)).hasStatus(404);
        assertThat(exempt(profeA, "itemId", m, student2Id, true, "Viaje", 0)).hasStatus(404);
        assertThat(history(profeA, m, student2Id)).hasStatus(404);
        assertThat(history(profeA, m, studentId)).hasStatusOk();
        assertThat(grade(teacher, m, student2Id, "8", 0)).hasStatusOk();                 // sin restricción ve a todos
        // quien no es estudiante del curso (en ningún estado), aunque lo vea
        assertThat(grade(teacher, m, teacherId, "8", 0)).hasStatus(404);
        assertThat(grade(teacher, m, UUID.randomUUID().toString(), "8", 0)).hasStatus(404);
        // una matrícula suspendida sigue siendo calificable
        suspend(student2Id);
        assertThat(grade(teacher, m, student2Id, "9", 1)).hasStatusOk();
    }

    @Test
    void viewAllWithoutGradingReadsHistoryButNeverWrites() {
        String m = manual(null, "Lección", 10);
        assertThat(grade(teacher, m, studentId, "8", 0)).hasStatusOk();
        String coordId = api.createUser(admin, "coordina");
        grantAtCourse(coordId, "grades:viewall");
        String coord = api.login("coordina", "ClaveUser123");

        assertThat(grade(coord, m, studentId, "9", 1)).hasStatus(403);
        assertThat(exempt(coord, "itemId", m, studentId, true, "Viaje", 1)).hasStatus(403);
        assertThat(history(coord, m, studentId)).hasStatusOk();
        assertThat(grade(student, m, studentId, "9", 1)).hasStatus(403);
        assertThat(history(student, m, studentId)).hasStatus(403);
        invalid(api.get(teacher, cells() + "/history?userId=" + studentId), "ref", "required");
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(8.0);
    }

    @Test
    void aClosedPeriodMakesCellWritesReadOnly() {
        String m = manual(null, "Lección", 10);
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, base(), "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();

        assertThat(grade(teacher, m, studentId, "8", 0)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
        assertThat(exempt(teacher, "itemId", m, studentId, true, "Viaje", 0)).hasStatus(409).bodyJson().extractingPath("$.code")
                .isEqualTo("COURSE_READ_ONLY");
        assertThat(history(teacher, m, studentId)).hasStatusOk();
    }

    // ---- ayudas

    String base() { return "/api/tenant/courses/" + courseId; }

    String structure() { return base() + "/gradebook/structure"; }

    String cells() { return base() + "/gradebook/cells"; }

    MvcTestResult grid() { return api.get(teacher, base() + "/gradebook"); }

    MvcTestResult grade(String token, String itemId, String userId, String points, long version) {
        return api.put(token, cells(), "{\"itemId\":\"%s\",\"userId\":\"%s\",\"points\":%s,\"version\":%d}".formatted(itemId, userId, points, version));
    }

    MvcTestResult label(String token, String itemId, String userId, String label, long version) {
        return api.put(token, cells(), "{\"itemId\":\"%s\",\"userId\":\"%s\",\"label\":\"%s\",\"version\":%d}".formatted(itemId, userId, label, version));
    }

    MvcTestResult exempt(String token, String key, String id, String userId, boolean exempt, String reason, long version) {
        return api.put(token, cells() + "/exempt", "{\"%s\":\"%s\",\"userId\":\"%s\",\"exempt\":%s,\"reason\":%s,\"version\":%d}"
                .formatted(key, id, userId, exempt, reason == null ? "null" : "\"" + reason + "\"", version));
    }

    MvcTestResult history(String token, String ref, String userId) {
        return api.get(token, cells() + "/history?ref=" + ref + "&userId=" + userId);
    }

    static void invalid(MvcTestResult r, String field, String reason) {
        assertThat(r).hasStatus(422);
        assertThat(TenantApi.<Object>json(r, "$.errors[0].field")).isEqualTo(field);
        assertThat(TenantApi.<Object>json(r, "$.errors[0].reason")).isEqualTo(reason);
    }

    static void closed(MvcTestResult r) {
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_BLOCK_CLOSED");
    }

    void enrol(String userId, String role) {
        assertThat(api.post(admin, base() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    void suspend(String userId) {
        var participants = api.get(admin, base() + "/participants?size=200");
        String enrolmentId = TenantApi.<List<String>>json(participants, "$.content[?(@.user.id=='%s')].enrollmentId".formatted(userId)).get(0);
        assertThat(api.patch(admin, base() + "/enrollments/" + enrolmentId, "{\"suspended\":true}")).hasStatusOk();
    }

    void members(String group, String... userIds) {
        assertThat(api.post(admin, base() + "/groups/" + group + "/members", "{\"userIds\":[\"" + String.join("\",\"", userIds) + "\"]}")).hasStatusOk();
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

    void submitAndGrade(String token, String task, String userId, String points) {
        assertThat(api.put(token, base() + "/assignments/" + task + "/submission", "{\"text\":\"listo\",\"linkUrl\":null,\"assetIds\":[]}")).hasStatusOk();
        assertThat(api.put(teacher, base() + "/assignments/" + task + "/submissions/" + userId + "/grade", "{\"points\":" + points + "}")).hasStatusOk();
    }

    /** Crea un ítem manual y devuelve el id de su fila. */
    String manual(String categoryId, String name, int max) {
        MvcTestResult r = api.post(teacher, structure() + "/items", "{\"categoryId\":%s,\"source\":\"MANUAL\",\"name\":\"%s\",\"maxPoints\":%d}"
                .formatted(categoryId == null ? "null" : "\"" + categoryId + "\"", name, max));
        assertThat(r).hasStatus(201);
        return TenantApi.<List<String>>json(r, "$..items[?(@.name=='" + name + "')].id").get(0);
    }

    String qualitative(String categoryId, String name, String... labels) {
        MvcTestResult r = api.post(teacher, structure() + "/items", "{\"categoryId\":%s,\"source\":\"QUALITATIVE\",\"name\":\"%s\",\"labels\":[\"%s\"]}"
                .formatted(categoryId == null ? "null" : "\"" + categoryId + "\"", name, String.join("\",\"", labels)));
        assertThat(r).hasStatus(201);
        return TenantApi.<List<String>>json(r, "$..items[?(@.name=='" + name + "')].id").get(0);
    }

    void percentRoot() {
        if (!"PERCENT".equals(TenantApi.json(api.get(teacher, structure()), "$.root.method"))) {
            String root = TenantApi.json(api.get(teacher, structure()), "$.root.id");
            assertThat(api.put(teacher, structure() + "/categories/" + root, "{\"name\":\"Celdas 1\",\"method\":\"PERCENT\"}")).hasStatusOk();
        }
    }

    /** ¿Hay una sesión esperando un bloqueo en un INSERT de celdas? (la segunda escritura, detenida en el índice único) */
    /** Alguna sesión de esta base espera, en un INSERT de celda, justo a la transacción {@code winnerPid} (no a otra prueba ni a otra base). */
    boolean waitingOnACellInsert(int winnerPid) {
        Integer n = new JdbcTemplate(dataSource).queryForObject("""
                SELECT count(*) FROM pg_stat_activity
                WHERE datname = current_database() AND wait_event_type = 'Lock' AND ? = ANY(pg_blocking_pids(pid))
                  AND query ILIKE '%INSERT INTO gradebook_cell %'""", Integer.class, winnerPid);
        return n != null && n > 0;
    }

    String block(String name, String method, String startsOn, String endsOn) {
        percentRoot();
        MvcTestResult r = api.post(teacher, structure() + "/categories",
                "{\"parentId\":null,\"kind\":\"BLOCK\",\"name\":\"%s\",\"method\":\"%s\",\"startsOn\":\"%s\",\"endsOn\":\"%s\"}"
                        .formatted(name, method, startsOn, endsOn));
        assertThat(r).hasStatus(201);
        return TenantApi.<List<String>>json(r, "$..categories[?(@.name=='" + name + "')].id").get(0);
    }

    static String w(String id, String weight) { return "{\"id\":\"%s\",\"weight\":%s}".formatted(id, weight); }

    void weights(String parentId, String... entries) {
        assertThat(api.put(teacher, structure() + "/weights", "{\"parentId\":%s,\"weights\":[%s]}"
                .formatted(parentId == null ? "null" : "\"" + parentId + "\"", String.join(",", entries)))).hasStatusOk();
    }

    /** Rol a medida con solo esa capacidad, asignado en el nodo del curso. */
    void grantAtCourse(String userId, String capability) {
        tenantSql(j -> {
            UUID role = UUID.randomUUID();
            j.update("INSERT INTO role (id, tenant_id, code, name) VALUES (?, ?, 'solo_lectura', 'Solo lectura')", role, t.tenantId());
            j.update("INSERT INTO role_capability (id, tenant_id, role_id, capability_code, node_id, permission) "
                    + "SELECT gen_random_uuid(), ?, ?, ?, node_id, 1 FROM course WHERE id = ?::uuid", t.tenantId(), role, capability, courseId);
            j.update("INSERT INTO role_assignment (id, tenant_id, user_id, role_id, node_id) "
                    + "SELECT gen_random_uuid(), ?, ?::uuid, ?, node_id FROM course WHERE id = ?::uuid", t.tenantId(), userId, role, courseId);
        });
    }

    static Object rowValue(MvcTestResult r, String userId, String which) { return rowField(r, userId, which + ".value"); }

    static Object rowField(MvcTestResult r, String userId, String path) {
        assertThat(r).hasStatusOk();
        List<Object> v = TenantApi.json(r, "$.rows[?(@.userId=='" + userId + "')]." + path);
        return v.isEmpty() ? null : v.get(0);
    }

    static Object cell(MvcTestResult r, String userId, String ref, String field) {
        assertThat(r).hasStatusOk();
        List<Object> v = TenantApi.json(r, "$.rows[?(@.userId=='" + userId + "')].cells['" + ref + "']." + field);
        return v.isEmpty() ? null : v.get(0);
    }

    int count(String fromAndWhere) {
        int[] n = new int[1];
        tenantSql(j -> n[0] = j.queryForObject("SELECT count(*) FROM " + fromAndWhere, Integer.class));
        return n[0];
    }

    void sql(String statement) { tenantSql(j -> j.execute(statement)); }

    /** Una foto (vacía) de la categoría cerrada para la persona, como la deja el cierre. */
    void photo(String categoryId, String userId) {
        sql("INSERT INTO gradebook_snapshot(id, tenant_id, category_id, user_id, cells, totals) VALUES ('" + UUID.randomUUID() + "', '" + t.tenantId()
                + "', '" + categoryId + "', '" + userId + "', '{}', '{}')");
    }

    void tenantSql(Consumer<JdbcTemplate> work) {
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(st -> {
            var jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("SELECT set_config('app.tenant_id', '" + t.tenantId() + "', true)");
            work.accept(jdbc);
        });
    }
}
