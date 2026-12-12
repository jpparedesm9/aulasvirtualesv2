package cloud.aulasvirtuales.lms.designer.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.designer.DesignerTestSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: DesignSourcesTest
 *
 * Pasted-text sources of the unit design draft ({@code POST}/{@code DELETE /api/tenant/sections/{sectionId}/design/sources}): the
 * unsaved row a first source creates, the text never coming back in the read, the word count, the exact limits, the limit of five
 * sources (also under concurrency), removal, permissions, the per-institution switch and the read-only course.
 */
class DesignSourcesTest extends DesignerTestSupport {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static String sources(String section) { return design(section) + "/sources"; }

    private static String source(String title, String body) { return JSON.writeValueAsString(Map.of("title", title, "body", body)); }

    private MvcTestResult addSource(String token, String section, String title, String body) {
        return api.post(token, sources(section), source(title, body));
    }

    private MvcTestResult added(String section, String title, String body) {
        MvcTestResult r = addSource(teacher, section, title, body);
        assertThat(r).as(TenantApi.body(r)).hasStatus(201);
        return r;
    }

    private MvcTestResult removeSource(String token, String section, String sourceId) {
        return api.delete(token, sources(section) + "/" + sourceId);
    }

    private MvcTestResult ok(MvcTestResult r) {
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        return r;
    }

    private static void assertUnprocessable(MvcTestResult r) {
        assertThat(r).as(TenantApi.body(r)).hasStatus(422);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("VALIDATION");
    }

    private static List<String> titles(MvcTestResult r) { return TenantApi.json(r, "$.sources[*].title"); }

    private Integer queryInt(String sql, Object... args) {
        Integer[] out = new Integer[1];
        tenantSql(j -> out[0] = j.queryForObject(sql, Integer.class, args));
        return out[0];
    }

    @Test
    void addingASourceCreatesAnUnsavedRowWithTheValuesTheReadWouldReturn() {
        ok(putDesign(teacher, sectionId, brief("Objetivo", 4, "Medio", "en", "FORMAL")));
        String unit = newUnit();

        MvcTestResult r = added(unit, "Guía del docente", "Texto de la guía");
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(TenantApi.<Boolean>json(r, "$.saved")).isFalse();
        // inherited from the course, as the read without a row would return
        assertThat(TenantApi.<String>json(r, "$.brief.objective")).isEmpty();
        assertThat(TenantApi.<Integer>json(r, "$.brief.durationWeeks")).isEqualTo(4);
        assertThat(TenantApi.<String>json(r, "$.brief.level")).isEqualTo("Medio");
        assertThat(TenantApi.<String>json(r, "$.brief.language")).isEqualTo("en");
        assertThat(TenantApi.<String>json(r, "$.brief.tone")).isEqualTo("FORMAL");
        assertThat(TenantApi.<List<String>>json(r, "$.brief.blocks")).hasSize(5);
        assertThat(TenantApi.<String>json(r, "$.updatedAt")).isNotBlank();
        assertThat(TenantApi.<String>json(r, "$.sources[0].kind")).isEqualTo("TEXT");
        assertThat(titles(r)).containsExactly("Guía del docente");

        assertThat(queryInt("SELECT count(*) FROM unit_design WHERE section_id = ?::uuid AND brief_saved_at IS NULL", unit)).isEqualTo(1);
        MvcTestResult read = ok(getDesign(teacher, unit));
        assertThat(TenantApi.<Boolean>json(read, "$.saved")).isFalse();
        assertThat(titles(read)).containsExactly("Guía del docente");
    }

    @Test
    void unsavedRowIsNotInheritedAndDoesNotFeedSuggestions() {
        ok(putDesign(teacher, sectionId, brief("Uno", 4, "Básico", "en", "FORMAL")));
        // the unsaved row takes "Básico" from the course...
        String unsaved = newUnit();
        added(unsaved, "Fuente", "Texto");
        // ...and then the only saved draft moves to "Avanzado"
        ok(putDesign(teacher, sectionId, brief("Uno", 6, "Avanzado", "es", "MOTIVATING")));

        MvcTestResult r = ok(getDesign(teacher, newUnit()));
        assertThat(TenantApi.<Integer>json(r, "$.brief.durationWeeks")).isEqualTo(6);
        assertThat(TenantApi.<String>json(r, "$.brief.level")).isEqualTo("Avanzado");
        assertThat(TenantApi.<List<String>>json(r, "$.levelSuggestions")).containsExactly("Avanzado");

        MvcTestResult own = ok(getDesign(teacher, unsaved));
        assertThat(TenantApi.<Boolean>json(own, "$.saved")).isFalse();
        assertThat(TenantApi.<String>json(own, "$.brief.level")).isEqualTo("Básico");
    }

