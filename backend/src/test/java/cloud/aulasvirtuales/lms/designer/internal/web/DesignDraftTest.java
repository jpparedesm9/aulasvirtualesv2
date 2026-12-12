package cloud.aulasvirtuales.lms.designer.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.designer.DesignerTestSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Class: DesignDraftTest
 *
 * Reading and saving the unit design draft ({@code GET}/{@code PUT /api/tenant/sections/{sectionId}/design}): defaults and inherited
 * values, saving and replacing, exact limits, permissions, the read-only course, the per-institution switch, isolation between
 * institutions and the AI state.
 */
class DesignDraftTest extends DesignerTestSupport {

    private static final List<String> ALL_BLOCKS = List.of("RESOURCES", "ACTIVITIES", "ASSESSMENT", "PROJECT", "LIVE");

    private MvcTestResult ok(MvcTestResult r) {
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        return r;
    }

    private static void assertBrief(MvcTestResult r, String objective, int weeks, String level, String language, String tone) {
        assertThat(TenantApi.<String>json(r, "$.brief.objective")).isEqualTo(objective);
        assertThat(TenantApi.<Integer>json(r, "$.brief.durationWeeks")).isEqualTo(weeks);
        assertThat(TenantApi.<String>json(r, "$.brief.level")).isEqualTo(level);
        assertThat(TenantApi.<String>json(r, "$.brief.language")).isEqualTo(language);
        assertThat(TenantApi.<String>json(r, "$.brief.tone")).isEqualTo(tone);
    }

    private void assertUnprocessable(String body) {
        MvcTestResult r = putDesign(teacher, sectionId, body);
        assertThat(r).as(body).hasStatus(422);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("VALIDATION");
    }

    @Test
    void readWithoutRowReturnsDefaultsAndSavedFalse() {
        MvcTestResult r = ok(getDesign(teacher, sectionId));
        assertThat(TenantApi.<String>json(r, "$.sectionId")).isEqualTo(sectionId);
        assertThat(TenantApi.<String>json(r, "$.courseId")).isEqualTo(courseId);
        assertThat(TenantApi.<Boolean>json(r, "$.saved")).isFalse();
        assertBrief(r, "", 2, "", "es", "WARM");
        assertThat(TenantApi.<List<String>>json(r, "$.brief.blocks")).containsExactlyElementsOf(ALL_BLOCKS);
        assertThat(TenantApi.<List<Object>>json(r, "$.sources")).isEmpty();
        assertThat(TenantApi.<List<String>>json(r, "$.levelSuggestions")).isEmpty();
        assertThat(TenantApi.<Object>json(r, "$.updatedAt")).isNull();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
    }

    @Test
    void saveThenReadReturnsWhatWasSaved() {
        String body = "{\"objective\":\"  Comprender la fotosíntesis  \",\"durationWeeks\":4,\"level\":\" 10.º EGB \",\"language\":\"en\","
                + "\"tone\":\"FORMAL\",\"blocks\":[\"RESOURCES\",\"ASSESSMENT\"]}";
        MvcTestResult put = ok(putDesign(teacher, sectionId, body));
        assertThat(TenantApi.<Boolean>json(put, "$.saved")).isTrue();
        assertBrief(put, "Comprender la fotosíntesis", 4, "10.º EGB", "en", "FORMAL");

        MvcTestResult r = ok(getDesign(teacher, sectionId));
        assertThat(TenantApi.<Boolean>json(r, "$.saved")).isTrue();
        assertBrief(r, "Comprender la fotosíntesis", 4, "10.º EGB", "en", "FORMAL");
        assertThat(TenantApi.<List<String>>json(r, "$.brief.blocks")).containsExactly("RESOURCES", "ASSESSMENT");
        assertThat(TenantApi.<String>json(r, "$.updatedAt")).isNotBlank();
        assertThat(TenantApi.<List<String>>json(r, "$.levelSuggestions")).containsExactly("10.º EGB");
    }

    @Test
    void secondSaveReplacesTheFirst() {
        ok(putDesign(teacher, sectionId, brief("Primer objetivo", 4, "Básico", "en", "FORMAL")));
        ok(putDesign(teacher, sectionId, brief("Segundo objetivo", 8, "Avanzado", "es", "MOTIVATING")));

        MvcTestResult r = ok(getDesign(teacher, sectionId));
        assertBrief(r, "Segundo objetivo", 8, "Avanzado", "es", "MOTIVATING");
        Integer rows = queryInt("SELECT count(*) FROM unit_design WHERE section_id = ?::uuid", sectionId);
        assertThat(rows).isEqualTo(1);
    }

