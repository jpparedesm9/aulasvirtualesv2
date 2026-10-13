package cloud.aulasvirtuales.lms.assignment.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.assignment.AssignmentFlowSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Configuración de la tarea por la docente: crear, leer (visibilidad), validar y editar. */
class AssignmentConfigFlowTest extends AssignmentFlowSupport {

    private static String iso(long minutesFromNow) {
        return Instant.now().plus(minutesFromNow, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS).toString();
    }

    @Test
    void limitsExposeTheEffectiveFileCapToEditorsOnly() {
        var limits = api.get(teacher, assignments() + "/limits");
        assertThat(limits).hasStatusOk();
        assertThat(TenantApi.<Number>json(limits, "$.maxFileBytes").longValue()).isEqualTo(26_214_400L);   // min(25 MiB de entregas, tope técnico)
        assertThat(api.get(student, assignments() + "/limits")).hasStatus(403);
        assertThat(api.get(outsider, assignments() + "/limits")).hasStatus(403);
    }

    @Test
    void draftIsHiddenFromStudentsUntilPublished() {
        String section = section("Unidad", true);
        var created = create(teacher, section, cfg());
        assertThat(created).hasStatus(201);
        String item = TenantApi.json(created, "$.itemId");
        assertThat(TenantApi.<String>json(created, "$.title")).isEqualTo("Ensayo");
        assertThat(TenantApi.<String>json(created, "$.window")).isEqualTo("OPEN");
        assertThat(TenantApi.<Boolean>json(created, "$.canGrade")).isTrue();
        assertThat(TenantApi.<Integer>json(created, "$.maxFiles")).isEqualTo(3);
        assertThat(TenantApi.<Number>json(created, "$.maxFileBytes").longValue()).isPositive();
        assertThat(TenantApi.<Integer>json(created, "$.pendingToGrade")).isZero();

        assertThat(api.get(student, assignment(item))).hasStatus(404);           // ítem en borrador
        assertThat(api.get(outsider, assignment(item))).hasStatus(404);
        assertThat(api.get(teacher, assignment(item))).hasStatusOk();

        publishItem(item);
        var seen = api.get(student, assignment(item));
        assertThat(seen).hasStatusOk();
        assertThat(TenantApi.<String>json(seen, "$.window")).isEqualTo("OPEN");
        assertThat(TenantApi.<Boolean>json(seen, "$.canGrade")).isFalse();
        assertThat(AssignmentFlowSupport.<Object>field(seen, "$.pendingToGrade")).isNull();
        assertThat(AssignmentFlowSupport.<Object>field(seen, "$.submission")).isNull();
        assertThat(TenantApi.<String>json(seen, "$.instructions")).isEqualTo("Escribe un ensayo.");
        assertThat(api.get(outsider, assignment(item))).hasStatus(404);
    }

    @Test
    void publishedItemInDraftSectionIsHidden() {
        String section = section("Oculta", false);
        String item = createDraft(section, cfg());
        publishItem(item);
        assertThat(api.get(student, assignment(item))).hasStatus(404);
        assertThat(submitText(student, item, "hola")).hasStatus(404);
        assertThat(api.get(teacher, assignment(item))).hasStatusOk();
    }

    @Test
    void windowReflectsDates() {
        Map<String, Object> notOpen = cfg();
        notOpen.put("openAt", iso(60));
        assertThat(TenantApi.<String>json(api.get(student, assignment(published(notOpen))), "$.window")).isEqualTo("NOT_OPEN");
        Map<String, Object> late = cfg();
        late.put("dueAt", iso(-60));
        assertThat(TenantApi.<String>json(api.get(student, assignment(published(late))), "$.window")).isEqualTo("LATE");
        Map<String, Object> closed = cfg();
        closed.put("dueAt", iso(-120));
        closed.put("cutoffAt", iso(-60));
        assertThat(TenantApi.<String>json(api.get(student, assignment(published(closed))), "$.window")).isEqualTo("CLOSED");
    }