    @Test
    void readNeverReturnsTheBody() {
        String body = "Contenido privado de la fuente zqxjv-7781";
        MvcTestResult post = added(sectionId, "Fuente", body);
        assertThat(TenantApi.body(post)).doesNotContain("zqxjv-7781");

        MvcTestResult r = ok(getDesign(teacher, sectionId));
        assertThat(TenantApi.body(r)).doesNotContain("zqxjv-7781").doesNotContain("\"body\"");
        assertThat(TenantApi.<Integer>json(r, "$.sources[0].words")).isEqualTo(6);
    }

    @Test
    void wordCountHandlesNewlinesTabsAndEmoji() {
        MvcTestResult r = added(sectionId, "Fuente", "hola  mundo\n\tuno 😀");
        assertThat(TenantApi.<Integer>json(r, "$.sources[0].words")).isEqualTo(4);
        assertThat(TenantApi.<Integer>json(ok(getDesign(teacher, sectionId)), "$.sources[0].words")).isEqualTo(4);
    }

    @Test
    void titleAndBodyBoundaries() {
        added(sectionId, "t".repeat(120), "x");
        assertUnprocessable(addSource(teacher, sectionId, "t".repeat(121), "x"));
        added(sectionId, "Largo", "b".repeat(20000));
        assertUnprocessable(addSource(teacher, sectionId, "Largo", "b".repeat(20001)));

        // blank only, including spaces that bean validation does not trim
        assertUnprocessable(addSource(teacher, sectionId, "   ", "x"));
        assertUnprocessable(addSource(teacher, sectionId, "Título", "   "));
        assertUnprocessable(addSource(teacher, sectionId, "  ", "x"));
        assertUnprocessable(addSource(teacher, sectionId, "Título", "   "));

        // stored trimmed
        MvcTestResult r = added(sectionId, "  Guía  ", "  texto  ");
        assertThat(titles(r)).containsExactly("t".repeat(120), "Largo", "Guía");
        assertThat(queryInt("SELECT count(*) FROM unit_design_source WHERE section_id = ?::uuid AND body = 'texto'", sectionId)).isEqualTo(1);
    }

    @Test
    void sixthSourceIs422AndFifthIsOk() {
        for (int i = 1; i <= 4; i++) added(sectionId, "Fuente " + i, "texto " + i);
        MvcTestResult fifth = added(sectionId, "Fuente 5", "texto 5");
        assertThat(titles(fifth)).hasSize(5);

        assertUnprocessable(addSource(teacher, sectionId, "Fuente 6", "texto 6"));
        assertThat(titles(ok(getDesign(teacher, sectionId)))).hasSize(5);
    }

    @Test
    void twoConcurrentAddsWithFourExistingEndWithFiveNeverSix() throws Exception {
        for (int round = 1; round <= 3; round++) {
            String unit = newUnit();
            for (int i = 1; i <= 4; i++) added(unit, "Fuente " + i, "texto " + i);

            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            List<Integer> statuses = new ArrayList<>();
            try {
                List<Future<MvcTestResult>> futures = new ArrayList<>();
                for (String title : List.of("A" + round, "B" + round)) {
                    futures.add(pool.submit(() -> {
                        go.await();
                        return addSource(teacher, unit, title, "texto");
                    }));
                }
                go.countDown();
                for (Future<MvcTestResult> f : futures) {
                    MvcTestResult r = f.get();
                    statuses.add(r.getResponse().getStatus());
                    if (r.getResponse().getStatus() == 422) assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("VALIDATION");
                }
            } finally {
                pool.shutdownNow();
            }
            assertThat(statuses).as("round " + round).containsExactlyInAnyOrder(201, 422);
            assertThat(queryInt("SELECT count(*) FROM unit_design_source WHERE section_id = ?::uuid", unit)).as("round " + round).isEqualTo(5);
        }
    }