    @Test
    void newUnitInheritsDurationLevelLanguageToneOfTheLatestSavedDraftOfTheSameCourse() {
        ok(putDesign(teacher, sectionId, brief("Objetivo viejo", 3, "Viejo", "es", "WARM")));
        String second = newUnit();
        ok(putDesign(teacher, second, "{\"objective\":\"Objetivo nuevo\",\"durationWeeks\":6,\"level\":\"Intermedio\",\"language\":\"en\","
                + "\"tone\":\"MOTIVATING\",\"blocks\":[\"PROJECT\"]}"));

        MvcTestResult r = ok(getDesign(teacher, newUnit()));
        assertThat(TenantApi.<Boolean>json(r, "$.saved")).isFalse();
        // never the objective, the blocks or the sources
        assertBrief(r, "", 6, "Intermedio", "en", "MOTIVATING");
        assertThat(TenantApi.<List<String>>json(r, "$.brief.blocks")).containsExactlyElementsOf(ALL_BLOCKS);
        assertThat(TenantApi.<List<Object>>json(r, "$.sources")).isEmpty();
        assertThat(TenantApi.<Object>json(r, "$.updatedAt")).isNull();
    }

    @Test
    void inheritanceIgnoresUnsavedRowsOtherCoursesAndOtherInstitutions() {
        ok(putDesign(teacher, sectionId, brief("Guardado", 4, "Guardado", "en", "FORMAL")));

        // a newer row of the same course that was never saved (created by a source)
        String unsaved = newUnit();
        tenantSql(j -> j.update("""
                INSERT INTO unit_design (section_id, tenant_id, course_id, objective, duration_weeks, level, language, tone, blocks)
                VALUES (?::uuid, ?, ?::uuid, '', 8, 'SinGuardar', 'es', 'MOTIVATING', ARRAY['LIVE'])""",
                unsaved, main.tenant().tenantId(), courseId));

        // a newer saved draft of another course of the same institution
        String otherCourse = course(api, admin, "DSG2", "Otro curso");
        String otherSection = section(api, admin, otherCourse);
        ok(putDesign(admin, otherSection, brief("Otro curso", 1, "OtroCurso", "es", "WARM")));

        // a newer saved draft of another institution
        Institution other = institution("dsg-other");
        assertThat(other.api().put(other.teacher(), design(other.sectionId()), brief("Otra", 2, "OtraInstitucion", "es", "MOTIVATING")))
                .hasStatusOk();

        MvcTestResult r = ok(getDesign(teacher, newUnit()));
        assertBrief(r, "", 4, "Guardado", "en", "FORMAL");
        assertThat(TenantApi.<List<String>>json(r, "$.levelSuggestions")).containsExactly("Guardado");
    }

    @Test
    void levelSuggestionsComeFromSavedDraftsOfTheCourse() {
        ok(putDesign(teacher, sectionId, brief("Uno", 2, "Básico", "es", "WARM")));
        ok(putDesign(teacher, newUnit(), brief("Dos", 2, "", "es", "WARM")));
        ok(putDesign(teacher, newUnit(), brief("Tres", 2, "Avanzado", "es", "WARM")));
        ok(putDesign(teacher, newUnit(), brief("Cuatro", 2, "Básico", "es", "WARM")));

        MvcTestResult r = ok(getDesign(teacher, newUnit()));
        // distinct, not empty, most recent first
        assertThat(TenantApi.<List<String>>json(r, "$.levelSuggestions")).containsExactly("Básico", "Avanzado");
    }

    @Test
    void limitsAreExact() {
        ok(putDesign(teacher, sectionId, brief("a".repeat(2000), 2, "", "es", "WARM")));
        assertUnprocessable(brief("a".repeat(2001), 2, "", "es", "WARM"));

        assertUnprocessable(brief("x", 5, "", "es", "WARM"));
        assertUnprocessable(brief("x", 7, "", "es", "WARM"));
        for (int weeks : new int[] {1, 2, 3, 4, 6, 8}) ok(putDesign(teacher, sectionId, brief("x", weeks, "", "es", "WARM")));

        ok(putDesign(teacher, sectionId, brief("x", 2, "n".repeat(60), "es", "WARM")));
        assertUnprocessable(brief("x", 2, "n".repeat(61), "es", "WARM"));

        assertUnprocessable(brief("x", 2, "", "fr", "WARM"));
        assertUnprocessable(brief("x", 2, "", "es", "FUNNY"));

        String noBlocks = "{\"objective\":\"x\",\"durationWeeks\":2,\"level\":\"\",\"language\":\"es\",\"tone\":\"WARM\",\"blocks\":[]}";
        assertUnprocessable(noBlocks);
        assertUnprocessable(noBlocks.replace("[]", "[\"RESOURCES\",\"FOO\"]"));

        MvcTestResult blank = ok(putDesign(teacher, sectionId, brief("   ", 2, "", "es", "WARM")));
        assertThat(TenantApi.<String>json(blank, "$.brief.objective")).isEmpty();
        assertThat(TenantApi.<Boolean>json(blank, "$.saved")).isTrue();
    }

