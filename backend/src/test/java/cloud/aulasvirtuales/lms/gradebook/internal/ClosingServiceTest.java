package cloud.aulasvirtuales.lms.gradebook.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.gradebook.CourseGradebook;
import cloud.aulasvirtuales.lms.gradebook.CourseGradebook.OfficialGrade;
import cloud.aulasvirtuales.lms.gradebook.GradebookPersonChanged;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import cloud.aulasvirtuales.lms.grading.ActivityGrades;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Cerrar y reabrir bloques, el curso y un bloque en todos los cursos de un periodo (spec frente E §6): vista previa, entregas sin calificar
 * y porcentajes que no suman 100 que impiden cerrar, la foto por persona (pendientes → 0 solo en la foto) que manda en la lectura, tareas
 * fijadas al cerrar, tareas que llegan después (Ruling 24), reabrir con motivo e historial, y que nada de esto publica
 * {@link GradebookPersonChanged}.
 */
@RecordApplicationEvents
class ClosingServiceTest extends AbstractIntegrationTest {

    static final Instant MARCH = Instant.parse("2099-03-01T12:00:00Z");
    static final Instant AUGUST = Instant.parse("2099-08-01T12:00:00Z");

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired ApplicationEvents events;
    @Autowired PlatformTransactionManager txManager;
    @Autowired CourseGradebook gradebook;
    @MockitoSpyBean ClosingStore closingStore;
    @MockitoSpyBean ActivityGrades activityGrades;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin, teacher, student, student2;
    String courseId, sectionId, teacherId, studentId, student2Id;