    @Test
    void removeDeletesOnlyThatSource() {
        added(sectionId, "Primera", "uno");
        MvcTestResult two = added(sectionId, "Segunda", "dos");
        String first = TenantApi.json(two, "$.sources[0].id");

        MvcTestResult r = ok(removeSource(teacher, sectionId, first));
        assertThat(titles(r)).containsExactly("Segunda");
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(titles(ok(getDesign(teacher, sectionId)))).containsExactly("Segunda");
        assertThat(queryInt("SELECT count(*) FROM unit_design_source WHERE id = ?::uuid", first)).isZero();
    }

    @Test
    void removingAForeignSourceIs404() {
        added(sectionId, "Propia", "uno");
        String unit = newUnit();
        String foreign = TenantApi.json(added(unit, "Ajena", "dos"), "$.sources[0].id");

        // a source of another unit, through this unit's route
        assertThat(removeSource(teacher, sectionId, foreign)).hasStatus(404);
        assertThat(removeSource(teacher, sectionId, UUID.randomUUID().toString())).hasStatus(404);

        assertThat(titles(ok(getDesign(teacher, unit)))).containsExactly("Ajena");
        assertThat(titles(ok(getDesign(teacher, sectionId)))).containsExactly("Propia");
    }

    @Test
    void studentGets403() {
        String id = TenantApi.json(added(sectionId, "Fuente", "texto"), "$.sources[0].id");
        assertThat(addSource(student, sectionId, "Fuente", "texto")).hasStatus(403);
        assertThat(removeSource(student, sectionId, id)).hasStatus(403);
        assertThat(titles(ok(getDesign(teacher, sectionId)))).containsExactly("Fuente");
    }

    @Test
    void teacherOfAnotherCourseGets403() {
        String id = TenantApi.json(added(sectionId, "Fuente", "texto"), "$.sources[0].id");
        String outsider = teacherOfAnotherCourse();
        assertThat(addSource(outsider, sectionId, "Intrusa", "texto")).hasStatus(403);
        assertThat(removeSource(outsider, sectionId, id)).hasStatus(403);
        assertThat(titles(ok(getDesign(teacher, sectionId)))).containsExactly("Fuente");
    }

    @Test
    void switchOffGives404() {
        String id = TenantApi.json(added(sectionId, "Fuente", "texto"), "$.sources[0].id");

        switchDesigner(main.tenant().tenantId(), false);
        assertThat(addSource(teacher, sectionId, "Otra", "texto")).hasStatus(404);
        assertThat(removeSource(teacher, sectionId, id)).hasStatus(404);
        // before looking at permissions
        assertThat(addSource(student, sectionId, "Otra", "texto")).hasStatus(404);

        switchDesigner(main.tenant().tenantId(), true);
        assertThat(titles(ok(getDesign(teacher, sectionId)))).containsExactly("Fuente");
    }

    @Test
    void readOnlyCourseGets409() {
        String id = TenantApi.json(added(sectionId, "Fuente", "texto"), "$.sources[0].id");
        closeCoursePeriod();

        MvcTestResult add = addSource(teacher, sectionId, "Otra", "texto");
        assertThat(add).hasStatus(409);
        assertThat(TenantApi.<String>json(add, "$.code")).isEqualTo("COURSE_READ_ONLY");
        MvcTestResult remove = removeSource(teacher, sectionId, id);
        assertThat(remove).hasStatus(409);
        assertThat(TenantApi.<String>json(remove, "$.code")).isEqualTo("COURSE_READ_ONLY");

        assertThat(titles(ok(getDesign(teacher, sectionId)))).containsExactly("Fuente");
    }

    @Test
    void saveAfterSourceMarksTheDraftAsSaved() {
        assertThat(TenantApi.<Boolean>json(added(sectionId, "Fuente", "texto"), "$.saved")).isFalse();

        MvcTestResult put = ok(putDesign(teacher, sectionId, brief("Objetivo", 3, "Básico", "es", "WARM")));
        assertThat(TenantApi.<Boolean>json(put, "$.saved")).isTrue();
        assertThat(titles(put)).containsExactly("Fuente");
        assertThat(queryInt("SELECT count(*) FROM unit_design WHERE section_id = ?::uuid AND brief_saved_at IS NOT NULL", sectionId))
                .isEqualTo(1);
    }
}