    @Test
    void studentGets403() {
        assertThat(getDesign(student, sectionId)).hasStatus(403);
        assertThat(putDesign(student, sectionId, brief("x", 2, "", "es", "WARM"))).hasStatus(403);
    }

    @Test
    void teacherOfAnotherCourseGets403() {
        String outsider = teacherOfAnotherCourse();
        assertThat(getDesign(outsider, sectionId)).hasStatus(403);
        assertThat(putDesign(outsider, sectionId, brief("x", 2, "", "es", "WARM"))).hasStatus(403);
        assertThat(TenantApi.<Boolean>json(ok(getDesign(teacher, sectionId)), "$.saved")).isFalse();
    }

    @Test
    void unknownSectionIs404() {
        String unknown = java.util.UUID.randomUUID().toString();
        assertThat(getDesign(teacher, unknown)).hasStatus(404);
        assertThat(putDesign(teacher, unknown, brief("x", 2, "", "es", "WARM"))).hasStatus(404);
    }

    @Test
    void readOnlyCourseGets409OnPutButTeacherCanStillGet() {
        ok(putDesign(teacher, sectionId, brief("Antes del cierre", 3, "", "es", "WARM")));
        closeCoursePeriod();

        MvcTestResult put = putDesign(teacher, sectionId, brief("Después del cierre", 4, "", "es", "WARM"));
        assertThat(put).hasStatus(409);
        assertThat(TenantApi.<String>json(put, "$.code")).isEqualTo("COURSE_READ_ONLY");

        assertBrief(ok(getDesign(teacher, sectionId)), "Antes del cierre", 3, "", "es", "WARM");
    }

    @Test
    void switchOffGives404OnGetAndPutAndDataSurvivesTurningItBackOn() {
        ok(putDesign(teacher, sectionId, brief("Se conserva", 6, "Medio", "en", "FORMAL")));

        switchDesigner(main.tenant().tenantId(), false);
        assertThat(getDesign(teacher, sectionId)).hasStatus(404);
        assertThat(putDesign(teacher, sectionId, brief("x", 2, "", "es", "WARM"))).hasStatus(404);
        // before looking at permissions: the student also gets 404, not 403
        assertThat(getDesign(student, sectionId)).hasStatus(404);

        switchDesigner(main.tenant().tenantId(), true);
        MvcTestResult r = ok(getDesign(teacher, sectionId));
        assertThat(TenantApi.<Boolean>json(r, "$.saved")).isTrue();
        assertBrief(r, "Se conserva", 6, "Medio", "en", "FORMAL");
    }

    @Test
    void otherInstitutionTeacherGets404() {
        Institution other = institution("dsg-iso");
        assertThat(other.api().get(other.teacher(), design(sectionId))).hasStatus(404);
        assertThat(other.api().put(other.teacher(), design(sectionId), brief("x", 2, "", "es", "WARM"))).hasStatus(404);
        assertThat(TenantApi.<Boolean>json(ok(getDesign(teacher, sectionId)), "$.saved")).isFalse();
    }

    @Test
    void aiFieldIsOneOfTheFourStates() {
        assertThat(TenantApi.<String>json(ok(getDesign(teacher, sectionId)), "$.ai"))
                .isIn("READY", "NOT_IN_PLAN", "QUOTA_EXHAUSTED", "NOT_CONFIGURED");
        assertThat(TenantApi.<String>json(ok(putDesign(teacher, sectionId, brief("x", 2, "", "es", "WARM"))), "$.ai"))
                .isIn("READY", "NOT_IN_PLAN", "QUOTA_EXHAUSTED", "NOT_CONFIGURED");
    }

    private Integer queryInt(String sql, Object... args) {
        Integer[] out = new Integer[1];
        tenantSql(j -> out[0] = j.queryForObject(sql, Integer.class, args));
        return out[0];
    }
}