    @BeforeEach
    void seed() {
        t = fixtures.provision("gbclose");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CIE1\",\"fullName\":\"Cierre 1\"}"), "$.id");
        teacherId = api.createUser(admin, "profe");
        studentId = api.createUser(admin, "alumna");
        student2Id = api.createUser(admin, "alumno2");
        enrol(courseId, teacherId, "teacher");
        enrol(courseId, studentId, "student");
        enrol(courseId, student2Id, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        student2 = api.login("alumno2", "ClaveUser123");
        sectionId = section(teacher, courseId);
    }

    // ---- vista previa

    @Test
    void thePreviewListsTheCellsThatWillCountZeroAndTheUngradedSubmissions() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        String t2 = block("Trimestre 2", "SUM", "2099-07-01", "2099-12-31");
        weights(null, w(t1, "50.00"), w(t2, "50.00"));
        String m = manual(t1, "Lección", 10);
        assertThat(grade(teacher, m, studentId, "8", 0)).hasStatusOk();
        String task = assignment("Ensayo", 10, MARCH);
        submit(student2, task);
        String later = assignment("De agosto", 10, AUGUST);

        MvcTestResult p = api.get(teacher, blocks(t1) + "/close-preview");
        assertThat(p).hasStatusOk();
        assertThat(TenantApi.<Object>json(p, "$.students")).isEqualTo(2);
        assertThat(TenantApi.<List<String>>json(p, "$.ungraded[*].userId")).containsExactly(student2Id);
        assertThat(TenantApi.<List<String>>json(p, "$.ungraded[*].activityItemId")).containsExactly(task);
        assertThat(TenantApi.<List<String>>json(p, "$.ungraded[*].title")).containsExactly("Ensayo");
        // la lección de alumno2 y el ensayo de alumna, que no entregó, contarán 0; nada del Trimestre 2
        assertThat(TenantApi.<List<String>>json(p, "$.zeroCells[?(@.userId=='" + student2Id + "')].ref")).containsExactly(m);
        assertThat(TenantApi.<List<String>>json(p, "$.zeroCells[?(@.userId=='" + studentId + "')].ref")).containsExactly(task);
        assertThat(TenantApi.<List<String>>json(p, "$.zeroCells[*].ref")).doesNotContain(later);
        assertThat(TenantApi.<List<Object>>json(p, "$.weights")).isEmpty();
        // la vista previa no escribe nada
        assertThat(status(t1)).isEqualTo("OPEN");
        assertThat(count("gradebook_snapshot")).isZero();
        assertThat(api.get(student, blocks(t1) + "/close-preview")).hasStatus(403);
    }

    // ---- entregas sin calificar y porcentajes que no suman 100 impiden cerrar

    @Test
    void closingWithUngradedSubmissionsIsRefusedWithTheList() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        weights(null, w(t1, "100.00"));
        String task = assignment("Ensayo", 10, MARCH);
        submit(student2, task);

        MvcTestResult r = close(t1);
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_UNGRADED_SUBMISSIONS");
        assertThat(TenantApi.<List<String>>json(r, "$.ungraded[*].userId")).containsExactly(student2Id);
        assertThat(TenantApi.<List<String>>json(r, "$.ungraded[*].activityItemId")).containsExactly(task);
        assertThat(TenantApi.<List<String>>json(r, "$.ungraded[*].name")).containsExactly("Usuario alumno2");
        assertThat(TenantApi.<List<Object>>json(r, "$.weights")).isEmpty();
        assertThat(status(t1)).isEqualTo("OPEN");
        assertThat(count("gradebook_snapshot")).isZero();
        assertThat(count("gradebook_item WHERE activity_item_id = '" + task + "'")).isZero();      // nada fijado: todo vuelve atrás

        assertThat(api.put(teacher, base() + "/assignments/" + task + "/submissions/" + student2Id + "/grade", "{\"points\":7}")).hasStatusOk();
        assertThat(close(t1)).hasStatusOk();
    }

    @Test
    void weightsThatDoNotSum100BlockTheClose() {
        String t1 = block("Trimestre 1", "PERCENT", "2099-01-01", "2099-06-30");
        weights(null, w(t1, "100.00"));
        String m1 = manual(t1, "Lección", 10);
        String m2 = manual(t1, "Prueba", 10);
        weights(t1, w(m1, "60.00"), w(m2, "40.00"));
        // la fila desaparece sin pasar por la estructura (como la cascada de una tarea borrada) y deja el 60 %
        sql("DELETE FROM gradebook_item WHERE id = '" + m2 + "'");
        String task = assignment("Ensayo", 10, MARCH);
        submit(student2, task);

        MvcTestResult r = close(t1);
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_WEIGHTS_INCOMPLETE");
        assertThat(TenantApi.<List<String>>json(r, "$.weights[*].categoryId")).containsExactly(t1);
        assertThat(TenantApi.<List<Object>>json(r, "$.weights[*].sum")).containsExactly(60.0);
        // con las dos barreras a la vez, el 409 trae también las entregas sin calificar
        assertThat(TenantApi.<List<String>>json(r, "$.ungraded[*].activityItemId")).containsExactly(task);
        assertThat(TenantApi.<List<String>>json(api.get(teacher, blocks(t1) + "/close-preview"), "$.weights[*].categoryId")).containsExactly(t1);
        assertThat(status(t1)).isEqualTo("OPEN");
    }

    // ---- actividades todavía abiertas para alguien (cuestionarios: aquí una tarea con la columna cambiada, como la daría su fuente)

    @Test
    void refusesToCloseWithAnOpenActivity() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        String t2 = block("Trimestre 2", "SUM", "2099-07-01", "2099-12-31");
        weights(null, w(t1, "50.00"), w(t2, "50.00"));
        String open = assignment("Cuestionario", 10, MARCH);
        String later = assignment("De agosto", 10, AUGUST);                 // abierta también, pero en el otro bloque
        Instant until = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        tweakColumns(c -> c.itemId().toString().equals(open) || c.itemId().toString().equals(later) ? withOpenUntil(c, until) : c);

        MvcTestResult preview = api.get(teacher, blocks(t1) + "/close-preview");
        assertThat(TenantApi.<List<String>>json(preview, "$.open[*].activityItemId")).containsExactly(open);
        assertThat(TenantApi.<List<String>>json(preview, "$.open[*].title")).containsExactly("Cuestionario");

        MvcTestResult r = close(t1);
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_OPEN_ACTIVITIES");
        assertThat(TenantApi.<List<String>>json(r, "$.open[*].activityItemId")).containsExactly(open);
        assertThat(TenantApi.<List<String>>json(r, "$.open[*].title")).containsExactly("Cuestionario");
        assertThat(Instant.parse(TenantApi.<String>json(r, "$.open[0].until"))).isEqualTo(until);
        assertThat(TenantApi.<List<Object>>json(r, "$.ungraded")).isEmpty();
        assertThat(TenantApi.<List<Object>>json(r, "$.weights")).isEmpty();
        assertThat(status(t1)).isEqualTo("OPEN");
        assertThat(count("gradebook_snapshot")).isZero();
        assertThat(count("gradebook_item WHERE activity_item_id = '" + open + "'")).isZero();

        tweakColumns(UnaryOperator.identity());                                // ya cerró para todos: se cierra
        assertThat(TenantApi.<List<Object>>json(api.get(teacher, blocks(t1) + "/close-preview"), "$.open")).isEmpty();
        assertThat(close(t1)).hasStatusOk();
    }

    @Test
    void hiddenMarksColumnIsOutOfTheOfficialViewAndTheSnapshotForStudents() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        weights(null, w(t1, "100.00"));
        String hidden = assignment("Cuestionario", 10, MARCH);
        String m = manual(t1, "Lección", 10);
        publish(m);
        submitAndGrade(student, hidden, studentId, "8");
        assertThat(grade(teacher, m, studentId, "6", 0)).hasStatusOk();
        tweakColumns(c -> c.itemId().toString().equals(hidden) ? withHiddenMarks(c) : c);

        MvcTestResult g = grid();
        assertThat(TenantApi.<List<String>>json(g, "$.columns[?(@.ref=='" + hidden + "')].kind")).containsExactly("ASSIGNMENT");
        assertThat(TenantApi.<List<Object>>json(g, "$.columns[?(@.ref=='" + hidden + "')].marksVisible")).containsExactly(false);
        assertThat(TenantApi.<List<Object>>json(g, "$.columns[?(@.ref=='" + m + "')].marksVisible")).containsExactly(true);
        assertThat(rowCategory(g, studentId, t1)).isEqualTo(6.0);                   // oficial: solo la lección
        assertThat(TenantApi.<List<Object>>json(g, "$.rows[?(@.userId=='" + studentId + "')].categories['" + t1 + "'].preview.value"))
                .containsExactly(7.0);                                                // el docente la ve: (8 + 6) / 20
        MvcTestResult mine = api.get(student, me());
        assertThat(TenantApi.<List<String>>json(mine, "$.root.categories[?(@.id=='" + t1 + "')].items[*].ref")).containsExactly(m);
        assertThat(TenantApi.<Object>json(mine, "$.official.value")).isEqualTo(6.0);

        assertThat(close(t1)).hasStatusOk();
        assertThat(snap(t1, studentId, "cells", hidden, "forStudents")).isEqualTo("false");
        assertThat(snap(t1, studentId, "cells", m, "forStudents")).isEqualTo("true");
        assertThat(new BigDecimal(snap(t1, studentId, "totals", t1, "official", "ratio"))).isEqualByComparingTo("0.6");
        assertThat(new BigDecimal(snap(t1, studentId, "totals", t1, "preview", "ratio"))).isEqualByComparingTo("0.7");
        assertThat(rowCategory(grid(), studentId, t1)).isEqualTo(6.0);
        assertThat(TenantApi.<Object>json(api.get(student, me()), "$.official.value")).isEqualTo(6.0);
    }

    // ---- la foto: pendientes → 0 solo en ella, manda en la lectura, fija las tareas y no publica nada

    @Test
    void closingSavesASnapshotPerPersonThatTheReadingUses() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        String t2 = block("Trimestre 2", "SUM", "2099-07-01", "2099-12-31");
        weights(null, w(t1, "50.00"), w(t2, "50.00"));
        String task = assignment("Ensayo", 10, MARCH);
        String later = assignment("De agosto", 10, AUGUST);
        String m = manual(t1, "Lección", 10);
        publish(m);
        submitAndGrade(student, task, studentId, "8");
        assertThat(grade(teacher, m, studentId, "6", 0)).hasStatusOk();
        submitAndGrade(student, later, studentId, "6");
        events.clear();

        MvcTestResult r = close(t1);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Object>json(r, "$.status")).isEqualTo("CLOSED");
        assertThat(TenantApi.<Object>json(r, "$.snapshots")).isEqualTo(2);
        assertThat(TenantApi.<Object>json(r, "$.missedCells")).isEqualTo(2);
        assertThat(status(t1)).isEqualTo("CLOSED");
        assertThat(count("gradebook_category WHERE id = '" + t1 + "' AND closed_by = '" + teacherId + "' AND closed_at IS NOT NULL")).isEqualTo(1);
        assertThat(count("gradebook_snapshot WHERE category_id = '" + t1 + "'")).isEqualTo(2);

        // alumno2 no entregó ni tiene nota en la lección: 0 en la foto, y la tarea no se toca
        assertThat(snap(t1, student2Id, "cells", task, "state")).isEqualTo("MISSED");
        assertThat(snap(t1, student2Id, "cells", m, "state")).isEqualTo("MISSED");
        assertThat(snap(t1, studentId, "cells", task, "state")).isEqualTo("GRADED");
        assertThat(new BigDecimal(snap(t1, studentId, "cells", task, "points"))).isEqualByComparingTo("8");
        assertThat(new BigDecimal(snap(t1, studentId, "cells", task, "max"))).isEqualByComparingTo("10");
        assertThat(count("assignment_submission WHERE user_id = '" + student2Id + "'")).isZero();

        MvcTestResult g = grid();
        assertThat(rowCategory(g, studentId, t1)).isEqualTo(7.0);                   // (8 + 6) / 20
        assertThat(rowCategory(g, student2Id, t1)).isEqualTo(0.0);
        assertThat(cell(g, student2Id, task, "state")).isEqualTo("MISSED");
        assertThat(cell(g, student2Id, task, "closed")).isEqualTo(true);
        assertThat(cell(g, student2Id, m, "state")).isEqualTo("MISSED");
        assertThat(rowValue(g, studentId, "official")).isEqualTo(6.5);              // (0.7 + 0.6) / 2
        assertThat(TenantApi.<Object>json(api.get(student, me()), "$.official.value")).isEqualTo(6.5);

        // las tareas del bloque quedan fijadas en él; las del otro bloque no
        assertThat(count("gradebook_item WHERE activity_item_id = '" + task + "' AND category_id = '" + t1 + "'")).isEqualTo(1);
        assertThat(count("gradebook_item WHERE activity_item_id = '" + later + "'")).isZero();

        // historial de cierre en cada celda, con lo que quedó en la foto
        MvcTestResult h = api.get(teacher, base() + "/gradebook/cells/history?ref=" + m + "&userId=" + student2Id);
        assertThat(TenantApi.<List<String>>json(h, "$[*].source")).containsExactly("CLOSE");
        assertThat(TenantApi.<Object>json(h, "$[0].before.state")).isEqualTo("PENDING");
        assertThat(TenantApi.<Object>json(h, "$[0].after.state")).isEqualTo("MISSED");

        // cerrado: no se vuelve a cerrar, ni se califica en él
        assertThat(close(t1)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_BLOCK_CLOSED");
        assertThat(grade(teacher, m, student2Id, "5", 0)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_BLOCK_CLOSED");
        assertThat(events.stream(GradebookPersonChanged.class)).isEmpty();
    }

    @Test
    void anEmptyCellRowBecomesMissedInTheSnapshot() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        weights(null, w(t1, "100.00"));
        String m = manual(t1, "Lección", 10);
        assertThat(grade(teacher, m, studentId, "8", 0)).hasStatusOk();
        assertThat(grade(teacher, m, studentId, "null", 1)).hasStatusOk();          // vaciada: la fila sigue, sin nada
        assertThat(count("gradebook_cell WHERE item_id = '" + m + "' AND user_id = '" + studentId + "'")).isEqualTo(1);

        assertThat(close(t1)).hasStatusOk();
        assertThat(snap(t1, studentId, "cells", m, "state")).isEqualTo("MISSED");
        assertThat(snap(t1, studentId, "cells", m, "points")).isNull();
        MvcTestResult g = grid();
        assertThat(cell(g, studentId, m, "state")).isEqualTo("MISSED");
        assertThat(TenantApi.<List<Object>>json(g, "$.rows[?(@.userId=='" + studentId + "')].categories['" + t1 + "'].preview.value")).containsExactly(0.0);
    }

    @Test
    void aSuspendedOrExpiredStudentGetsASnapshot() {
        String student3Id = api.createUser(admin, "alumno3");
        enrol(courseId, student3Id, "student");
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        weights(null, w(t1, "100.00"));
        manual(t1, "Lección", 10);
        suspend(student2Id);
        sql("UPDATE enrollment SET starts_at = now() - interval '10 days', ends_at = now() - interval '1 day' WHERE user_id = '" + student3Id + "'");
        assertThat(TenantApi.<List<String>>json(grid(), "$.rows[*].enrolment")).contains("SUSPENDED", "EXPIRED");

        assertThat(close(t1)).hasStatusOk();
        assertThat(count("gradebook_snapshot WHERE user_id = '" + student2Id + "'")).isEqualTo(1);
        assertThat(count("gradebook_snapshot WHERE user_id = '" + student3Id + "'")).isEqualTo(1);
        assertThat(count("gradebook_snapshot WHERE user_id = '" + studentId + "'")).isEqualTo(1);
    }

    @Test
    void closingABlockWithNestedCategoriesSnapshotsTheirTotalsInTheDocumentedFormat() {
        String t1 = block("Trimestre 1", "PERCENT", "2099-01-01", "2099-06-30");
        weights(null, w(t1, "100.00"));
        String c1 = category(t1, "Formativa", "SUM");
        String c2 = category(t1, "Sumativa", "SUM");
        weights(t1, w(c1, "70.00"), w(c2, "30.00"));
        String m1 = manual(c1, "Lección", 10);
        String m2 = manual(c2, "Examen", 20);
        String q = qualitative(c1, "Actitud", "A", "B");
        publish(m1);                                            // el examen sigue oculto: solo en la vista previa
        assertThat(grade(teacher, m1, studentId, "8", 0)).hasStatusOk();
        assertThat(grade(teacher, m2, studentId, "10", 0)).hasStatusOk();
        assertThat(api.put(teacher, base() + "/gradebook/cells", "{\"itemId\":\"%s\",\"userId\":\"%s\",\"label\":\"B\",\"version\":0}"
                .formatted(q, studentId))).hasStatusOk();

        assertThat(close(t1)).hasStatusOk();
        // totals: el bloque y cada categoría bajo él, oficial y vista previa
        assertThat(new BigDecimal(snap(t1, studentId, "totals", c1, "official", "ratio"))).isEqualByComparingTo("0.8");
        assertThat(snap(t1, studentId, "totals", c1, "official", "definitive")).isEqualTo("true");
        assertThat(snap(t1, studentId, "totals", c1, "official", "pending")).isEqualTo("0");
        assertThat(snap(t1, studentId, "totals", c2, "official", "ratio")).isNull();                 // nada publicado: sin nota
        assertThat(new BigDecimal(snap(t1, studentId, "totals", c2, "preview", "ratio"))).isEqualByComparingTo("0.5");
        assertThat(new BigDecimal(snap(t1, studentId, "totals", t1, "official", "ratio"))).isEqualByComparingTo("0.8");
        assertThat(new BigDecimal(snap(t1, studentId, "totals", t1, "preview", "ratio"))).isEqualByComparingTo("0.71");   // 0.7·0.8 + 0.3·0.5
        // cells: por ref, con estado, puntos, máximo, etiqueta y motivo
        assertThat(snap(t1, studentId, "cells", m1, "state")).isEqualTo("GRADED");
        assertThat(new BigDecimal(snap(t1, studentId, "cells", m1, "points"))).isEqualByComparingTo("8");
        assertThat(new BigDecimal(snap(t1, studentId, "cells", m1, "max"))).isEqualByComparingTo("10");
        assertThat(snap(t1, studentId, "cells", q, "label")).isEqualTo("B");
        assertThat(snap(t1, student2Id, "cells", q, "state")).isEqualTo("PENDING");                 // un cualitativo vacío no vale 0
        assertThat(snap(t1, studentId, "cells", m1, "exemptReason")).isNull();
        assertThat(snap(t1, studentId, "cells", m1, "forStudents")).isEqualTo("true");
        assertThat(snap(t1, studentId, "cells", m2, "forStudents")).isEqualTo("false");
        // Minor 7: cada total lleva lo que valía en su padre al cerrar
        assertThat(new BigDecimal(snap(t1, studentId, "totals", c1, "preview", "effectiveWeight"))).isEqualByComparingTo("70");
        assertThat(new BigDecimal(snap(t1, studentId, "totals", c1, "official", "effectiveWeight"))).isEqualByComparingTo("100");
        MvcTestResult mine = api.get(student, me());
        List<Object> shown = TenantApi.json(mine, "$.root.categories[0].categories[?(@.id=='" + c1 + "')].effectiveWeight");
        assertThat(shown).hasSize(1);
        assertThat(new BigDecimal(String.valueOf(shown.get(0)))).isEqualByComparingTo("100");

        MvcTestResult g = grid();
        assertThat(rowCategory(g, studentId, t1)).isEqualTo(8.0);
        assertThat(TenantApi.<List<Object>>json(g, "$.rows[?(@.userId=='" + studentId + "')].categories['" + t1 + "'].preview.value")).containsExactly(7.1);
        assertThat(TenantApi.<List<Object>>json(g, "$.rows[?(@.userId=='" + studentId + "')].categories['" + c2 + "'].preview.value")).containsExactly(5.0);
    }

    // ---- después del cierre: cambios marcados, reabrir con motivo y volver a cerrar

    @Test
    void aTaskGradedAfterTheCloseIsFlaggedAndReopeningAndClosingAgainPicksItUp() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        weights(null, w(t1, "100.00"));
        String task = assignment("Ensayo", 10, MARCH);
        submitAndGrade(student, task, studentId, "8");
        assertThat(close(t1)).hasStatusOk();

        assertThat(api.put(teacher, base() + "/assignments/" + task + "/submissions/" + studentId + "/grade", "{\"points\":5}")).hasStatusOk();
        submitAndGrade(student2, task, student2Id, "9");
        MvcTestResult changed = grid();
        assertThat(cell(changed, studentId, task, "points")).isEqualTo(8.0);
        assertThat(cell(changed, studentId, task, "changedAfterClose")).isEqualTo(true);
        assertThat(cell(changed, student2Id, task, "state")).isEqualTo("MISSED");
        assertThat(cell(changed, student2Id, task, "changedAfterClose")).isEqualTo(true);
        assertThat(rowCategory(changed, studentId, t1)).isEqualTo(8.0);
        assertThat(rowCategory(changed, student2Id, t1)).isEqualTo(0.0);
        events.clear();

        // reabrir exige un motivo de 1 a 500 caracteres
        invalid(reopen(t1, null), "reason", "required");
        invalid(reopen(t1, "   "), "reason", "required");
        invalid(reopen(t1, "x".repeat(501)), "reason", "too_long");
        assertThat(status(t1)).isEqualTo("CLOSED");

        MvcTestResult opened = reopen(t1, "Corrección de notas");
        assertThat(opened).hasStatusOk();
        assertThat(TenantApi.<Object>json(opened, "$.status")).isEqualTo("OPEN");
        assertThat(status(t1)).isEqualTo("OPEN");
        assertThat(count("gradebook_snapshot")).isZero();
        assertThat(count("gradebook_category WHERE id = '" + t1 + "' AND closed_at IS NULL AND closed_by IS NULL")).isEqualTo(1);
        MvcTestResult h = api.get(teacher, base() + "/gradebook/cells/history?ref=" + task + "&userId=" + studentId);
        assertThat(TenantApi.<List<String>>json(h, "$[*].source")).containsExactly("REOPEN", "CLOSE");
        assertThat(TenantApi.<Object>json(h, "$[0].reason")).isEqualTo("Corrección de notas");
        assertThat(TenantApi.<Object>json(h, "$[0].before.points")).isEqualTo(8.0);
        assertThat(TenantApi.<Object>json(h, "$[0].after.points")).isEqualTo(5.0);
        MvcTestResult live = grid();
        assertThat(cell(live, studentId, task, "points")).isEqualTo(5.0);
        assertThat(cell(live, studentId, task, "closed")).isEqualTo(false);
        assertThat(reopen(t1, "Otra vez")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_BLOCK_OPEN");

        assertThat(close(t1)).hasStatusOk();
        MvcTestResult again = grid();
        assertThat(rowCategory(again, studentId, t1)).isEqualTo(5.0);
        assertThat(rowCategory(again, student2Id, t1)).isEqualTo(9.0);
        assertThat(cell(again, studentId, task, "changedAfterClose")).isEqualTo(false);
        assertThat(events.stream(GradebookPersonChanged.class)).isEmpty();
    }

    @Test
    void closingPinsTheBlockTasksSoALaterDueDateEditLeavesThemInTheClosedBlock() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        String t2 = block("Trimestre 2", "SUM", "2099-07-01", "2099-12-31");
        weights(null, w(t1, "50.00"), w(t2, "50.00"));
        String task = assignment("Ensayo", 10, MARCH);
        submitAndGrade(student, task, studentId, "8");
        assertThat(close(t1)).hasStatusOk();

        assertThat(api.patch(teacher, base() + "/assignments/" + task, "{\"dueAt\":\"" + AUGUST + "\"}")).hasStatusOk();
        MvcTestResult s = api.get(teacher, structure());
        assertThat(TenantApi.<List<String>>json(s, "$.root.categories[?(@.id=='" + t1 + "')].items[*].activityItemId")).containsExactly(task);
        assertThat(TenantApi.<List<Object>>json(s, "$.root.categories[?(@.id=='" + t1 + "')].items[*].virtual")).containsExactly(false);
        assertThat(TenantApi.<List<Object>>json(s, "$.root.categories[?(@.id=='" + t2 + "')].items[*]")).isEmpty();
        MvcTestResult g = grid();
        assertThat(TenantApi.<List<String>>json(g, "$.columns[?(@.ref=='" + task + "')].categoryId")).containsExactly(t1);
        assertThat(rowCategory(g, studentId, t1)).isEqualTo(8.0);
    }

    /** Una tarea fijada al cerrar sigue «sin porcentaje» (Ruling 20): no avisa, puede faltar en un reparto y no impide volver a cerrar. */
    @Test
    void aPercentBlockKeepsItsPinnedTasksUnweightedAcrossReopenAndClose() {
        String t1 = block("Trimestre 1", "PERCENT", "2099-01-01", "2099-06-30");
        String t2 = block("Trimestre 2", "PERCENT", "2099-07-01", "2099-12-31");
        weights(null, w(t1, "50.00"), w(t2, "50.00"));
        String task = assignment("Ensayo", 10, MARCH);
        assignment("De agosto", 10, AUGUST);                  // el Trimestre 2 solo tiene una tarea sin fila
        String m = manual(t1, "Lección", 10);
        weights(t1, w(m, "100.00"));
        // la tarea con 0 % no contará: solo la lección vacía de cada persona contará 0 (Minor 3)
        MvcTestResult preview = api.get(teacher, blocks(t1) + "/close-preview");
        assertThat(TenantApi.<List<String>>json(preview, "$.zeroCells[*].ref")).containsExactly(m, m);
        assertThat(grid()).bodyJson().extractingPath("$.warnings").asList().isEmpty();      // solo tareas sin fila: silencio (Ruling 20)
        MvcTestResult closed1 = close(t1);
        assertThat(TenantApi.<Object>json(closed1, "$.missedCells")).isEqualTo(2);
        assertThat(close(t2)).hasStatusOk();
        assertThat(count("gradebook_item WHERE activity_item_id = '" + task + "' AND weight = 0")).isEqualTo(1);
        // Ruling 28: el Trimestre 2 tiene ahora una tarea con fila y ningún hijo con porcentaje: aviso «unweighted» que no bloquea
        MvcTestResult g = grid();
        assertThat(TenantApi.<List<String>>json(g, "$.warnings[*].categoryId")).containsExactly(t2);
        assertThat(TenantApi.<List<String>>json(g, "$.warnings[*].reason")).containsExactly("unweighted");

        assertThat(reopen(t1, "Repartir")).hasStatusOk();
        assertThat(reopen(t2, "Repartir")).hasStatusOk();
        MvcTestResult p2 = api.get(teacher, blocks(t2) + "/close-preview");
        assertThat(TenantApi.<List<String>>json(p2, "$.unweighted[*].categoryId")).containsExactly(t2);
        assertThat(TenantApi.<List<Object>>json(p2, "$.weights")).isEmpty();
        weights(t1, w(m, "100.00"));                           // la tarea fijada puede faltar: se queda en 0 %
        assertThat(close(t1)).hasStatusOk();
        assertThat(close(t2)).hasStatusOk();                    // se cierra «sin nota»
    }

    /** Ruling 24: una tarea sin fila cuya fecha la lleva a un bloque ya cerrado se marca y no entra en su total hasta reabrir y cerrar. */
    @Test
    void aVirtualTaskDatedIntoAClosedBlockIsFlaggedAndDoesNotCount() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        String t2 = block("Trimestre 2", "SUM", "2099-07-01", "2099-12-31");
        weights(null, w(t1, "50.00"), w(t2, "50.00"));
        String task = assignment("Ensayo", 10, MARCH);
        submitAndGrade(student, task, studentId, "8");
        assertThat(close(t1)).hasStatusOk();
        String late = assignment("Tardía", 10, AUGUST);
        submitAndGrade(student, late, studentId, "2");
        assertThat(api.patch(teacher, base() + "/assignments/" + late, "{\"dueAt\":\"2099-03-15T12:00:00Z\"}")).hasStatusOk();

        MvcTestResult g = grid();
        assertThat(TenantApi.<List<String>>json(g, "$.columns[?(@.ref=='" + late + "')].categoryId")).containsExactly(t1);
        assertThat(TenantApi.<List<Object>>json(g, "$.columns[?(@.ref=='" + late + "')].addedAfterClose")).containsExactly(true);
        assertThat(TenantApi.<List<Object>>json(g, "$.columns[?(@.ref=='" + task + "')].addedAfterClose")).containsExactly(false);
        assertThat(rowCategory(g, studentId, t1)).isEqualTo(8.0);                 // la foto manda: la tardía no cuenta
        assertThat(rowValue(g, studentId, "official")).isEqualTo(8.0);
        assertThat(grade(teacher, late, studentId, "1", 0)).hasStatus(422);       // (de solo lectura igual que cualquier tarea)

        assertThat(reopen(t1, "Incluir la tardía")).hasStatusOk();
        assertThat(close(t1)).hasStatusOk();
        MvcTestResult again = grid();
        assertThat(TenantApi.<List<Object>>json(again, "$.columns[?(@.ref=='" + late + "')].addedAfterClose")).containsExactly(false);
        assertThat(rowCategory(again, studentId, t1)).isEqualTo(5.0);             // (8 + 2) / 20
    }

    /** Ruling 29: dentro de un bloque cerrado «Mis notas» lista las columnas que los estudiantes veían al cerrar. */
    @Test
    void myGradesInsideAClosedBlockListTheColumnsVisibleAtClose() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        weights(null, w(t1, "100.00"));
        String visible = assignment("Visible", 10, MARCH);
        String hiddenLater = assignment("Se oculta", 10, MARCH);
        String draft = draftAssignment("Borrador", MARCH);
        submitAndGrade(student, visible, studentId, "8");
        assertThat(close(t1)).hasStatusOk();
        assertThat(snap(t1, studentId, "cells", draft, "forStudents")).isEqualTo("false");

        assertThat(api.put(teacher, "/api/tenant/items/" + draft + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        assertThat(api.put(teacher, "/api/tenant/items/" + hiddenLater + "/publication", "{\"status\":\"DRAFT\"}")).hasStatusOk();
        MvcTestResult mine = api.get(student, me());
        assertThat(mine).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(mine, "$.root.categories[?(@.id=='" + t1 + "')].items[*].ref")).containsExactly(visible, hiddenLater);
        assertThat(TenantApi.<Object>json(mine, "$.official.value")).isEqualTo(4.0);          // la foto: 8 / 20, sin el borrador
    }

    // ---- cerrar el curso

    /**
     * Ruling 26 y Minors 1, 2, 6: cerrar el curso sobre un bloque ya cerrado copia su foto (sin repetir historial, sin la columna que llegó
     * después a ese bloque), un bloque bajo el curso cerrado no se reabre, y reabrir el curso deja el bloque como estaba.
     */
    @Test
    void closingTheCourseOverAClosedBlockKeepsTheBlockAndReopeningTheCourseRestoresIt() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        String t2 = block("Trimestre 2", "SUM", "2099-07-01", "2099-12-31");
        weights(null, w(t1, "50.00"), w(t2, "50.00"));
        String task = assignment("Ensayo", 10, MARCH);
        submitAndGrade(student, task, studentId, "8");
        assertThat(close(t1)).hasStatusOk();
        String late = assignment("Tardía", 10, Instant.parse("2099-03-20T12:00:00Z"));      // llega al Trimestre 1 ya cerrado
        submit(student, late);                                                                  // entregada sin calificar: no bloquea
        String m = manual(t2, "Lección", 10);
        assertThat(grade(teacher, m, studentId, "6", 0)).hasStatusOk();
        String root = TenantApi.json(api.get(teacher, structure()), "$.root.id");

        MvcTestResult closed = api.post(teacher, base() + "/gradebook/close", "{}");
        assertThat(closed).hasStatusOk();
        assertThat(snap(root, studentId, "cells", task, "state")).isEqualTo("GRADED");         // la de la foto del Trimestre 1
        assertThat(count("gradebook_snapshot WHERE category_id = '" + root + "' AND user_id = '" + studentId + "' AND cells -> '" + late + "' IS NOT NULL")).isZero();
        assertThat(count("gradebook_snapshot WHERE category_id = '" + root + "' AND cells::text LIKE '%SUBMITTED%'")).isZero();
        assertThat(sources(task, studentId)).containsExactly("CLOSE");                          // solo el cierre del bloque
        assertThat(sources(m, studentId)).containsExactly("CLOSE", "GRID");
        assertThat(rowValue(grid(), studentId, "preview")).isEqualTo(7.0);                      // (0.8 + 0.6) / 2 (la lección está oculta)

        assertThat(reopen(t1, "Dentro del curso cerrado")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_BLOCK_CLOSED");

        assertThat(api.post(teacher, base() + "/gradebook/reopen", "{\"reason\":\"Revisión\"}")).hasStatusOk();
        assertThat(status(root)).isEqualTo("OPEN");
        assertThat(status(t1)).isEqualTo("CLOSED");
        assertThat(count("gradebook_snapshot WHERE category_id = '" + t1 + "'")).isEqualTo(2);
        assertThat(count("gradebook_snapshot WHERE category_id = '" + root + "'")).isZero();
        assertThat(sources(task, studentId)).containsExactly("CLOSE");
        assertThat(sources(m, studentId)).containsExactly("REOPEN", "CLOSE", "GRID");
        MvcTestResult g = grid();
        assertThat(rowCategory(g, studentId, t1)).isEqualTo(8.0);
        assertThat(cell(g, studentId, task, "closed")).isEqualTo(true);
        assertThat(TenantApi.<List<Object>>json(g, "$.columns[?(@.ref=='" + late + "')].addedAfterClose")).containsExactly(true);
    }

    @Test
    void closingTheCourseWithoutBlocksMakesTheGradeDefinitive() {
        String graded = assignment("Ensayo", 10, null);
        assignment("Sin entregar", 10, null);
        submitAndGrade(student, graded, studentId, "8");
        MvcTestResult before = grid();
        assertThat(rowValue(before, studentId, "official")).isEqualTo(8.0);
        assertThat(TenantApi.<List<Object>>json(before, "$.rows[?(@.userId=='" + studentId + "')].official.definitive")).containsExactly(false);
        events.clear();

        MvcTestResult r = api.post(teacher, base() + "/gradebook/close", "{}");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Object>json(r, "$.status")).isEqualTo("CLOSED");
        MvcTestResult after = grid();
        assertThat(rowValue(after, studentId, "official")).isEqualTo(4.0);        // 8 / 20: la que no entregó vale 0
        assertThat(TenantApi.<List<Object>>json(after, "$.rows[?(@.userId=='" + studentId + "')].official.definitive")).containsExactly(true);
        assertThat(rowValue(after, student2Id, "official")).isEqualTo(0.0);
        OfficialGrade port = official(studentId);
        assertThat(port.definitive()).isTrue();
        assertThat(port.ratio()).isEqualByComparingTo("0.4");
        assertThat(api.post(teacher, structure() + "/items", "{\"categoryId\":null,\"source\":\"MANUAL\",\"name\":\"Extra\",\"maxPoints\":10}"))
                .hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_BLOCK_CLOSED");
        assertThat(events.stream(GradebookPersonChanged.class)).isEmpty();

        assertThat(api.post(teacher, base() + "/gradebook/reopen", "{\"reason\":\"Falta una nota\"}")).hasStatusOk();
        MvcTestResult open = grid();
        assertThat(rowValue(open, studentId, "official")).isEqualTo(8.0);
        assertThat(TenantApi.<List<Object>>json(open, "$.rows[?(@.userId=='" + studentId + "')].official.definitive")).containsExactly(false);
    }

    // ---- permisos, periodo cerrado, versión y forma

    @Test
    void closingNeedsCourseUpdateAWritableCourseTheCurrentVersionAndABlock() {
        String t1 = block("Trimestre 1", "PERCENT", "2099-01-01", "2099-06-30");
        weights(null, w(t1, "100.00"));
        String c1 = category(t1, "Formativa", "SUM");
        weights(t1, w(c1, "100.00"));
        assertThat(close(student, t1)).hasStatus(403);
        invalid(close(c1), "categoryId", "not_a_block");
        long version = ((Number) TenantApi.json(api.get(teacher, structure()), "$.root.categories[0].version")).longValue();
        assertThat(api.post(teacher, blocks(t1) + "/close", "{\"version\":" + (version + 7) + "}")).hasStatus(409).bodyJson()
                .extractingPath("$.code").isEqualTo("GRADEBOOK_CONFLICT");
        assertThat(reopen(t1, "Sin cerrar")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_BLOCK_OPEN");

        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cerrado\"}"), "$.id");
        assertThat(api.patch(admin, base(), "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
        assertThat(api.post(teacher, blocks(t1) + "/close", "{\"version\":" + version + "}")).hasStatus(409).bodyJson()
                .extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
        assertThat(api.get(teacher, blocks(t1) + "/close-preview")).hasStatusOk();          // leer sigue permitido
        assertThat(status(t1)).isEqualTo("OPEN");
    }

    // ---- cierre de un bloque en todos los cursos de un periodo

    @Test
    void thePeriodCloseMatchesTheTemplateBlockAndReportsMissingAndBlockedCourses() {
        // el curso sin el bloque tocó el libro antes de que existiera la plantilla
        String missing = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"SIN1\",\"fullName\":\"Sin bloque\"}"), "$.id");
        assertThat(api.get(admin, "/api/tenant/courses/" + missing + "/gradebook/structure")).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/grading/template", "{\"editable\":true,\"nodes\":["
                + "{\"kind\":\"BLOCK\",\"name\":\"T1\",\"method\":\"SUM\",\"weight\":50,\"startsOn\":\"2099-01-01\",\"endsOn\":\"2099-06-30\",\"children\":[]},"
                + "{\"kind\":\"BLOCK\",\"name\":\"T2\",\"method\":\"SUM\",\"weight\":50,\"startsOn\":\"2099-07-01\",\"endsOn\":\"2099-12-31\",\"children\":[]}]}"))
                .hasStatusOk();
        String tplT1 = TenantApi.json(api.get(admin, "/api/tenant/grading/template"), "$.nodes[0].id");
        String ok = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"OK1\",\"fullName\":\"Cierra\"}"), "$.id");
        String blocked = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"BLQ1\",\"fullName\":\"Bloqueado\"}"), "$.id");
        enrol(ok, studentId, "student");
        enrol(blocked, studentId, "student");
        String blockedSection = section(admin, blocked);
        String task = assignmentIn(admin, blocked, blockedSection, "Ensayo", MARCH);
        assertThat(api.put(student, "/api/tenant/courses/" + blocked + "/assignments/" + task + "/submission",
                "{\"text\":\"listo\",\"linkUrl\":null,\"assetIds\":[]}")).hasStatusOk();
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"2099\"}"), "$.id");
        for (String c : List.of(missing, ok, blocked)) {
            assertThat(api.patch(admin, "/api/tenant/courses/" + c, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        }
        String periodClose = "/api/tenant/grading/periods/" + period + "/close-block";
        assertThat(api.post(teacher, periodClose, "{\"templateBlockId\":\"" + tplT1 + "\"}")).hasStatus(403);
        invalid(api.post(admin, periodClose, "{}"), "templateBlockId", "required");
        events.clear();

        MvcTestResult r = api.post(admin, periodClose, "{\"templateBlockId\":\"" + tplT1 + "\"}");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$.closed")).containsExactly(ok);
        assertThat(TenantApi.<List<String>>json(r, "$.missingBlock")).containsExactly(missing);
        assertThat(TenantApi.<List<String>>json(r, "$.blocked[*].courseId")).containsExactly(blocked);
        assertThat(TenantApi.<List<String>>json(r, "$.blocked[0].ungraded[*].userId")).containsExactly(studentId);
        assertThat(TenantApi.<List<String>>json(r, "$.blocked[0].ungraded[*].activityItemId")).containsExactly(task);
        // el informe nombra cada curso del periodo (la pantalla no tiene otra forma de leer sus nombres)
        assertThat(TenantApi.<List<String>>json(r, "$.courses[*].id")).containsExactlyInAnyOrder(missing, ok, blocked);
        assertThat(TenantApi.<List<String>>json(r, "$.courses[?(@.id=='" + blocked + "')].fullName")).containsExactly("Bloqueado");
        assertThat(TenantApi.<List<String>>json(r, "$.courses[?(@.id=='" + ok + "')].shortName")).containsExactly("OK1");
        // cada curso en su transacción: el bloqueado no deshace el cerrado
        assertThat(count("gradebook_category WHERE course_id = '" + ok + "' AND template_block_id = '" + tplT1 + "' AND status = 'CLOSED'")).isEqualTo(1);
        assertThat(count("gradebook_category WHERE course_id = '" + blocked + "' AND template_block_id = '" + tplT1 + "' AND status = 'OPEN'")).isEqualTo(1);
        assertThat(count("gradebook_snapshot s JOIN gradebook_category c ON c.id = s.category_id WHERE c.course_id = '" + ok + "'")).isEqualTo(1);
        assertThat(events.stream(GradebookPersonChanged.class)).isEmpty();

        // otra vez: el ya cerrado se informa como tal; un periodo cerrado no admite el cierre
        MvcTestResult again = api.post(admin, periodClose, "{\"templateBlockId\":\"" + tplT1 + "\"}");
        assertThat(TenantApi.<List<String>>json(again, "$.closed")).isEmpty();
        assertThat(TenantApi.<List<String>>json(again, "$.alreadyClosed")).containsExactly(ok);
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
        assertThat(api.post(admin, periodClose, "{\"templateBlockId\":\"" + tplT1 + "\"}")).hasStatus(409).bodyJson().extractingPath("$.code")
                .isEqualTo("COURSE_READ_ONLY");
        assertThat(api.post(admin, "/api/tenant/grading/periods/" + UUID.randomUUID() + "/close-block", "{\"templateBlockId\":\"" + tplT1 + "\"}"))
                .hasStatus(404);
    }

    /** Un fallo inesperado en un curso vuelve atrás ese curso, se informa como INTERNAL_ERROR y los siguientes se cierran. */
    @Test
    void anUnexpectedFailureInOneCourseIsReportedAndTheNextCoursesStillClose() {
        assertThat(api.put(admin, "/api/tenant/grading/template", "{\"editable\":true,\"nodes\":["
                + "{\"kind\":\"BLOCK\",\"name\":\"T1\",\"method\":\"SUM\",\"weight\":100,\"startsOn\":\"2099-01-01\",\"endsOn\":\"2099-06-30\",\"children\":[]}]}"))
                .hasStatusOk();
        String tplT1 = TenantApi.json(api.get(admin, "/api/tenant/grading/template"), "$.nodes[0].id");
        String failing = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"AFA1\",\"fullName\":\"A falla\"}"), "$.id");
        String next = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"BCI1\",\"fullName\":\"B cierra\"}"), "$.id");
        enrol(failing, studentId, "student");
        enrol(next, studentId, "student");
        String failingBlock = TenantApi.<List<String>>json(api.get(admin, "/api/tenant/courses/" + failing + "/gradebook/structure"),
                "$.root.categories[?(@.templateBlockId=='" + tplT1 + "')].id").get(0);
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Fallo\"}"), "$.id");
        for (String c : List.of(failing, next)) {
            assertThat(api.patch(admin, "/api/tenant/courses/" + c, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        }
        Mockito.doAnswer(inv -> {
            if (UUID.fromString(failingBlock).equals(inv.getArgument(0))) throw new IllegalStateException("fallo simulado");
            return inv.callRealMethod();
        }).when(closingStore).markClosed(Mockito.any(), Mockito.any());

        MvcTestResult r = api.post(admin, "/api/tenant/grading/periods/" + period + "/close-block", "{\"templateBlockId\":\"" + tplT1 + "\"}");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$.closed")).containsExactly(next);
        assertThat(TenantApi.<List<String>>json(r, "$.blocked[*].courseId")).containsExactly(failing);
        assertThat(TenantApi.<List<String>>json(r, "$.blocked[*].code")).containsExactly("INTERNAL_ERROR");
        assertThat(TenantApi.<List<Object>>json(r, "$.blocked[0].ungraded")).isEmpty();
        assertThat(TenantApi.<List<Object>>json(r, "$.blocked[0].weights")).isEmpty();
        // el curso que falló volvió atrás entero: sin fotos ni fijaciones, el bloque abierto
        assertThat(status(failingBlock)).isEqualTo("OPEN");
        assertThat(count("gradebook_snapshot WHERE category_id = '" + failingBlock + "'")).isZero();
        assertThat(count("gradebook_category WHERE course_id = '" + next + "' AND template_block_id = '" + tplT1 + "' AND status = 'CLOSED'")).isEqualTo(1);
    }

    @Test
    void periodCloseReportsCoursesWithOpenActivities() {
        assertThat(api.put(admin, "/api/tenant/grading/template", "{\"editable\":true,\"nodes\":["
                + "{\"kind\":\"BLOCK\",\"name\":\"T1\",\"method\":\"SUM\",\"weight\":100,\"startsOn\":\"2099-01-01\",\"endsOn\":\"2099-06-30\",\"children\":[]}]}"))
                .hasStatusOk();
        String tplT1 = TenantApi.json(api.get(admin, "/api/tenant/grading/template"), "$.nodes[0].id");
        String course = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CUE1\",\"fullName\":\"Con cuestionario\"}"), "$.id");
        enrol(course, studentId, "student");
        String open = assignmentIn(admin, course, section(admin, course), "Cuestionario", MARCH);
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Abiertas\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + course, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        Instant until = Instant.now().plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        tweakColumns(c -> c.itemId().toString().equals(open) ? withOpenUntil(c, until) : c);

        MvcTestResult r = api.post(admin, "/api/tenant/grading/periods/" + period + "/close-block", "{\"templateBlockId\":\"" + tplT1 + "\"}");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$.closed")).isEmpty();
        assertThat(TenantApi.<List<String>>json(r, "$.blocked[*].courseId")).containsExactly(course);
        assertThat(TenantApi.<List<String>>json(r, "$.blocked[*].code")).containsExactly("GRADEBOOK_OPEN_ACTIVITIES");
        assertThat(TenantApi.<List<String>>json(r, "$.blocked[0].open[*].activityItemId")).containsExactly(open);
        assertThat(TenantApi.<List<String>>json(r, "$.blocked[0].open[*].title")).containsExactly("Cuestionario");
        assertThat(TenantApi.<List<Object>>json(r, "$.blocked[0].ungraded")).isEmpty();
        assertThat(count("gradebook_category WHERE course_id = '" + course + "' AND template_block_id = '" + tplT1 + "' AND status = 'OPEN'")).isEqualTo(1);
    }

    // ---- ayudas

    /**
     * Cambia las columnas de actividades que leen el cierre y la lectura (las dos sobrecargas de {@link ActivityGrades#columns}), como lo
     * haría la fuente de otra actividad (un cuestionario abierto o con las notas ocultas hasta el cierre).
     */
    @SuppressWarnings("unchecked")
    void tweakColumns(UnaryOperator<ActivityColumn> change) {
        Mockito.doAnswer(inv -> ((List<ActivityColumn>) inv.callRealMethod()).stream().map(change).toList())
                .when(activityGrades).columns(Mockito.any(UUID.class), Mockito.any(Instant.class));
        Mockito.doAnswer(inv -> {
            Map<UUID, List<ActivityColumn>> out = new LinkedHashMap<>();
            ((Map<UUID, List<ActivityColumn>>) inv.callRealMethod()).forEach((k, v) -> out.put(k, v.stream().map(change).toList()));
            return out;
        }).when(activityGrades).columns(Mockito.<Collection<UUID>>any(), Mockito.any(Instant.class));
    }

    static ActivityColumn withOpenUntil(ActivityColumn c, Instant until) {
        return new ActivityColumn(c.itemId(), c.kind(), c.title(), c.maxPoints(), c.dueAt(), c.cutoffAt(), c.live(), c.marksVisible(), until,
                c.sectionPosition(), c.position());
    }

    static ActivityColumn withHiddenMarks(ActivityColumn c) {
        return new ActivityColumn(c.itemId(), c.kind(), c.title(), c.maxPoints(), c.dueAt(), c.cutoffAt(), c.live(), false, c.openUntil(),
                c.sectionPosition(), c.position());
    }

    List<String> sources(String ref, String userId) {
        return TenantApi.json(api.get(teacher, base() + "/gradebook/cells/history?ref=" + ref + "&userId=" + userId), "$[*].source");
    }

    String draftAssignment(String title, Instant dueAt) {
        var r = api.post(teacher, base() + "/assignments/sections/" + sectionId,
                ("{\"title\":\"%s\",\"instructions\":\"Escribe.\",\"acceptFiles\":false,\"acceptText\":true,\"acceptLink\":false,"
                        + "\"maxPoints\":10,\"dueAt\":\"%s\"}").formatted(title, dueAt));
        assertThat(r).hasStatus(201);
        return TenantApi.json(r, "$.itemId");
    }

    String base() { return "/api/tenant/courses/" + courseId; }

    String structure() { return base() + "/gradebook/structure"; }

    String blocks(String categoryId) { return base() + "/gradebook/blocks/" + categoryId; }

    String me() { return base() + "/gradebook/me"; }

    MvcTestResult grid() { return api.get(teacher, base() + "/gradebook"); }

    MvcTestResult close(String categoryId) { return close(teacher, categoryId); }

    MvcTestResult close(String token, String categoryId) { return api.post(token, blocks(categoryId) + "/close", "{}"); }

    MvcTestResult reopen(String categoryId, String reason) {
        return api.post(teacher, blocks(categoryId) + "/reopen", "{\"reason\":" + (reason == null ? "null" : "\"" + reason + "\"") + "}");
    }

    MvcTestResult grade(String token, String itemId, String userId, String points, long version) {
        return api.put(token, base() + "/gradebook/cells", "{\"itemId\":\"%s\",\"userId\":\"%s\",\"points\":%s,\"version\":%d}"
                .formatted(itemId, userId, points, version));
    }

    String status(String categoryId) {
        String[] s = new String[1];
        tenantSql(j -> s[0] = j.queryForObject("SELECT status FROM gradebook_category WHERE id = ?::uuid", String.class, categoryId));
        return s[0];
    }

    /** Un valor de la foto de la persona: {@code column} es {@code cells} o {@code totals}; nulo si no está o es JSON null. */
    String snap(String categoryId, String userId, String column, String... path) {
        String[] s = new String[1];
        tenantSql(j -> s[0] = j.queryForObject("SELECT " + column + " #>> CAST(? AS text[]) FROM gradebook_snapshot WHERE category_id = ?::uuid AND user_id = ?::uuid",
                String.class, "{" + String.join(",", path) + "}", categoryId, userId));
        return s[0];
    }

    static void invalid(MvcTestResult r, String field, String reason) {
        assertThat(r).hasStatus(422);
        assertThat(TenantApi.<Object>json(r, "$.errors[0].field")).isEqualTo(field);
        assertThat(TenantApi.<Object>json(r, "$.errors[0].reason")).isEqualTo(reason);
    }

    void enrol(String course, String userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + course + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role)))
                .hasStatus(201);
    }

    void suspend(String userId) {
        var participants = api.get(admin, base() + "/participants?size=200");
        String enrolmentId = TenantApi.<List<String>>json(participants, "$.content[?(@.user.id=='%s')].enrollmentId".formatted(userId)).get(0);
        assertThat(api.patch(admin, base() + "/enrollments/" + enrolmentId, "{\"suspended\":true}")).hasStatusOk();
    }

    String section(String token, String course) {
        String id = TenantApi.json(api.post(token, "/api/tenant/courses/" + course + "/sections", "{\"title\":\"Unidad 1\"}"), "$.id");
        assertThat(api.put(token, "/api/tenant/sections/" + id + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return id;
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

    String assignmentIn(String token, String course, String section, String title, Instant dueAt) {
        var r = api.post(token, "/api/tenant/courses/" + course + "/assignments/sections/" + section,
                ("{\"title\":\"%s\",\"instructions\":\"Escribe.\",\"acceptFiles\":false,\"acceptText\":true,\"acceptLink\":false,"
                        + "\"maxPoints\":10,\"dueAt\":\"%s\"}").formatted(title, dueAt));
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.itemId");
        assertThat(api.put(token, "/api/tenant/items/" + id + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        return id;
    }

    void submit(String token, String task) {
        assertThat(api.put(token, base() + "/assignments/" + task + "/submission", "{\"text\":\"listo\",\"linkUrl\":null,\"assetIds\":[]}")).hasStatusOk();
    }

    void submitAndGrade(String token, String task, String userId, String points) {
        submit(token, task);
        assertThat(api.put(teacher, base() + "/assignments/" + task + "/submissions/" + userId + "/grade", "{\"points\":" + points + "}")).hasStatusOk();
    }

    String manual(String categoryId, String name, int max) {
        MvcTestResult r = api.post(teacher, structure() + "/items", "{\"categoryId\":%s,\"source\":\"MANUAL\",\"name\":\"%s\",\"maxPoints\":%d}"
                .formatted(categoryId == null ? "null" : "\"" + categoryId + "\"", name, max));
        assertThat(r).hasStatus(201);
        return TenantApi.<List<String>>json(r, "$..items[?(@.name=='" + name + "')].id").get(0);
    }

    String qualitative(String categoryId, String name, String... labels) {
        MvcTestResult r = api.post(teacher, structure() + "/items", "{\"categoryId\":\"%s\",\"source\":\"QUALITATIVE\",\"name\":\"%s\",\"labels\":[\"%s\"]}"
                .formatted(categoryId, name, String.join("\",\"", labels)));
        assertThat(r).hasStatus(201);
        return TenantApi.<List<String>>json(r, "$..items[?(@.name=='" + name + "')].id").get(0);
    }

    void publish(String itemId) {
        assertThat(api.put(teacher, structure() + "/items/" + itemId + "/publication", "{\"published\":true}")).hasStatusOk();
    }

    void percentRoot() {
        MvcTestResult s = api.get(teacher, structure());
        if (!"PERCENT".equals(TenantApi.json(s, "$.root.method"))) {
            String root = TenantApi.json(s, "$.root.id");
            assertThat(api.put(teacher, structure() + "/categories/" + root, "{\"name\":\"Cierre 1\",\"method\":\"PERCENT\"}")).hasStatusOk();
        }
    }

    String block(String name, String method, String startsOn, String endsOn) {
        percentRoot();
        MvcTestResult r = api.post(teacher, structure() + "/categories",
                "{\"parentId\":null,\"kind\":\"BLOCK\",\"name\":\"%s\",\"method\":\"%s\",\"startsOn\":\"%s\",\"endsOn\":\"%s\"}"
                        .formatted(name, method, startsOn, endsOn));
        assertThat(r).hasStatus(201);
        return TenantApi.<List<String>>json(r, "$..categories[?(@.name=='" + name + "')].id").get(0);
    }

    String category(String parentId, String name, String method) {
        MvcTestResult r = api.post(teacher, structure() + "/categories",
                "{\"parentId\":\"%s\",\"kind\":\"CATEGORY\",\"name\":\"%s\",\"method\":\"%s\"}".formatted(parentId, name, method));
        assertThat(r).hasStatus(201);
        return TenantApi.<List<String>>json(r, "$..categories[?(@.name=='" + name + "')].id").get(0);
    }

    static String w(String id, String weight) { return "{\"id\":\"%s\",\"weight\":%s}".formatted(id, weight); }

    void weights(String parentId, String... entries) {
        assertThat(api.put(teacher, structure() + "/weights", "{\"parentId\":%s,\"weights\":[%s]}"
                .formatted(parentId == null ? "null" : "\"" + parentId + "\"", String.join(",", entries)))).hasStatusOk();
    }

    static Object rowValue(MvcTestResult r, String userId, String which) {
        assertThat(r).hasStatusOk();
        List<Object> v = TenantApi.json(r, "$.rows[?(@.userId=='" + userId + "')]." + which + ".value");
        return v.isEmpty() ? null : v.get(0);
    }

    static Object rowCategory(MvcTestResult r, String userId, String categoryId) {
        assertThat(r).hasStatusOk();
        List<Object> v = TenantApi.json(r, "$.rows[?(@.userId=='" + userId + "')].categories['" + categoryId + "'].official.value");
        return v.isEmpty() ? null : v.get(0);
    }

    static Object cell(MvcTestResult r, String userId, String ref, String field) {
        assertThat(r).hasStatusOk();
        List<Object> v = TenantApi.json(r, "$.rows[?(@.userId=='" + userId + "')].cells['" + ref + "']." + field);
        return v.isEmpty() ? null : v.get(0);
    }

    OfficialGrade official(String userId) {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.setReadOnly(true);
        return TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> gradebook.official(UUID.fromString(courseId), List.of(UUID.fromString(userId)),
                Instant.now()))).get(UUID.fromString(userId));
    }

    int count(String fromAndWhere) {
        int[] n = new int[1];
        tenantSql(j -> n[0] = j.queryForObject("SELECT count(*) FROM " + fromAndWhere, Integer.class));
        return n[0];
    }

    void sql(String statement) { tenantSql(j -> j.execute(statement)); }

    void tenantSql(Consumer<JdbcTemplate> work) {
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(st -> {
            var jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("SELECT set_config('app.tenant_id', '" + t.tenantId() + "', true)");
            work.accept(jdbc);
        });
    }
}
