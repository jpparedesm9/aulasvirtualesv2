package cloud.aulasvirtuales.lms.gradebook.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.gradebook.GradebookPersonChanged;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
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
 * Exportar e importar el libro en CSV (spec frente E §8, §9; Review Focus 3 y 5; Ruling 32): BOM, «;», fórmulas neutralizadas, vista
 * oficial sin lo oculto en la escala del curso, filas visibles; importar con vista previa que no escribe, decimales con coma o punto,
 * columnas ignoradas con aviso, personas de otro paralelo con error en su fila, límites, historial IMPORT y eventos solo de quien cambia.
 */
@RecordApplicationEvents
class GradebookCsvTest extends AbstractIntegrationTest {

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
        t = fixtures.provision("gbcsv");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CSV 1\",\"fullName\":\"Notas CSV\"}"), "$.id");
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

    // ---- exportar

    @Test
    void theExportIsUtf8WithBomSemicolonsAndNeutralisedFormulas() {
        assertThat(api.put(admin, "/api/tenant/grading/scheme", "{\"scale\":10,\"passing\":7,\"bands\":["
                + "{\"from\":0,\"to\":6.99,\"label\":\"Inicial\"},{\"from\":7,\"to\":10,\"label\":\"Alcanza\"}]}")).hasStatusOk();
        String m = manual(null, "=SUMA(A1)", 10);
        publish(m);
        sql("UPDATE app_user SET display_name = '@Ana; Pérez', national_id = '1712345678' WHERE id = '" + studentId + "'");
        assertThat(grade(m, studentId, "8.5")).hasStatusOk();

        MvcTestResult r = export(teacher, "official", null);
        assertThat(r).hasStatusOk();
        byte[] bytes = r.getResponse().getContentAsByteArray();
        assertThat(Arrays.copyOf(bytes, 3)).containsExactly((byte) 0xEF, (byte) 0xBB, (byte) 0xBF);
        assertThat(r.getResponse().getContentType()).startsWith("text/csv");
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(r.getResponse().getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"calificaciones-csv-1-official.csv\"");
        List<String> lines = lines(r);
        assertThat(lines.get(0)).isEqualTo("Usuario;Nombre;Cédula;'=SUMA(A1);Total del curso;Equivalencia");
        assertThat(line(lines, "alumna")).isEqualTo("alumna;\"'@Ana; Pérez\";1712345678;\"8,50\";\"8,50\";Alcanza");
        assertThat(line(lines, "alumno2")).isEqualTo("alumno2;Usuario alumno2;;;;");          // sin nota: vacío, nunca 0
        assertThat(lines).hasSize(3);
    }

    @Test
    void theOfficialViewLeavesOutHiddenItemsAndFullIsTheTeachersPreview() {
        String a = manual(null, "Lección", 10);
        publish(a);
        String b = manual(null, "Oculta", 10);
        assertThat(grade(a, studentId, "8")).hasStatusOk();
        assertThat(grade(b, studentId, "2")).hasStatusOk();

        List<String> official = lines(export(teacher, "official", null));
        assertThat(official.get(0)).isEqualTo("Usuario;Nombre;Lección;Total del curso;Equivalencia");      // sin cédula: nadie la tiene
        assertThat(line(official, "alumna")).isEqualTo("alumna;Usuario alumna;\"8,00\";\"8,00\";");
        List<String> full = lines(export(teacher, "full", null));
        assertThat(full.get(0)).isEqualTo("Usuario;Nombre;Lección;Oculta;Total del curso;Equivalencia");
        assertThat(line(full, "alumna")).isEqualTo("alumna;Usuario alumna;\"8,00\";\"2,00\";\"5,00\";");
        assertThat(lines(export(teacher, null, null)).get(0)).isEqualTo(official.get(0));             // oficial por defecto
        assertThat(export(teacher, "otra", null)).hasStatus(422);
    }

    @Test
    void theOfficialExportUsesTheCourseScaleOverrideAndLeavesNoGradeBlank() {
        assertThat(api.put(admin, "/api/tenant/grading/scheme", "{\"scale\":100,\"passing\":70,\"courseMayOverride\":true,\"bands\":["
                + "{\"from\":0,\"to\":69.99,\"label\":\"Inicial\"},{\"from\":70,\"to\":100,\"label\":\"Alcanza\"}]}")).hasStatusOk();
        assertThat(api.put(teacher, base() + "/gradebook/settings", "{\"scale\":10,\"passing\":6}")).hasStatusOk();
        percentRoot();
        String cat = category("Parcial", "SUM");
        weights(null, w(cat, "100.00"));
        String m = manual(cat, "Examen", 20);
        publish(m);
        assertThat(grade(m, studentId, "13")).hasStatusOk();

        List<String> lines = lines(export(teacher, "official", null));
        assertThat(lines.get(0)).isEqualTo("Usuario;Nombre;Examen;Total: Parcial;Total del curso;Equivalencia");
        assertThat(line(lines, "alumna")).isEqualTo("alumna;Usuario alumna;\"13,00\";\"6,50\";\"6,50\";");     // 13/20 en escala 10
        assertThat(line(lines, "alumno2")).isEqualTo("alumno2;Usuario alumno2;;;;");
    }

    @Test
    void theExportHasOnlyTheRowsTheViewerSees() {
        manual(null, "Lección", 10);
        String groupA = TenantApi.json(api.post(admin, base() + "/groups", "{\"name\":\"A\"}"), "$.id");
        String groupB = TenantApi.json(api.post(admin, base() + "/groups", "{\"name\":\"B\"}"), "$.id");
        String profeAId = api.createUser(admin, "profea");
        enrol(profeAId, "assistant");
        members(groupA, studentId, profeAId);
        members(groupB, student2Id);
        assertThat(api.put(admin, base() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        String profeA = api.login("profea", "ClaveUser123");

        assertThat(users(lines(export(profeA, "full", null)))).containsExactly("alumna");
        assertThat(users(lines(export(teacher, "full", null)))).containsExactlyInAnyOrder("alumna", "alumno2");
        assertThat(users(lines(export(teacher, "full", groupB)))).containsExactly("alumno2");
        String coordId = api.createUser(admin, "coordina");
        grantAtCourse(coordId, "grades:viewall");
        assertThat(users(lines(export(api.login("coordina", "ClaveUser123"), "official", null)))).containsExactlyInAnyOrder("alumna", "alumno2");
        assertThat(export(student, "official", null)).hasStatus(403);
    }

    // ---- importar: decimales, separador, etiquetas

    @Test
    void commaAndPointDecimalsAreBoth850AndThreeDecimalsIsAnErrorWhileThePreviewWritesNothing() {
        String m = manual(null, "Lección", 10);
        String p = manual(null, "Prueba", 10);
        String csv = "usuario;Lección\r\nalumna;8,5\r\nalumno2;8.5\r\n";

        MvcTestResult preview = preview(teacher, csv);
        assertThat(preview).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(preview, "$.rows[*].outcome")).containsExactly("CHANGES", "CHANGES");
        assertThat(TenantApi.<List<Object>>json(preview, "$.rows[*].cells[0].value")).containsExactly("8.50", "8.50");
        assertThat(TenantApi.<List<Object>>json(preview, "$.rows[*].cells[0].itemId")).containsExactly(m, m);
        assertThat(count("gradebook_cell")).isZero();
        assertThat(count("gradebook_cell_history")).isZero();

        assertThat(apply(teacher, csv)).hasStatusOk();
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(8.5);
        assertThat(cell(grid(), student2Id, m, "points")).isEqualTo(8.5);

        // «8,555»: error de 2 decimales en su celda; la fila entera no se aplica (como la carga de usuarios) y las demás sí
        String bad = "usuario;Lección;Prueba\r\nalumna;8,555;7\r\nalumno2;;9\r\n";
        MvcTestResult checked = preview(teacher, bad);
        assertThat(TenantApi.<Object>json(checked, "$.rows[0].outcome")).isEqualTo("ERROR");
        assertThat(TenantApi.<List<Object>>json(checked, "$.rows[0].cells[?(@.itemId=='" + m + "')].problem")).containsExactly("too_many_decimals");
        assertThat(TenantApi.<Object>json(checked, "$.summary.errorRows")).isEqualTo(1);
        MvcTestResult applied = apply(teacher, bad);
        assertThat(applied).hasStatusOk();
        assertThat(TenantApi.<Object>json(applied, "$.summary.changedCells")).isEqualTo(1);
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(8.5);
        assertThat(cell(grid(), studentId, p, "points")).isNull();
        assertThat(cell(grid(), student2Id, p, "points")).isEqualTo(9.0);
        // otros valores que no son puntos
        MvcTestResult others = preview(teacher, "usuario;Lección\r\nalumna;10,01\r\nalumno2;-1\r\n");
        assertThat(TenantApi.<List<Object>>json(others, "$.rows[*].cells[0].problem")).containsExactly("above_max", "not_a_number");
    }

    @Test
    void theSeparatorIsSniffedFromTheHeaderAndQuotedCommaDecimalsAndEmailsWork() {
        String m = manual(null, "Lección, parte 1", 10);
        String csv = "correo,\"Lección, parte 1\"\r\n" + email("alumna") + ",\"8,5\"\r\n\r\n" + email("ALUMNO2") + ",7\r\n";
        MvcTestResult r = apply(teacher, csv);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(r, "$.rows[*].line")).containsExactly(2, 4);          // la línea en blanco cuenta
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(8.5);
        assertThat(cell(grid(), student2Id, m, "points")).isEqualTo(7.0);
    }

    @Test
    void aQualitativeCellTakesOneOfItsLabelsIgnoringCase() {
        String q = qualitative(null, "Comportamiento", "Muy bien", "Bien", "Regular");
        MvcTestResult r = apply(teacher, "﻿usuario;Comportamiento\r\nalumna;muy BIEN\r\nalumno2;Excelente\r\n");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Object>json(r, "$.rows[0].cells[0].value")).isEqualTo("Muy bien");
        assertThat(TenantApi.<Object>json(r, "$.rows[1].cells[0].problem")).isEqualTo("not_a_label");
        assertThat(cell(grid(), studentId, q, "label")).isEqualTo("Muy bien");
        assertThat(cell(grid(), student2Id, q, "label")).isNull();
    }

    // ---- importar: columnas y personas

    @Test
    void taskTotalAndUnknownColumnsAreIgnoredWithAWarning() {
        String task = assignment("Ensayo", 10, null);
        String m = manual(null, "Lección", 10);
        String csv = "usuario;Nombre;Ensayo;Lección;Total del curso;Equivalencia;Columna rara\r\nalumna;Ana;9;7;8;Alcanza;x\r\n";

        MvcTestResult r = apply(teacher, csv);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(r, "$.warnings[*].column")).containsExactly("Ensayo", "Total del curso", "Equivalencia", "Columna rara");
        assertThat(TenantApi.<List<Object>>json(r, "$.warnings[*].reason"))
                .containsExactly("activity_column", "total_column", "total_column", "unknown_column");
        assertThat(TenantApi.<Object>json(r, "$.rows[0].outcome")).isEqualTo("CHANGES");
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(7.0);
        assertThat(cell(grid(), studentId, task, "state")).isEqualTo("PENDING");            // la nota de la tarea no se toca
    }

    @Test
    void aPersonOfAnotherGroupOrNotAStudentIsAnErrorOnItsRow() {
        String m = manual(null, "Lección", 10);
        String groupA = TenantApi.json(api.post(admin, base() + "/groups", "{\"name\":\"A\"}"), "$.id");
        String groupB = TenantApi.json(api.post(admin, base() + "/groups", "{\"name\":\"B\"}"), "$.id");
        String profeAId = api.createUser(admin, "profea");
        enrol(profeAId, "assistant");
        members(groupA, studentId, profeAId);
        members(groupB, student2Id);
        assertThat(api.put(admin, base() + "/groups/mode", "{\"mode\":\"SEPARATE\"}")).hasStatusOk();
        String profeA = api.login("profea", "ClaveUser123");
        String csv = "usuario;Lección\r\nalumna;8\r\nalumno2;9\r\nprofe;5\r\nnadie;5\r\n;4\r\nalumna;6\r\n";

        MvcTestResult preview = preview(profeA, csv);
        assertThat(TenantApi.<List<Object>>json(preview, "$.rows[*].outcome")).containsExactly("CHANGES", "ERROR", "ERROR", "ERROR", "ERROR", "ERROR");
        assertThat(TenantApi.<List<Object>>json(preview, "$.rows[*].problems[0]"))
                .containsExactly("person_not_found", "person_not_found", "person_not_found", "person_required", "duplicate_person");
        assertThat(TenantApi.<Object>json(preview, "$.rows[1].userId")).isNull();          // ni siquiera se dice quién es
        assertThat(apply(profeA, csv)).hasStatusOk();
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(8.0);
        assertThat(count("gradebook_cell WHERE user_id = '" + student2Id + "'")).isZero();
    }

    // ---- importar: límites y permisos

    @Test
    void moreThan5000RowsOrMoreThan2MiBIs422() {
        manual(null, "Lección", 10);
        StringBuilder many = new StringBuilder("usuario;Lección\r\n");
        for (int i = 0; i < 5001; i++) many.append("u").append(i).append(";1\r\n");
        tooBig(preview(teacher, many.toString()), "too-many-rows");
        tooBig(apply(teacher, many.toString()), "too-many-rows");

        byte[] big = ("usuario;Lección\r\nalumna;1;" + "x".repeat(2 * 1024 * 1024) + "\r\n").getBytes(StandardCharsets.UTF_8);
        tooBig(postBytes(teacher, base() + "/gradebook/import/preview", big), "too-large");
        tooBig(postBytes(teacher, base() + "/gradebook/import", big), "too-large");

        tooBig(apply(teacher, "nombre;Lección\r\nAna;1\r\n"), "no-person-column");
        tooBig(apply(teacher, "usuario;Lección\r\nnadie;1\r\n"), "no-valid-rows");
        assertThat(count("gradebook_cell")).isZero();
    }

    @Test
    void importingNeedsGradingAndAWritableCourse() {
        String m = manual(null, "Lección", 10);
        String csv = "usuario;Lección\r\nalumna;8\r\n";
        String coordId = api.createUser(admin, "coordina");
        grantAtCourse(coordId, "grades:viewall");
        String coord = api.login("coordina", "ClaveUser123");
        assertThat(preview(coord, csv)).hasStatus(403);
        assertThat(apply(coord, csv)).hasStatus(403);
        assertThat(apply(student, csv)).hasStatus(403);

        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, base(), "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
        assertThat(apply(teacher, csv)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("COURSE_READ_ONLY");
        assertThat(count("gradebook_cell WHERE item_id = '" + m + "'")).isZero();
    }

    // ---- importar: historial, eventos, celdas vacías y bloque cerrado

    @Test
    void eachChangedCellLeavesOneImportHistoryRowAndOnlyChangedPeoplePublish() {
        String m = manual(null, "Lección", 10);
        String p = manual(null, "Prueba", 10);
        String q = qualitative(null, "Actitud", "A", "B");
        assertThat(grade(m, studentId, "6")).hasStatusOk();
        assertThat(grade(m, student2Id, "5")).hasStatusOk();
        events.clear();

        // alumna: Lección vacía (sin cambio), Prueba y Actitud cambian; alumno2: el mismo 5 escrito «5,00» (sin cambio)
        MvcTestResult r = apply(teacher, "usuario;Lección;Prueba;Actitud\r\nalumna;;7;b\r\nalumno2;5,00;;\r\n");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Object>json(r, "$.summary.changedCells")).isEqualTo(2);
        assertThat(TenantApi.<List<Object>>json(r, "$.rows[*].outcome")).containsExactly("CHANGES", "UNCHANGED");
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(6.0);                 // en blanco = sin cambio, nunca borra
        assertThat(cell(grid(), studentId, p, "points")).isEqualTo(7.0);
        assertThat(cell(grid(), studentId, q, "label")).isEqualTo("B");
        assertThat(count("gradebook_cell_history WHERE source = 'IMPORT'")).isEqualTo(2);
        assertThat(count("gradebook_cell_history WHERE source = 'IMPORT' AND user_id = '" + studentId + "'")).isEqualTo(2);
        assertThat(count("gradebook_cell_history WHERE user_id = '" + student2Id + "'")).isEqualTo(1);       // solo la de la cuadrícula
        MvcTestResult h = api.get(teacher, base() + "/gradebook/cells/history?ref=" + p + "&userId=" + studentId);
        assertThat(TenantApi.<List<Object>>json(h, "$[*].source")).containsExactly("IMPORT");
        assertThat(TenantApi.<Object>json(h, "$[0].actorId")).isEqualTo(teacherId);
        List<GradebookPersonChanged> published = events.stream(GradebookPersonChanged.class).toList();
        assertThat(published).hasSize(2).allSatisfy(e -> {                                // un evento por celda cambiada
            assertThat(e.userId()).isEqualTo(UUID.fromString(studentId));
            assertThat(e.courseId()).isEqualTo(UUID.fromString(courseId));
        });

        // la misma importación otra vez no cambia nada: ni historial ni eventos
        events.clear();
        MvcTestResult again = apply(teacher, "usuario;Lección;Prueba;Actitud\r\nalumna;;7;b\r\nalumno2;5,00;;\r\n");
        assertThat(TenantApi.<Object>json(again, "$.summary.changedCells")).isEqualTo(0);
        assertThat(count("gradebook_cell_history WHERE source = 'IMPORT'")).isEqualTo(2);
        assertThat(events.stream(GradebookPersonChanged.class)).isEmpty();
    }

    @Test
    void aCellOfAClosedBlockIsAnErrorOnlyIfItsValueChanges() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        String t2 = block("Trimestre 2", "SUM", "2099-07-01", "2099-12-31");
        weights(null, w(t1, "50.00"), w(t2, "50.00"));
        String inBlock = manual(t1, "Lección", 10);
        String open = manual(t2, "Abierta", 10);
        assertThat(grade(inBlock, studentId, "7")).hasStatusOk();
        assertThat(api.post(teacher, base() + "/gradebook/blocks/" + t1 + "/close", "{}")).hasStatusOk();     // alumno2 queda con 0 en la foto
        // Ruling 44: quien se matriculó después del cierre no tiene foto del bloque y sí se importa allí
        String lateId = api.createUser(admin, "tardia");
        enrol(lateId, "student");

        String csv = "usuario;Lección;Abierta\r\nalumna;7;9\r\nalumno2;8;9\r\ntardia;6;9\r\n";
        MvcTestResult preview = preview(teacher, csv);
        assertThat(TenantApi.<List<Object>>json(preview, "$.rows[*].outcome")).containsExactly("CHANGES", "ERROR", "CHANGES");
        assertThat(TenantApi.<List<Object>>json(preview, "$.rows[0].cells[*].outcome")).containsExactly("SAME", "CHANGE");
        assertThat(TenantApi.<List<Object>>json(preview, "$.rows[1].cells[?(@.itemId=='" + inBlock + "')].problem")).containsExactly("block_closed");
        assertThat(TenantApi.<List<Object>>json(preview, "$.rows[2].cells[*].outcome")).containsExactly("CHANGE", "CHANGE");

        assertThat(apply(teacher, csv)).hasStatusOk();
        assertThat(cell(grid(), studentId, open, "points")).isEqualTo(9.0);
        assertThat(count("gradebook_cell WHERE user_id = '" + student2Id + "'")).isZero();
        assertThat(count("gradebook_cell_history WHERE ref = '" + inBlock + "' AND source = 'IMPORT'")).isEqualTo(1);
        assertThat(cell(grid(), lateId, inBlock, "points")).isEqualTo(6.0);
    }

    /**
     * Ruling 29 en la exportación oficial: dentro de un bloque cerrado las columnas son las que veían los estudiantes al cerrar, como en «Mis
     * notas»; una tarea que era borrador al cerrar y se publica después no aparece, y una que se oculta después sigue con su valor.
     */
    @Test
    void theOfficialExportOfAClosedBlockListsTheColumnsVisibleAtClose() {
        String t1 = block("Trimestre 1", "SUM", "2099-01-01", "2099-06-30");
        weights(null, w(t1, "100.00"));
        Instant march = Instant.parse("2099-03-01T12:00:00Z");
        String visible = assignment("Visible", 10, march);
        String hiddenLater = assignment("Se oculta", 10, march);
        var r0 = api.post(teacher, base() + "/assignments/sections/" + sectionId, "{\"title\":\"Borrador\",\"instructions\":\"Escribe.\","
                + "\"acceptFiles\":false,\"acceptText\":true,\"acceptLink\":false,\"maxPoints\":10,\"dueAt\":\"" + march + "\"}");
        assertThat(r0).hasStatus(201);
        String draft = TenantApi.json(r0, "$.itemId");
        assertThat(api.put(student, base() + "/assignments/" + visible + "/submission", "{\"text\":\"listo\",\"linkUrl\":null,\"assetIds\":[]}")).hasStatusOk();
        assertThat(api.put(teacher, base() + "/assignments/" + visible + "/submissions/" + studentId + "/grade", "{\"points\":8}")).hasStatusOk();
        assertThat(api.post(teacher, base() + "/gradebook/blocks/" + t1 + "/close", "{}")).hasStatusOk();

        assertThat(api.put(teacher, "/api/tenant/items/" + draft + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        assertThat(api.put(teacher, "/api/tenant/items/" + hiddenLater + "/publication", "{\"status\":\"DRAFT\"}")).hasStatusOk();
        List<String> official = lines(export(teacher, "official", null));
        List<String> header = List.of(official.get(0).split(";"));
        assertThat(header).contains("Visible", "Se oculta").doesNotContain("Borrador");
        List<String> row = List.of(line(official, "alumna").split(";", -1));
        assertThat(row.get(header.indexOf("Visible"))).isEqualTo("\"8,00\"");
        assertThat(row.get(header.indexOf("Se oculta"))).isEqualTo("\"0,00\"");
        assertThat(row.get(header.indexOf("Total del curso"))).isEqualTo("\"4,00\"");    // la foto: 8 / 20, sin el borrador
        // la vista completa del docente sigue con todas
        assertThat(lines(export(teacher, "full", null)).get(0)).contains("Borrador");
    }

    // ---- ronda de corrección 1

    /** Ruling 36: {@code grades:viewall} sin calificar exporta también la vista completa; el permiso va antes que la vista. */
    @Test
    void viewAllWithoutGradingExportsTheFullViewAndThePermissionComesBeforeTheView() {
        String a = manual(null, "Lección", 10);
        publish(a);
        manual(null, "Oculta", 10);
        String coordId = api.createUser(admin, "coordina");
        grantAtCourse(coordId, "grades:viewall");
        String coord = api.login("coordina", "ClaveUser123");
        assertThat(lines(export(coord, "full", null)).get(0)).isEqualTo("Usuario;Nombre;Lección;Oculta;Total del curso;Equivalencia");
        assertThat(export(student, "otra", null)).hasStatus(403);
        assertThat(export(teacher, "otra", null)).hasStatus(422);
    }

    /** Ruling 36: el navegador etiqueta un .csv como Excel u octetos; se lee igual, como texto CSV. */
    @Test
    void anUploadTypedAsExcelOrOctetStreamIsReadAsCsv() {
        String m = manual(null, "Lección", 10);
        byte[] one = "usuario;Lección\r\nalumna;8,5\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] two = "usuario;Lección\r\nalumno2;7\r\n".getBytes(StandardCharsets.UTF_8);
        assertThat(postTyped(teacher, base() + "/gradebook/import/preview", "application/vnd.ms-excel", one)).hasStatusOk();
        assertThat(postTyped(teacher, base() + "/gradebook/import", "application/vnd.ms-excel", one)).hasStatusOk();
        assertThat(postTyped(teacher, base() + "/gradebook/import", "application/octet-stream", two)).hasStatusOk();
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(8.5);
        assertThat(cell(grid(), student2Id, m, "points")).isEqualTo(7.0);
    }

    /** Un nombre con salto de línea se exporta entre comillas y vuelve a entrar sin errores ni filas inyectadas. */
    @Test
    void anExportedNameWithALineBreakReimportsCleanlyAndInjectsNoRow() {
        String m = manual(null, "Lección", 10);
        assertThat(grade(m, studentId, "8")).hasStatusOk();
        assertThat(grade(m, student2Id, "6")).hasStatusOk();
        sql("UPDATE app_user SET display_name = 'Ana' || chr(10) || 'alumno2;;5;' WHERE id = '" + studentId + "'");
        byte[] exported = export(teacher, "full", null).getResponse().getContentAsByteArray();

        MvcTestResult r = postBytes(teacher, base() + "/gradebook/import", exported);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Object>json(r, "$.summary.errorRows")).isEqualTo(0);
        assertThat(TenantApi.<Object>json(r, "$.summary.rows")).isEqualTo(2);
        assertThat(TenantApi.<List<Object>>json(r, "$.rows[*].outcome")).containsExactly("UNCHANGED", "UNCHANGED");
        assertThat(cell(grid(), student2Id, m, "points")).isEqualTo(6.0);
        // una comilla que no se cierra deja su fila como error y la lectura sigue
        MvcTestResult broken = preview(teacher, "usuario;Lección\r\nalumna;\"8\r\nalumno2;7\r\n");
        assertThat(TenantApi.<List<Object>>json(broken, "$.rows[*].problems[0]")).containsExactly("parse_error");
        assertThat(TenantApi.<List<Object>>json(broken, "$.rows[*].outcome")).containsExactly("ERROR", "CHANGES");
    }

    /** Las columnas de la persona de la exportación nunca se leen como un ítem que se llame igual. */
    @Test
    void anItemNamedLikeAnIdentityColumnDoesNotCaptureIt() {
        String n = manual(null, "Nombre", 10);
        assertThat(grade(n, studentId, "7")).hasStatusOk();
        byte[] exported = export(teacher, "full", null).getResponse().getContentAsByteArray();
        MvcTestResult again = postBytes(teacher, base() + "/gradebook/import", exported);
        assertThat(again).hasStatusOk();
        assertThat(TenantApi.<Object>json(again, "$.summary.errorRows")).isEqualTo(0);
        assertThat(TenantApi.<List<Object>>json(again, "$.warnings[*].reason")).containsOnly("total_column");

        // con una sola columna «Nombre», es la de la persona: el ítem no se importa y se avisa
        MvcTestResult alone = apply(teacher, "usuario;Nombre\r\nalumna;9\r\n");
        assertThat(TenantApi.<List<Object>>json(alone, "$.warnings[*].reason")).containsExactly("ambiguous_column");
        assertThat(cell(grid(), studentId, n, "points")).isEqualTo(7.0);
        // con otra columna de ítem, «Nombre» es el nombre de la persona: sin aviso espurio de un ítem que el archivo no trae
        String p = manual(null, "Prueba", 10);
        MvcTestResult withOther = apply(teacher, "usuario;Nombre;Prueba\r\nalumna;Ana;6\r\n");
        assertThat(withOther).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(withOther, "$.warnings")).isEmpty();
        assertThat(cell(grid(), studentId, p, "points")).isEqualTo(6.0);
        assertThat(cell(grid(), studentId, n, "points")).isEqualTo(7.0);
        // «Usuario» repetida: la primera es la persona, la segunda el ítem que se llama así
        String u = manual(null, "Usuario", 10);
        assertThat(apply(teacher, "Usuario;Usuario\r\nalumna;4\r\n")).hasStatusOk();
        assertThat(cell(grid(), studentId, u, "points")).isEqualTo(4.0);
    }

    /** NFC en los dos lados: «Lección» y «Sí» escritos con la tilde combinada (macOS) son el ítem y la etiqueta. */
    @Test
    void decomposedAccentsMatchItemsAndLabels() {
        String m = manual(null, "Lección", 10);
        String q = qualitative(null, "Asistió", "Sí", "No");
        String nfd = "usuario;Leccio\u0301n;Asistio\u0301\r\nalumna;8;Si\u0301\r\n";
        MvcTestResult r = apply(teacher, nfd);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(r, "$.warnings")).isEmpty();
        assertThat(cell(grid(), studentId, m, "points")).isEqualTo(8.0);
        assertThat(cell(grid(), studentId, q, "label")).isEqualTo("Sí");
    }

    /** Con coma decimal en el archivo, «1.000» es ambiguo (¿mil?) y no se lee como 1.00; sin coma decimal, es 1.00. */
    @Test
    void aPointWithThreeDigitsIsAmbiguousWhenTheFileUsesCommaDecimals() {
        String m = manual(null, "Examen", 1000);
        MvcTestResult r = preview(teacher, "usuario;Examen\r\nalumna;1.000\r\nalumno2;8,5\r\n");
        assertThat(TenantApi.<List<Object>>json(r, "$.rows[*].cells[0].problem")).containsExactly("not_a_number", null);
        assertThat(TenantApi.<Object>json(r, "$.rows[1].cells[0].value")).isEqualTo("8.50");
        MvcTestResult points = preview(teacher, "usuario;Examen\r\nalumna;1.000\r\nalumno2;8.5\r\n");
        assertThat(TenantApi.<List<Object>>json(points, "$.rows[*].cells[0].value")).containsExactly("1.00", "8.50");
        assertThat(count("gradebook_cell WHERE item_id = '" + m + "'")).isZero();
    }

    @Test
    void ambiguousAndRepeatedColumnsAreIgnoredWithAWarning() {
        percentRoot();
        String c1 = category("Uno", "SUM");
        String c2 = category("Dos", "SUM");
        weights(null, w(c1, "50.00"), w(c2, "50.00"));
        manual(c1, "Lección", 10);
        manual(c2, "Lección", 10);
        String p = manual(c1, "Prueba", 10);
        MvcTestResult r = apply(teacher, "usuario;Lección;Prueba;Prueba\r\nalumna;8;7;9\r\n");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<Object>>json(r, "$.warnings[*].reason")).containsExactly("ambiguous_column", "duplicate_column");
        assertThat(TenantApi.<List<Object>>json(r, "$.warnings[*].position")).containsExactly(2, 4);
        assertThat(cell(grid(), studentId, p, "points")).isEqualTo(7.0);                      // la primera columna «Prueba»
        assertThat(count("gradebook_cell WHERE user_id = '" + studentId + "'")).isEqualTo(1);  // ninguna «Lección»
    }

    @Test
    void moreThan1000HeaderColumnsIs422() {
        tooBig(preview(teacher, "usuario" + ";x".repeat(GradebookCsv.MAX_COLUMNS) + "\r\nalumna\r\n"), "too-many-columns");
        assertThat(preview(teacher, "usuario" + ";x".repeat(GradebookCsv.MAX_COLUMNS - 1) + "\r\nalumna\r\n")).hasStatusOk();
    }

    // ---- ayudas

    MvcTestResult postTyped(String token, String uri, String contentType, byte[] body) {
        return mvc.post().uri(uri).header("Host", t.host()).header("Authorization", "Bearer " + token).contentType(contentType).content(body).exchange();
    }

    String base() { return "/api/tenant/courses/" + courseId; }

    String structure() { return base() + "/gradebook/structure"; }

    MvcTestResult grid() { return api.get(teacher, base() + "/gradebook"); }

    MvcTestResult export(String token, String view, String group) {
        StringBuilder q = new StringBuilder(base() + "/gradebook/export.csv?x=1");
        if (view != null) q.append("&view=").append(view);
        if (group != null) q.append("&group=").append(group);
        return api.get(token, q.toString());
    }

    MvcTestResult preview(String token, String csv) { return api.postCsv(token, base() + "/gradebook/import/preview", csv); }

    MvcTestResult apply(String token, String csv) { return api.postCsv(token, base() + "/gradebook/import", csv); }

    MvcTestResult postBytes(String token, String uri, byte[] body) {
        return mvc.post().uri(uri).header("Host", t.host()).header("Authorization", "Bearer " + token).contentType("text/csv").content(body).exchange();
    }

    static void tooBig(MvcTestResult r, String reason) {
        assertThat(r).hasStatus(422);
        assertThat(TenantApi.<Object>json(r, "$.code")).isEqualTo("IMPORT_FILE_INVALID");
        assertThat(TenantApi.<Object>json(r, "$.reason")).isEqualTo(reason);
    }

    static List<String> lines(MvcTestResult r) {
        assertThat(r).hasStatusOk();
        byte[] bytes = r.getResponse().getContentAsByteArray();
        return List.of(new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8).split("\r\n"));
    }

    static String line(List<String> lines, String username) {
        return lines.stream().filter(l -> l.startsWith(username + ";")).findFirst().orElseThrow();
    }

    static List<String> users(List<String> lines) {
        return lines.subList(1, lines.size()).stream().map(l -> l.substring(0, l.indexOf(';'))).toList();
    }

    String email(String username) { return username + "@" + t.host().split("\\.")[0] + ".test"; }

    MvcTestResult grade(String itemId, String userId, String points) {
        Object version = cell(grid(), userId, itemId, "version");
        return api.put(teacher, base() + "/gradebook/cells", "{\"itemId\":\"%s\",\"userId\":\"%s\",\"points\":%s,\"version\":%s}"
                .formatted(itemId, userId, points, version == null ? 0 : version));
    }

    static Object cell(MvcTestResult r, String userId, String ref, String field) {
        assertThat(r).hasStatusOk();
        List<Object> v = TenantApi.json(r, "$.rows[?(@.userId=='" + userId + "')].cells['" + ref + "']." + field);
        return v.isEmpty() ? null : v.get(0);
    }

    void enrol(String userId, String role) {
        assertThat(api.post(admin, base() + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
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

    void publish(String itemId) {
        assertThat(api.put(teacher, structure() + "/items/" + itemId + "/publication", "{\"published\":true}")).hasStatusOk();
    }

    void percentRoot() {
        if (!"PERCENT".equals(TenantApi.json(api.get(teacher, structure()), "$.root.method"))) {
            String root = TenantApi.json(api.get(teacher, structure()), "$.root.id");
            assertThat(api.put(teacher, structure() + "/categories/" + root, "{\"name\":\"Notas CSV\",\"method\":\"PERCENT\"}")).hasStatusOk();
        }
    }

    String category(String name, String method) {
        MvcTestResult r = api.post(teacher, structure() + "/categories",
                "{\"parentId\":null,\"kind\":\"CATEGORY\",\"name\":\"%s\",\"method\":\"%s\"}".formatted(name, method));
        assertThat(r).hasStatus(201);
        return TenantApi.<List<String>>json(r, "$..categories[?(@.name=='" + name + "')].id").get(0);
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
