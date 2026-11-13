package cloud.aulasvirtuales.lms.gradebook.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.gradebook.CourseGradebook;
import cloud.aulasvirtuales.lms.gradebook.CourseGradebook.OfficialGrade;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Lectura del libro (spec frente E §5, §6, §8, §9): cuadrícula del docente con la nota oficial y la vista previa, «Mis notas» del
 * estudiante, la lista de sus cursos y el puerto {@link CourseGradebook}. El estado «bloque cerrado con foto» se crea por SQL (Ruling 1:
 * el cierre llega en la Tarea 8).
 */
class GradebookReaderTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager txManager;
    @Autowired CourseGradebook gradebook;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin, teacher, student, student2;
    String courseId, sectionId, teacherId, studentId, student2Id;

    @BeforeEach
    void seed() {
        t = fixtures.provision("gbread");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"LEC1\",\"fullName\":\"Lectura 1\"}"), "$.id");
        teacherId = api.createUser(admin, "profe");
        studentId = api.createUser(admin, "alumna");
        student2Id = api.createUser(admin, "alumno2");
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        enrol(student2Id, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        student2 = api.login("alumno2", "ClaveUser123");
        sectionId = TenantApi.json(api.post(teacher, base() + "/sections", "{\"title\":\"Unidad 1\"}"), "$.id");
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
    }

    // ---- Review Focus 1: el máximo de una tarea cambia y el total lo sigue al momento

    @Test
    void theTotalFollowsANewTaskMaximumAtOnce() {
        String task = assignment("Ensayo", 10, null);
        submitAndGrade(student, task, studentId, "8");
        MvcTestResult before = grid(teacher, "");
        assertThat(before).hasStatusOk();
        assertThat(rowValue(before, studentId, "official")).isEqualTo(8.0);
        assertThat(cell(before, studentId, task, "state")).isEqualTo("GRADED");
        assertThat(cell(before, studentId, task, "points")).isEqualTo(8.0);

        assertThat(api.patch(teacher, base() + "/assignments/" + task, "{\"maxPoints\":20}")).hasStatusOk();
        MvcTestResult after = grid(teacher, "");
        assertThat(rowValue(after, studentId, "official")).isEqualTo(4.0);
        assertThat(rowValue(after, studentId, "preview")).isEqualTo(4.0);
        assertThat(TenantApi.<Object>json(api.get(student, me()), "$.official.value")).isEqualTo(4.0);
    }

    // ---- solo publicadas: caso dorado de Moodle V-02a (Natural, A oculta → 45/70)

    @Test
    void theOfficialGradeLeavesOutAHiddenManualAndThePreviewKeepsIt() {
        String a = manual(null, "A", 10);
        String b = manual(null, "B", 20);
        String c = manual(null, "C", 50);
        publish(b);
        publish(c);
        cellSql(a, studentId, "8");
        cellSql(b, studentId, "15");
        cellSql(c, studentId, "30");

        MvcTestResult r = grid(teacher, "");
        // oficial 45/70 = 0.642857… → 6.43 sobre 10; con lo no publicado 53/80 = 0.6625 → 6.63 (mitad hacia arriba)
        assertThat(rowValue(r, studentId, "official")).isEqualTo(6.43);
        assertThat(rowValue(r, studentId, "preview")).isEqualTo(6.63);
        List<Object> ratio = TenantApi.json(r, "$.rows[?(@.userId=='" + studentId + "')].official.ratio");
        assertThat(new BigDecimal(String.valueOf(ratio.get(0))).round(new MathContext(10)))
                .isEqualByComparingTo(new BigDecimal("45").divide(new BigDecimal("70"), new MathContext(10)));
        assertThat(cell(r, studentId, a, "points")).isEqualTo(8.0);        // el docente ve la celda oculta

        MvcTestResult mine = api.get(student, me());
        assertThat(mine).hasStatusOk();
        assertThat(TenantApi.<Object>json(mine, "$.official.value")).isEqualTo(6.43);
        assertThat(TenantApi.<List<String>>json(mine, "$.root.items[*].ref")).containsExactly(b, c);
        assertThat(TenantApi.body(mine)).doesNotContain("preview");
        // pesos que ve el estudiante: B 20/70, C 50/70 (Moodle: 0.28571 y 0.71429)
        assertThat(num(mine, "$.root.items[0].effectiveWeight").setScale(3, java.math.RoundingMode.HALF_UP)).isEqualByComparingTo("28.571");
        assertThat(num(mine, "$.root.items[1].effectiveWeight").setScale(3, java.math.RoundingMode.HALF_UP)).isEqualByComparingTo("71.429");
    }

    // ---- la foto de un bloque cerrado manda; el cambio posterior se marca

    @Test
    void aClosedBlockSnapshotGovernsAndALaterChangeIsFlagged() {
        String t1 = block("Trimestre 1", "2099-01-01", "2099-06-30");
        String t2 = block("Trimestre 2", "2099-07-01", "2099-12-31");
        weights(null, w(t1, "50.00"), w(t2, "50.00"));
        String task = assignment("De marzo", 10, Instant.parse("2099-03-01T12:00:00Z"));
        String late = assignment("De agosto", 10, Instant.parse("2099-08-01T12:00:00Z"));
        submitAndGrade(student, task, studentId, "8");
        submitAndGrade(student, late, studentId, "6");
        // cierre del Trimestre 1 con su foto (8/10 → 0.8)
        sql("UPDATE gradebook_category SET status = 'CLOSED', closed_at = now() WHERE id = '" + t1 + "'");
        snapshot(t1, studentId, "{\"" + task + "\":{\"state\":\"GRADED\",\"points\":\"8.00\",\"max\":\"10.00\"}}",
                "{\"" + t1 + "\":{\"official\":{\"ratio\":\"0.8\",\"definitive\":true,\"pending\":0},\"preview\":{\"ratio\":\"0.8\",\"definitive\":true,\"pending\":0}}}");

        MvcTestResult closed = grid(teacher, "");
        assertThat(rowValue(closed, studentId, "official")).isEqualTo(7.0);            // (0.8 + 0.6) / 2
        assertThat(cell(closed, studentId, task, "changedAfterClose")).isEqualTo(false);

        // después del cierre: la tarea se recalifica y además cambia su máximo; la foto no cambia
        assertThat(api.put(teacher, base() + "/assignments/" + task + "/submissions/" + studentId + "/grade", "{\"points\":3}")).hasStatusOk();
        // (el PATCH de la tarea reemplaza sus fechas: se reenvía la entrega para que siga en el Trimestre 1)
        assertThat(api.patch(teacher, base() + "/assignments/" + task, "{\"maxPoints\":20,\"dueAt\":\"2099-03-01T12:00:00Z\"}")).hasStatusOk();
        MvcTestResult changed = grid(teacher, "");
        assertThat(rowValue(changed, studentId, "official")).isEqualTo(7.0);
        assertThat(rowCategory(changed, studentId, t1)).isEqualTo(8.0);
        assertThat(cell(changed, studentId, task, "points")).isEqualTo(8.0);            // el valor de la foto
        assertThat(cell(changed, studentId, task, "changedAfterClose")).isEqualTo(true);
        assertThat(cell(changed, studentId, late, "changedAfterClose")).isEqualTo(false);
        assertThat(TenantApi.<Object>json(api.get(student, me()), "$.official.value")).isEqualTo(7.0);
        assertThat(official(studentId).ratio()).isEqualByComparingTo("0.7");
    }

    // ---- Review Focus 5 y permisos de lectura

    @Test
    void aRestrictedTeacherOnlySeesHerGroupInAnyEnrolmentState() {
        String groupA = TenantApi.json(api.post(admin, base() + "/groups", "{\"name\":\"A\"}"), "$.id");
        String groupB = TenantApi.json(api.post(admin, base() + "/groups", "{\"name\":\"B\"}"), "$.id");
        String profeAId = api.createUser(admin, "profea");
        String expiredId = api.createUser(admin, "vencida");
        enrol(profeAId, "assistant");
        enrol(expiredId, "student");
        members(groupA, studentId, profeAId, expiredId);
        members(groupB, student2Id);
        assertThat(api.put(admin, base() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        String profeA = api.login("profea", "ClaveUser123");
        // Ruling 17: una matrícula vencida (A) y una suspendida (B) siguen en la cuadrícula, marcadas
        sql("UPDATE enrollment SET ends_at = now() - interval '1 day' WHERE course_id = '" + courseId + "' AND user_id = '" + expiredId + "'");
        suspend(student2Id);

        MvcTestResult mine = grid(profeA, "");
        assertThat(rowIds(mine)).containsExactlyInAnyOrder(studentId, expiredId);
        assertThat(TenantApi.<List<Object>>json(mine, "$.rows[?(@.userId=='" + expiredId + "')].enrolment")).containsExactly("EXPIRED");
        assertThat(TenantApi.<List<Object>>json(mine, "$.rows[?(@.userId=='" + studentId + "')].enrolment")).containsExactly("ACTIVE");
        assertThat(rowIds(grid(profeA, "?group=" + groupA))).containsExactlyInAnyOrder(studentId, expiredId);
        assertThat(rowIds(grid(profeA, "?group=" + groupB))).isEmpty();
        assertThat(rowIds(grid(profeA, "?group=none"))).isEmpty();
        MvcTestResult all = grid(teacher, "");
        assertThat(rowIds(all)).containsExactlyInAnyOrder(studentId, student2Id, expiredId);
        assertThat(TenantApi.<List<Object>>json(all, "$.rows[?(@.userId=='" + student2Id + "')].enrolment")).containsExactly("SUSPENDED");
        assertThat(rowIds(grid(teacher, "?group=" + groupB))).containsExactly(student2Id);
        assertThat(api.get(teacher, grid() + "?group=nada")).hasStatus(422);
    }

    @Test
    void viewAllWithoutGradingReadsEveryRowAndOthersAreRefused() {
        String coordId = api.createUser(admin, "coordina");
        String outsiderId = api.createUser(admin, "visita");
        grantAtCourse(coordId, "grades:viewall");
        String coord = api.login("coordina", "ClaveUser123");

        MvcTestResult r = grid(coord, "");
        assertThat(r).hasStatusOk();
        assertThat(rowIds(r)).containsExactlyInAnyOrder(studentId, student2Id);
        assertThat(rowIds(grid(coord, "?q=ALUMNO2"))).containsExactly(student2Id);            // sin distinguir mayúsculas
        assertThat(rowIds(grid(coord, "?q=nadie"))).isEmpty();
        assertThat(api.get(api.login("visita", "ClaveUser123"), grid())).hasStatus(403);
        assertThat(api.get(student, grid())).hasStatus(403);
        assertThat(outsiderId).isNotNull();
    }

    @Test
    void aStudentSeesOnlyHerOwnGradesAndNothingHidden() {
        String task = assignment("Ensayo", 10, null);
        String hidden = manual(null, "Oculta", 10);
        String shown = manual(null, "Lección", 10);
        publish(shown);
        submitAndGrade(student, task, studentId, "9");
        submitAndGrade(student2, task, student2Id, "2");
        cellSql(hidden, studentId, "1");
        cellSql(shown, studentId, "7");
        cellSql(shown, student2Id, "3");

        MvcTestResult mine = api.get(student, me());
        assertThat(mine).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(mine, "$.root.items[*].ref")).containsExactlyInAnyOrder(task, shown);
        assertThat(TenantApi.<Object>json(mine, "$.official.value")).isEqualTo(8.0);              // (9 + 7) / 20
        assertThat(TenantApi.body(mine)).doesNotContain(student2Id).doesNotContain("Oculta").doesNotContain(hidden);
        assertThat(api.get(student2, me())).bodyJson().extractingPath("$.official.value").isEqualTo(2.5);   // (2 + 3) / 20

        assertThat(api.get(teacher, me())).hasStatus(403);                 // no es estudiante del curso
        assertThat(api.get(student, grid())).hasStatus(403);

        MvcTestResult list = api.get(student, "/api/tenant/me/grades");
        assertThat(list).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(list, "$[*].courseId")).containsExactly(courseId);
        assertThat(TenantApi.<Object>json(list, "$[0].official.value")).isEqualTo(8.0);
        assertThat(api.get(teacher, "/api/tenant/me/grades")).bodyJson().extractingPath("$").asList().isEmpty();
    }

    @Test
    void theInstitutionEquivalenceIsAppliedInTheCourseScale() {
        assertThat(api.put(admin, "/api/tenant/grading/scheme", "{\"scale\":100,\"passing\":70,\"bands\":["
                + "{\"from\":0,\"to\":69.99,\"label\":\"Inicial\"},{\"from\":70,\"to\":89.99,\"label\":\"Alcanza\"},"
                + "{\"from\":90,\"to\":100,\"label\":\"Domina\"}]}")).hasStatusOk();
        String task = assignment("Ensayo", 10, null);
        submitAndGrade(student, task, studentId, "9");
        submitAndGrade(student2, task, student2Id, "6.5");

        MvcTestResult mine = api.get(student, me());
        assertThat(TenantApi.<Object>json(mine, "$.scale")).isEqualTo(100);
        assertThat(TenantApi.<Object>json(mine, "$.official.value")).isEqualTo(90.0);
        assertThat(TenantApi.<Object>json(mine, "$.official.label")).isEqualTo("Domina");
        assertThat(TenantApi.<Object>json(mine, "$.official.passed")).isEqualTo(true);
        MvcTestResult r = grid(teacher, "");
        assertThat(TenantApi.<List<Object>>json(r, "$.rows[?(@.userId=='" + student2Id + "')].official.label")).containsExactly("Inicial");
        assertThat(TenantApi.<List<Object>>json(r, "$.rows[?(@.userId=='" + student2Id + "')].official.passed")).containsExactly(false);
    }

    /** Riesgo d: la equivalencia sale del valor exacto, como {@code passed}: 69.996 se muestra 70.00 pero es «Inicial» y no aprueba. */
    @Test
    void theEquivalenceComesFromTheExactValueLikeThePassingGrade() {
        assertThat(api.put(admin, "/api/tenant/grading/scheme", "{\"scale\":100,\"passing\":70,\"bands\":["
                + "{\"from\":0,\"to\":69.99,\"label\":\"Inicial\"},{\"from\":70,\"to\":100,\"label\":\"Alcanza\"}]}")).hasStatusOk();
        String m = manual(null, "Examen", 1000);
        publish(m);
        cellSql(m, studentId, "699.96");

        MvcTestResult mine = api.get(student, me());
        assertThat(TenantApi.<Object>json(mine, "$.official.value")).isEqualTo(70.0);
        assertThat(TenantApi.<Object>json(mine, "$.official.label")).isEqualTo("Inicial");
        assertThat(TenantApi.<Object>json(mine, "$.official.passed")).isEqualTo(false);
    }

    /** Ruling 18/19: la escala y la nota mínima propias del curso rigen en la cuadrícula, «Mis notas» y la lista; sin las bandas de otra escala. */
    @Test
    void theCourseOverrideOfScaleAndPassingGradeIsUsedEverywhere() {
        assertThat(api.put(admin, "/api/tenant/grading/scheme", "{\"scale\":100,\"passing\":70,\"courseMayOverride\":true,\"bands\":["
                + "{\"from\":0,\"to\":69.99,\"label\":\"Inicial\"},{\"from\":70,\"to\":100,\"label\":\"Alcanza\"}]}")).hasStatusOk();
        String task = assignment("Ensayo", 10, null);
        submitAndGrade(student, task, studentId, "6.5");
        assertThat(TenantApi.<Object>json(api.get(student, me()), "$.official.value")).isEqualTo(65.0);
        assertThat(api.put(teacher, base() + "/gradebook/settings", "{\"scale\":10,\"passing\":6}")).hasStatusOk();

        MvcTestResult r = grid(teacher, "");
        assertThat(TenantApi.<Object>json(r, "$.scale")).isEqualTo(10);
        assertThat(TenantApi.<Object>json(r, "$.passing")).isEqualTo(6.0);
        assertThat(rowValue(r, studentId, "official")).isEqualTo(6.5);
        assertThat(TenantApi.<List<Object>>json(r, "$.rows[?(@.userId=='" + studentId + "')].official.label")).containsExactly((Object) null);
        assertThat(TenantApi.<List<Object>>json(r, "$.rows[?(@.userId=='" + studentId + "')].official.passed")).containsExactly(true);
        MvcTestResult mine = api.get(student, me());
        assertThat(TenantApi.<Object>json(mine, "$.scale")).isEqualTo(10);
        assertThat(TenantApi.<Object>json(mine, "$.official.value")).isEqualTo(6.5);
        assertThat(TenantApi.<Object>json(mine, "$.official.label")).isNull();
        MvcTestResult list = api.get(student, "/api/tenant/me/grades");
        assertThat(TenantApi.<Object>json(list, "$[0].scale")).isEqualTo(10);
        assertThat(TenantApi.<Object>json(list, "$[0].passing")).isEqualTo(6.0);
        assertThat(TenantApi.<Object>json(list, "$[0].official.value")).isEqualTo(6.5);
        assertThat(official(studentId).ratio()).isEqualByComparingTo("0.65");               // el puerto sigue en 0..1
    }

    /** Ruling 16: una tarea que los estudiantes aún no ven (borrador) no entra en la oficial, «Mis notas» ni el puerto; sí en la vista previa. */
    @Test
    void aTaskStudentsCannotSeeYetCountsOnlyInThePreview() {
        String visible = assignment("Publicada", 10, null);
        submitAndGrade(student, visible, studentId, "8");
        var r0 = api.post(teacher, base() + "/assignments/sections/" + sectionId, "{\"title\":\"Borrador\",\"instructions\":\"Escribe.\","
                + "\"acceptFiles\":false,\"acceptText\":true,\"acceptLink\":false,\"maxPoints\":10,\"dueAt\":null}");
        assertThat(r0).hasStatus(201);
        String draft = TenantApi.json(r0, "$.itemId");
        sql("INSERT INTO assignment_submission (id, tenant_id, item_id, user_id, body_text, submitted_at, updated_at, points, graded_at) VALUES ('"
                + UUID.randomUUID() + "', '" + t.tenantId() + "', '" + draft + "', '" + studentId + "', 'x', now(), now(), 2, now())");

        MvcTestResult r = grid(teacher, "");
        assertThat(rowValue(r, studentId, "official")).isEqualTo(8.0);
        assertThat(rowValue(r, studentId, "preview")).isEqualTo(5.0);             // (8 + 2) / 20
        assertThat(cell(r, studentId, draft, "points")).isEqualTo(2.0);
        MvcTestResult mine = api.get(student, me());
        assertThat(TenantApi.<Object>json(mine, "$.official.value")).isEqualTo(8.0);
        assertThat(TenantApi.<List<String>>json(mine, "$.root.items[*].ref")).containsExactly(visible);
        assertThat(official(studentId).ratio()).isEqualByComparingTo("0.8");
    }

    // ---- CARRY: un padre PERCENT que ya no suma 100 se avisa y se sigue leyendo

    @Test
    void aPercentParentThatNoLongerSums100IsWarnedAndStillReads() {
        setRootMethod("PERCENT");
        String task = assignment("Ensayo", 10, null);
        // Ruling 20: solo tareas sin fila (0 % sin asignar) no es «no suman 100»
        MvcTestResult onlyVirtual = grid(teacher, "");
        assertThat(onlyVirtual).bodyJson().extractingPath("$.warnings").asList().isEmpty();
        assertThat(TenantApi.<Object>json(onlyVirtual, "$.categories[0].weightsSum")).isEqualTo(0.0);
        String m = manual(null, "Lección", 10);
        publish(m);
        weights(null, w(task, "60.00"), w(m, "40.00"));
        submitAndGrade(student, task, studentId, "5");
        cellSql(m, studentId, "10");
        assertThat(grid(teacher, "")).bodyJson().extractingPath("$.warnings").asList().isEmpty();
        // la fila de la tarea desaparece (como con material.ItemDeleted) y deja el 40 %
        sql("DELETE FROM gradebook_item WHERE activity_item_id = '" + task + "'");

        MvcTestResult r = grid(teacher, "");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Object>json(r, "$.warnings[0].reason")).isEqualTo("weights_must_sum_100");
        assertThat(TenantApi.<Object>json(r, "$.warnings[0].sum")).isEqualTo(40.0);
        assertThat(TenantApi.<Object>json(r, "$.categories[0].weightsSum")).isEqualTo(40.0);       // la misma suma que el aviso
        assertThat(TenantApi.<Object>json(r, "$.warnings[0].categoryId")).isEqualTo(rootId());
        assertThat(rowValue(r, studentId, "official")).isEqualTo(10.0);              // solo cuenta la lección: el reparto se reajusta
        assertThat(api.get(student, me())).hasStatusOk();
    }

    // ---- el puerto: solo lo publicado, «sin nota» no es 0, entregas sin calificar, y nunca escribe

    @Test
    void theOfficialPortReadsOnlyThePublishedPartAndNeverWrites() {
        String task = assignment("Ensayo", 10, null);
        String hidden = manual(null, "Oculta", 10);          // crea la raíz del libro
        cellSql(hidden, studentId, "10");
        assertThat(api.put(student, base() + "/assignments/" + task + "/submission", "{\"text\":\"listo\",\"linkUrl\":null,\"assetIds\":[]}")).hasStatusOk();
        sql("INSERT INTO gradebook_cell(id, tenant_id, activity_item_id, course_id, user_id, exempt, exempt_reason) VALUES ('" + UUID.randomUUID()
                + "', '" + t.tenantId() + "', '" + task + "', '" + courseId + "', '" + student2Id + "', true, 'Viaje')");

        OfficialGrade mine = official(studentId);
        assertThat(mine.ratio()).isNull();                   // la oculta no cuenta y la tarea está por calificar: sin nota, no 0
        assertThat(mine.definitive()).isFalse();
        assertThat(mine.pending()).isEqualTo(1);
        assertThat(mine.ungradedSubmissions()).isEqualTo(1);
        OfficialGrade other = official(student2Id);
        assertThat(other.ratio()).isNull();
        assertThat(other.definitive()).isTrue();             // exonerada: nada pendiente, y sigue sin nota
        assertThat(other.pending()).isZero();
        assertThat(TenantContext.runAs(t.tenantId(), () -> gradebook.exemptActivityItems(UUID.fromString(courseId), UUID.fromString(student2Id))))
                .containsExactly(UUID.fromString(task));

        // un curso sin libro todavía: se lee (en una transacción de solo lectura) sin crear nada
        String fresh = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"LEC2\",\"fullName\":\"Lectura 2\"}"), "$.id");
        Map<UUID, OfficialGrade> none = readOnly(() -> gradebook.official(UUID.fromString(fresh), List.of(UUID.fromString(studentId)), Instant.now()));
        assertThat(none.get(UUID.fromString(studentId))).isEqualTo(new OfficialGrade(null, true, 0, 0));
        assertThat(count("gradebook_category WHERE course_id = '" + fresh + "'")).isZero();
    }

    // ---- Ruling 8 (revisado): una plantilla guardada después no cambia un curso que nunca abrió su libro

    @Test
    void aTemplateSavedLaterDoesNotChangeTheGradeOfAnUntouchedCourse() {
        String a = assignment("Ensayo", 10, null);
        String b = assignment("Informe", 10, Instant.parse("2099-02-01T12:00:00Z"));
        submitAndGrade(student, a, studentId, "8");
        submitAndGrade(student, b, studentId, "4");
        assertThat(official(studentId).ratio()).isEqualByComparingTo("0.6");      // «Suma de puntos»: 12 de 20

        // con la plantilla en memoria, el Informe caería en el Trimestre 1 (100 %) y el Ensayo quedaría al 0 %: 4 de 10
        assertThat(api.put(admin, "/api/tenant/grading/template", "{\"editable\":true,\"nodes\":[{\"kind\":\"BLOCK\",\"name\":\"Trimestre 1\","
                + "\"method\":\"SUM\",\"weight\":100,\"startsOn\":\"2099-01-01\",\"endsOn\":\"2099-06-30\",\"children\":[]}]}")).hasStatusOk();
        assertThat(official(studentId).ratio()).isEqualByComparingTo("0.6");
        assertThat(count("gradebook_category WHERE course_id = '" + courseId + "'")).isZero();
        MvcTestResult mine = api.get(student, me());
        assertThat(mine).hasStatusOk();
        assertThat(TenantApi.<Object>json(mine, "$.official.value")).isEqualTo(6.0);
        assertThat(TenantApi.<Object>json(mine, "$.root.method")).isEqualTo("SUM");
        assertThat(TenantApi.<Object>json(api.get(student, "/api/tenant/me/grades"), "$[0].official.value")).isEqualTo(6.0);

        // abrir la cuadrícula crea la raíz por defecto, no la plantilla
        assertThat(rowValue(grid(teacher, ""), studentId, "official")).isEqualTo(6.0);
        assertThat(count("gradebook_category WHERE course_id = '" + courseId + "' AND kind = 'ROOT' AND method = 'SUM'")).isEqualTo(1);
        assertThat(count("gradebook_category WHERE course_id = '" + courseId + "' AND kind = 'BLOCK'")).isZero();
        assertThat(official(studentId).ratio()).isEqualByComparingTo("0.6");
    }

    // ---- rendimiento: 50 filas × 40 ítems

    @Test
    void fiftyRowsByFortyItemsReadInTime() {
        List<String> students = new ArrayList<>();
        for (int i = 0; i < 50; i++) students.add(api.createUser(admin, "masivo" + i));
        assertThat(api.post(admin, base() + "/enrollments", "{\"userIds\":[\"" + String.join("\",\"", students) + "\"],\"roleCode\":\"student\"}"))
                .hasStatus(201);
        String t1 = block("T1", "2099-01-01", "2099-06-30");
        String t2 = block("T2", "2099-07-01", "2099-12-31");
        weights(null, w(t1, "50.00"), w(t2, "50.00"));
        for (int i = 0; i < 10; i++) {
            assignment("Tarea A" + i, 10, Instant.parse("2099-02-01T12:00:00Z"));
            assignment("Tarea B" + i, 10, Instant.parse("2099-08-01T12:00:00Z"));
            publish(manual(t1, "Manual A" + i, 10));
            manual(t2, "Manual B" + i, 10);
        }
        sql("""
                INSERT INTO assignment_submission (id, tenant_id, item_id, user_id, body_text, submitted_at, updated_at, points, graded_at)
                SELECT gen_random_uuid(), '%s', a.item_id, e.user_id, 'x', now(), now(), 7, now()
                  FROM assignment_activity a JOIN course_item i ON i.id = a.item_id
                  CROSS JOIN (SELECT DISTINCT user_id FROM enrollment WHERE course_id = '%s' AND role_code = 'student') e
                 WHERE i.course_id = '%s'""".formatted(t.tenantId(), courseId, courseId));
        sql("""
                INSERT INTO gradebook_cell (id, tenant_id, item_id, course_id, user_id, points)
                SELECT gen_random_uuid(), '%s', g.id, '%s', e.user_id, 8
                  FROM gradebook_item g CROSS JOIN (SELECT DISTINCT user_id FROM enrollment WHERE course_id = '%s' AND role_code = 'student') e
                 WHERE g.course_id = '%s' AND g.source = 'MANUAL'""".formatted(t.tenantId(), courseId, courseId, courseId));

        MvcTestResult first = grid(teacher, "");
        assertThat(TenantApi.<List<Object>>json(first, "$.rows")).hasSize(50);
        assertThat(TenantApi.<List<Object>>json(first, "$.columns")).hasSize(40);
        assertThat(TenantApi.<Object>json(first, "$.totalRows")).isEqualTo(52);
        assertThat(TenantApi.<List<Object>>json(grid(teacher, "?page=1"), "$.rows")).hasSize(2);
        grid(teacher, "");
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 5; i++) {
            long start = System.nanoTime();
            assertThat(grid(teacher, "")).hasStatusOk();
            best = Math.min(best, (System.nanoTime() - start) / 1_000_000);
        }
        assertThat(best).isLessThan(300);      // objetivo de la spec; el mejor de 5 tras calentar deja margen en una máquina de CI cargada
    }

    // ---- ayudas

    String base() { return "/api/tenant/courses/" + courseId; }

    String grid() { return base() + "/gradebook"; }

    String me() { return base() + "/gradebook/me"; }

    String structure() { return base() + "/gradebook/structure"; }

    MvcTestResult grid(String token, String query) { return api.get(token, grid() + query); }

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

    /** Crea un ítem manual (nace oculto) y devuelve el id de su fila. */
    String manual(String categoryId, String name, int max) {
        MvcTestResult r = api.post(teacher, structure() + "/items", "{\"categoryId\":%s,\"source\":\"MANUAL\",\"name\":\"%s\",\"maxPoints\":%d}"
                .formatted(categoryId == null ? "null" : "\"" + categoryId + "\"", name, max));
        assertThat(r).hasStatus(201);
        return TenantApi.<List<String>>json(r, "$..items[?(@.name=='" + name + "')].id").get(0);
    }

    void publish(String itemId) {
        assertThat(api.put(teacher, structure() + "/items/" + itemId + "/publication", "{\"published\":true}")).hasStatusOk();
    }

    String rootId() { return TenantApi.json(api.get(teacher, structure()), "$.root.id"); }

    void setRootMethod(String method) {
        assertThat(api.put(teacher, structure() + "/categories/" + rootId(), "{\"name\":\"Lectura 1\",\"method\":\"" + method + "\"}")).hasStatusOk();
    }

    String block(String name, String startsOn, String endsOn) {
        if (!"PERCENT".equals(TenantApi.json(api.get(teacher, structure()), "$.root.method"))) setRootMethod("PERCENT");
        MvcTestResult r = api.post(teacher, structure() + "/categories",
                "{\"parentId\":null,\"kind\":\"BLOCK\",\"name\":\"%s\",\"method\":\"SUM\",\"startsOn\":\"%s\",\"endsOn\":\"%s\"}".formatted(name, startsOn, endsOn));
        assertThat(r).hasStatus(201);
        return TenantApi.<List<String>>json(r, "$..categories[?(@.name=='" + name + "')].id").get(0);
    }

    static String w(String id, String weight) { return "{\"id\":\"%s\",\"weight\":%s}".formatted(id, weight); }

    void weights(String parentId, String... entries) {
        assertThat(api.put(teacher, structure() + "/weights", "{\"parentId\":%s,\"weights\":[%s]}"
                .formatted(parentId == null ? "null" : "\"" + parentId + "\"", String.join(",", entries)))).hasStatusOk();
    }

    void cellSql(String itemId, String userId, String points) {
        sql("INSERT INTO gradebook_cell(id, tenant_id, item_id, course_id, user_id, points) VALUES ('" + UUID.randomUUID() + "', '" + t.tenantId()
                + "', '" + itemId + "', '" + courseId + "', '" + userId + "', " + points + ")");
    }

    void snapshot(String categoryId, String userId, String cells, String totals) {
        sql("INSERT INTO gradebook_snapshot(id, tenant_id, category_id, user_id, cells, totals) VALUES ('" + UUID.randomUUID() + "', '" + t.tenantId()
                + "', '" + categoryId + "', '" + userId + "', '" + cells + "', '" + totals + "')");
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

    OfficialGrade official(String userId) {
        return readOnly(() -> gradebook.official(UUID.fromString(courseId), List.of(UUID.fromString(userId)), Instant.now())).get(UUID.fromString(userId));
    }

    <T> T readOnly(java.util.function.Supplier<T> work) {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.setReadOnly(true);
        return TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> work.get()));
    }

    static List<String> rowIds(MvcTestResult r) {
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.rows[*].userId");
    }

    static Object rowValue(MvcTestResult r, String userId, String which) {
        List<Object> v = TenantApi.json(r, "$.rows[?(@.userId=='" + userId + "')]." + which + ".value");
        return v.isEmpty() ? null : v.get(0);
    }

    static Object rowCategory(MvcTestResult r, String userId, String categoryId) {
        List<Object> v = TenantApi.json(r, "$.rows[?(@.userId=='" + userId + "')].categories['" + categoryId + "'].official.value");
        return v.isEmpty() ? null : v.get(0);
    }

    static Object cell(MvcTestResult r, String userId, String ref, String field) {
        List<Object> v = TenantApi.json(r, "$.rows[?(@.userId=='" + userId + "')].cells['" + ref + "']." + field);
        return v.isEmpty() ? null : v.get(0);
    }

    static BigDecimal num(MvcTestResult r, String path) { return new BigDecimal(String.valueOf(TenantApi.<Object>json(r, path))); }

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
