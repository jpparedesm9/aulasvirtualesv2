package cloud.aulasvirtuales.lms.gradebook.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.ScormFixtures;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * El módulo SCORM en el calificador, con su fuente real (spec §5): su columna junto a la de una tarea y a la de un cuestionario; un
 * módulo abierto frena el cierre de un bloque; uno cerrado sin intentos con nota cuenta 0.
 */
class ScormGradebookTest extends ScormFixtures {

    @Test
    void scormColumnBesideAssignmentAndQuiz() {
        String task = assignment("Ensayo");
        var q = api.post(teacher, base() + "/quizzes/sections/" + section(courseId), "{\"title\":\"Parcial\"}");
        assertThat(q).as(TenantApi.body(q)).hasStatus(201);
        String quiz = TenantApi.json(q, "$.itemId");
        publish(quiz);
        String scorm = playableActivity("Módulo", "una-12-sin-maestria");
        var launch = launched(student, scorm);
        committed(student, scorm, TenantApi.json(launch, "$.attemptId"), TenantApi.json(launch, "$.startScoId"), 1,
                "{\"cmi.core.lesson_status\":\"completed\",\"cmi.core.score.raw\":\"85\"}");

        MvcTestResult g = grid();
        assertThat(TenantApi.<List<String>>json(g, "$.columns[?(@.ref=='" + task + "')].kind")).containsExactly("ASSIGNMENT");
        assertThat(TenantApi.<List<String>>json(g, "$.columns[?(@.ref=='" + quiz + "')].kind")).containsExactly("QUIZ");
        assertThat(TenantApi.<List<String>>json(g, "$.columns[?(@.ref=='" + scorm + "')].kind")).containsExactly("SCORM");
        assertThat(TenantApi.<List<Object>>json(g, "$.columns[?(@.ref=='" + scorm + "')].marksVisible")).containsExactly(true);
        assertThat(cell(g, scorm, "state")).isEqualTo("GRADED");
        assertThat(((Number) cell(g, scorm, "points")).doubleValue()).isEqualTo(8.5);
        assertThat(cell(g, task, "state")).isEqualTo("PENDING");
        assertThat(TenantApi.<List<String>>json(api.get(student, base() + "/gradebook/me"), "$.root.items[*].ref")).contains(task, scorm);
    }

    @Test
    void openScormBlocksClosingTheBlock() {
        String block = block();
        String scorm = playableActivity("Módulo", "una-12-sin-maestria");
        Instant until = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        configure(scorm, "{\"closeAt\":\"%s\"}".formatted(until));

        MvcTestResult open = close(block);
        assertThat(open).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("GRADEBOOK_OPEN_ACTIVITIES");
        assertThat(TenantApi.<List<String>>json(open, "$.open[*].activityItemId")).containsExactly(scorm);
        assertThat(Instant.parse(TenantApi.<String>json(open, "$.open[0].until"))).isEqualTo(until);

        // ya cerrado, el bloque se cierra
        tenantSql(j -> j.update("UPDATE scorm_activity SET close_at = now() - interval '1 minute' WHERE item_id = ?::uuid", scorm));
        assertThat(close(block)).hasStatusOk();
    }

    @Test
    void missedCountsZero() {
        String task = assignment("Ensayo");
        assertThat(api.put(student, base() + "/assignments/" + task + "/submission", "{\"text\":\"listo\",\"linkUrl\":null,\"assetIds\":[]}"))
                .hasStatusOk();
        assertThat(api.put(teacher, base() + "/assignments/" + task + "/submissions/" + studentId + "/grade", "{\"points\":8}")).hasStatusOk();
        String scorm = playableActivity("Módulo", "una-12-sin-maestria");
        tenantSql(j -> j.update("UPDATE scorm_activity SET close_at = now() - interval '1 minute' WHERE item_id = ?::uuid", scorm));

        MvcTestResult g = grid();
        assertThat(cell(g, scorm, "state")).isEqualTo("MISSED");
        assertThat(row(g, "official.value")).isEqualTo(4.0);                   // 8 / 20: el módulo cerrado sin intentos vale 0
    }

    // ------------------------------------------------------------------ ayudas

    private String base() { return "/api/tenant/courses/" + courseId; }

    private MvcTestResult grid() {
        MvcTestResult r = api.get(teacher, base() + "/gradebook");
        assertThat(r).hasStatusOk();
        return r;
    }

    private MvcTestResult close(String block) { return api.post(teacher, base() + "/gradebook/blocks/" + block + "/close", "{}"); }

    private Object row(MvcTestResult r, String path) {
        List<Object> v = TenantApi.json(r, "$.rows[?(@.userId=='" + studentId + "')]." + path);
        return v.isEmpty() ? null : v.getFirst();
    }

    private Object cell(MvcTestResult r, String ref, String field) { return row(r, "cells['" + ref + "']." + field); }

    /** Tarea publicada de 10 puntos, sin fecha, en una sección publicada propia. */
    private String assignment(String title) {
        var r = api.post(teacher, base() + "/assignments/sections/" + section(courseId),
                ("{\"title\":\"%s\",\"instructions\":\"Escribe.\",\"acceptFiles\":false,\"acceptText\":true,\"acceptLink\":false,"
                        + "\"maxPoints\":10,\"dueAt\":null}").formatted(title));
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.itemId");
        publish(id);
        return id;
    }

    /** Raíz por porcentajes con un bloque SUM al 100 % que abarca de hace 30 días a dentro de 30. */
    private String block() {
        String structure = base() + "/gradebook/structure";
        MvcTestResult s = api.get(teacher, structure);
        String root = TenantApi.json(s, "$.root.id");
        assertThat(api.put(teacher, structure + "/categories/" + root, "{\"name\":\"Módulos\",\"method\":\"PERCENT\"}")).hasStatusOk();
        LocalDate today = LocalDate.now();
        MvcTestResult r = api.post(teacher, structure + "/categories",
                "{\"parentId\":null,\"kind\":\"BLOCK\",\"name\":\"Bloque\",\"method\":\"SUM\",\"startsOn\":\"%s\",\"endsOn\":\"%s\"}"
                        .formatted(today.minusDays(30), today.plusDays(30)));
        assertThat(r).hasStatus(201);
        String block = TenantApi.<List<String>>json(r, "$..categories[?(@.name=='Bloque')].id").getFirst();
        assertThat(api.put(teacher, structure + "/weights", "{\"parentId\":null,\"weights\":[{\"id\":\"%s\",\"weight\":100.00}]}".formatted(block)))
                .hasStatusOk();
        return block;
    }
}