    @Test
    void createIsRejectedForInvalidInput() {
        String section = section("Unidad", true);
        assertThat(create(student, section, cfg())).hasStatus(403);
        assertThat(create(outsider, section, cfg())).hasStatus(403);

        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"OTRO\",\"fullName\":\"Otro\"}"), "$.id");
        String foreignSection = TenantApi.json(api.post(admin, "/api/tenant/courses/" + otherCourse + "/sections", "{\"title\":\"X\"}"), "$.id");
        assertThat(create(teacher, foreignSection, cfg())).hasStatus(404);

        Map<String, Object> noTypes = cfg();
        noTypes.put("acceptFiles", false);
        noTypes.put("acceptText", false);
        noTypes.put("acceptLink", false);
        assertThat(create(teacher, section, noTypes)).hasStatus(422);

        Map<String, Object> badDates = cfg();
        badDates.put("openAt", iso(120));
        badDates.put("dueAt", iso(60));
        assertThat(create(teacher, section, badDates)).hasStatus(422);

        for (Object points : new Object[] {0, 1001, -1, "10.123"}) {
            Map<String, Object> m = cfg();
            m.put("maxPoints", points);
            assertThat(create(teacher, section, m)).as("maxPoints=" + points).hasStatus(422);
        }
        Map<String, Object> tooBig = cfg();
        tooBig.put("maxFileBytes", 1_000_000_000_000L);
        var tooBigResult = create(teacher, section, tooBig);
        assertThat(tooBigResult).hasStatus(422);
        assertThat(TenantApi.<String>json(tooBigResult, "$.errors[0].field")).isEqualTo("maxFileBytes");     // el campo llega al formulario
        assertThat(TenantApi.<String>json(tooBigResult, "$.errors[0].message")).contains("25");
        Map<String, Object> zeroBytes = cfg();
        zeroBytes.put("maxFileBytes", 0);
        assertThat(create(teacher, section, zeroBytes)).hasStatus(422);
        for (int files : new int[] {0, 11}) {
            Map<String, Object> m = cfg();
            m.put("maxFiles", files);
            assertThat(create(teacher, section, m)).as("maxFiles=" + files).hasStatus(422);
        }
        Map<String, Object> blankInstr = cfg();
        blankInstr.put("instructions", "   ");
        assertThat(create(teacher, section, blankInstr)).hasStatus(422);
        Map<String, Object> blankTitle = cfg();
        blankTitle.put("title", " ");
        assertThat(create(teacher, section, blankTitle)).hasStatus(422);
        Map<String, Object> badWords = cfg();
        badWords.put("maxWords", 100001);
        assertThat(create(teacher, section, badWords)).hasStatus(422);
    }

    @Test
    void nothingIsCreatedWhenValidationFails() {
        String section = section("Unidad", true);
        Map<String, Object> bad = cfg();
        bad.put("maxPoints", 0);
        assertThat(create(teacher, section, bad)).hasStatus(422);
        Integer[] count = new Integer[1];
        tenantSql(j -> count[0] = j.queryForObject("SELECT count(*) FROM course_item WHERE course_id = ?::uuid", Integer.class, courseId));
        assertThat(count[0]).isZero();
    }

    @Test
    void updateReplacesGivenFieldsAndAlwaysReplacesDates() {
        Map<String, Object> body = cfg();
        body.put("dueAt", iso(600));
        body.put("maxWords", 50);
        String item = published(body);

        var r = api.patch(teacher, assignment(item), json(Map.of("title", "Ensayo final", "maxPoints", 20)));
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.title")).isEqualTo("Ensayo final");
        assertThat(TenantApi.<Number>json(r, "$.maxPoints").doubleValue()).isEqualTo(20.0);
        assertThat(TenantApi.<String>json(r, "$.instructions")).isEqualTo("Escribe un ensayo.");   // nulo = sin cambio
        assertThat(TenantApi.<Integer>json(r, "$.maxWords")).isEqualTo(50);
        assertThat(AssignmentFlowSupport.<Object>field(r, "$.dueAt")).isNull();                                      // la fecha se reemplaza siempre

        var cleared = api.patch(teacher, assignment(item), json(Map.of("maxWords", 0)));
        assertThat(AssignmentFlowSupport.<Object>field(cleared, "$.maxWords")).isNull();                            // 0 quita el límite

        assertThat(TenantApi.<String>json(api.get(student, assignment(item)), "$.title")).isEqualTo("Ensayo final");
    }

    @Test
    void updateIsGuarded() {
        String item = published(cfg());
        assertThat(api.patch(student, assignment(item), "{\"title\":\"x\"}")).hasStatus(403);
        assertThat(api.patch(outsider, assignment(item), "{\"title\":\"x\"}")).hasStatus(404);
        assertThat(api.patch(teacher, assignment(item), json(Map.of("openAt", iso(60), "dueAt", iso(30))))).hasStatus(422);
        assertThat(api.patch(teacher, assignment(item), json(Map.of("maxPoints", 0)))).hasStatus(422);
        assertThat(api.patch(teacher, assignment(item), json(Map.of("acceptFiles", false, "acceptText", false, "acceptLink", false))))
                .hasStatus(422);
        assertThat(api.patch(teacher, assignment(UUID.randomUUID().toString()), "{}")).hasStatus(404);
    }

    @Test
    void maxPointsCannotDropBelowASavedGrade() {
        String item = published(cfg());
        assertThat(submitText(student, item, "hola")).hasStatusOk();
        tenantSql(j -> j.update("UPDATE assignment_submission SET points = 8, graded_at = now() WHERE item_id = ?::uuid", item));
        assertThat(api.patch(teacher, assignment(item), json(Map.of("maxPoints", 5)))).hasStatus(409);
        assertThat(api.patch(teacher, assignment(item), json(Map.of("maxPoints", 8)))).hasStatusOk();
    }

    @Test
    void changingTheDueDateRearmsTheReminder() {
        Map<String, Object> body = cfg();
        body.put("dueAt", iso(600));
        String item = published(body);
        tenantSql(j -> j.update("UPDATE assignment_activity SET reminder_sent_at = now() WHERE item_id = ?::uuid", item));
        // mismo plazo: la marca se conserva
        var same = api.get(teacher, assignment(item));
        String due = TenantApi.json(same, "$.dueAt");
        assertThat(api.patch(teacher, assignment(item), json(Map.of("dueAt", due)))).hasStatusOk();
        assertThat(reminderMark(item)).isNotNull();
        assertThat(api.patch(teacher, assignment(item), json(Map.of("dueAt", iso(900))))).hasStatusOk();
        assertThat(reminderMark(item)).isNull();
    }

    private Object reminderMark(String item) {
        Object[] out = new Object[1];
        tenantSql(j -> out[0] = j.queryForList("SELECT reminder_sent_at FROM assignment_activity WHERE item_id = ?::uuid", item).get(0)
                .get("reminder_sent_at"));
        return out[0];
    }
}
