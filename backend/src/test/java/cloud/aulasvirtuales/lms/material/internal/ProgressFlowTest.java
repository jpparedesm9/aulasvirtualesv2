package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class ProgressFlowTest extends MaterialFlowSupport {

    String sectionId;
    String video;
    String linkItem;

    @BeforeEach
    void content() {
        sectionId = section("Unidad 1");
        publishSection(sectionId);
        video = youtube(sectionId, "https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        publishItem(video);
        linkItem = link(sectionId, "Lectura", "https://example.com");
        publishItem(linkItem);
    }

    String base() { return "/api/tenant/courses/" + courseId; }

    String beat(String token, String item, int delta, int position, Integer duration) {
        String body = "{\"deltaSeconds\":%d,\"position\":%d%s}".formatted(delta, position, duration == null ? "" : ",\"duration\":" + duration);
        var r = api.put(token, base() + "/items/" + item + "/progress", body);
        assertThat(r).hasStatusOk();
        return TenantApi.body(r);
    }

    /** Primer valor de un filtro JsonPath (el filtro devuelve lista). */
    private static <T> T first(String json, String path) {
        List<T> all = com.jayway.jsonpath.JsonPath.read(json, path);
        return all.get(0);
    }

    @Test
    void beatsAreCappedByRealTime() {
        // duración 40 => umbral 36; sin tope, 30 + 30 = 60 completaría; con tope el segundo latido inmediato suma solo ~2 s
        assertThat(beat(student, video, 30, 30, 40)).contains("\"completed\":false");
        String second = beat(student, video, 30, 31, 40);
        assertThat(second).contains("\"completed\":false").contains("\"position\":31");
        String mine = TenantApi.body(api.get(student, base() + "/progress"));
        assertThat(ProgressFlowTest.<Boolean>first(mine, "$.items[?(@.itemId=='" + video + "')].completed")).isFalse();
    }

    @Test
    void youtubeWithoutDurationNeverCompletesButKeepsPosition() {
        beat(student, video, 30, 42, null);
        String mine = TenantApi.body(api.get(student, base() + "/progress"));
        assertThat(ProgressFlowTest.<Boolean>first(mine, "$.items[?(@.itemId=='" + video + "')].completed")).isFalse();
        assertThat(ProgressFlowTest.<Integer>first(mine, "$.items[?(@.itemId=='" + video + "')].position")).isEqualTo(42);
    }

    @Test
    void manualCompleteAndUncompleteAffectThePercent() {
        assertThat(api.post(student, base() + "/items/" + linkItem + "/progress/complete", "{}")).hasStatusOk();
        var mine = api.get(student, base() + "/progress");
        assertThat(TenantApi.<Integer>json(mine, "$.course.done")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(mine, "$.course.total")).isEqualTo(2);
        assertThat(TenantApi.<Integer>json(mine, "$.course.percent")).isEqualTo(50);
        assertThat(api.delete(student, base() + "/items/" + linkItem + "/progress/complete")).hasStatusOk();
        assertThat(TenantApi.<Integer>json(api.get(student, base() + "/progress"), "$.course.done")).isZero();
    }

    @Test
    void uncompleteResetsWatchedSoTheNextBeatDoesNotRecomplete() {
        // duración 10 s: el primer latido (tope 30 s, acotado a la duración) alcanza el umbral y completa
        assertThat(beat(student, video, 30, 10, 10)).contains("\"completed\":true");
        assertThat(api.delete(student, base() + "/items/" + video + "/progress/complete")).hasStatusOk();
        assertThat(beat(student, video, 1, 1, 10)).contains("\"completed\":false");
        assertThat(TenantApi.<Integer>json(api.get(student, base() + "/progress"), "$.course.done")).isZero();
    }

    /** Registrar avance es una lectura que escribe: sigue funcionando con el periodo del curso cerrado. */
    @Test
    void progressIsStillRecordedInAReadOnlyCourse() {
        closeCourse();

        beat(student, video, 5, 7, null);
        assertThat(api.post(student, base() + "/items/" + linkItem + "/progress/complete", "{}")).hasStatusOk();

        String mine = TenantApi.body(api.get(student, base() + "/progress"));
        assertThat(ProgressFlowTest.<Integer>first(mine, "$.items[?(@.itemId=='" + video + "')].position")).isEqualTo(7);
        assertThat(ProgressFlowTest.<Boolean>first(mine, "$.items[?(@.itemId=='" + linkItem + "')].completed")).isTrue();
        assertThat(TenantApi.<Integer>json(api.get(student, base() + "/progress"), "$.course.done")).isEqualTo(1);
        assertThat(api.delete(student, base() + "/items/" + linkItem + "/progress/complete")).hasStatusOk();
        assertThat(TenantApi.<Integer>json(api.get(student, base() + "/progress"), "$.course.done")).isZero();
    }

    @Test
    void editorsAndOutsidersAreNotTracked() {
        assertThat(api.put(teacher, base() + "/items/" + video + "/progress", "{\"deltaSeconds\":5,\"position\":5}")).hasStatus(403);
        assertThat(TenantApi.<Boolean>json(api.get(teacher, base() + "/progress"), "$.tracked")).isFalse();
        var out = api.put(outsider, base() + "/items/" + video + "/progress", "{\"deltaSeconds\":5,\"position\":5}");
        assertThat(out).hasStatus(403);
        assertThat(TenantApi.<String>json(out, "$.code")).isEqualTo("FORBIDDEN");
    }

    @Test
    void unpublishedItemIsNotFoundAndLeavesThePercent() {
        beat(student, video, 5, 5, 100);
        assertThat(api.put(teacher, "/api/tenant/items/" + video + "/publication", "{\"status\":\"DRAFT\"}")).hasStatusOk();
        assertThat(api.put(student, base() + "/items/" + video + "/progress", "{\"deltaSeconds\":5,\"position\":5}")).hasStatus(404);
        assertThat(TenantApi.<Integer>json(api.get(student, base() + "/progress"), "$.course.total")).isEqualTo(1);
    }

    @Test
    void itemOfAnotherCourseIs404() {
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT2\",\"fullName\":\"Material 2\"}"), "$.id");
        // matriculada en el otro curso: así se llega a la comprobación ítem/curso (si no, learner() daría 403 antes)
        assertThat(api.post(admin, "/api/tenant/courses/" + otherCourse + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"student\"}".formatted(studentId))).hasStatus(201);
        var r = api.put(student, "/api/tenant/courses/" + otherCourse + "/items/" + video + "/progress", "{\"deltaSeconds\":5,\"position\":5}");
        assertThat(r).hasStatus(404);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("NOT_FOUND");
        assertThat(api.post(student, "/api/tenant/courses/" + otherCourse + "/items/" + video + "/progress/complete", "{}")).hasStatus(404);
    }

    @Test
    void invalidBeatBodiesAreRejectedWith422() {
        for (String body : List.of("{\"deltaSeconds\":121,\"position\":0}", "{\"deltaSeconds\":0,\"position\":-1}",
                "{\"deltaSeconds\":0,\"position\":0,\"duration\":0}", "{\"deltaSeconds\":0,\"position\":0,\"duration\":86401}")) {
            var r = api.put(student, base() + "/items/" + video + "/progress", body);
            assertThat(r).as(body).hasStatus(422);
            assertThat(TenantApi.<String>json(r, "$.code")).as(body).isEqualTo("VALIDATION");
        }
    }

    @Test
    void participantsInputIsValidated() {
        var bad = api.get(teacher, base() + "/progress/participants?userIds=" + studentId + ",no-es-uuid");
        assertThat(bad).hasStatus(422);
        assertThat(TenantApi.<String>json(bad, "$.code")).isEqualTo("VALIDATION");

        String many = java.util.stream.IntStream.range(0, 101).mapToObj(i -> java.util.UUID.randomUUID().toString())
                .collect(java.util.stream.Collectors.joining(","));
        var tooMany = api.get(teacher, base() + "/progress/participants?userIds=" + many);
        assertThat(tooMany).hasStatus(422);
        assertThat(TenantApi.<String>json(tooMany, "$.code")).isEqualTo("VALIDATION");

        var empty = api.get(teacher, base() + "/progress/participants?userIds=");
        assertThat(empty).hasStatusOk();
        assertThat(TenantApi.body(empty)).isEqualTo("[]");
    }

    @Test
    void progressResponsesAreNoStore() {
        var r = api.get(student, base() + "/progress");
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
    }

    @Test
    void pageItemsAreNotTrackedNorCounted() {
        String page = java.util.UUID.randomUUID().toString();
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, status, publish_at, page_html, page_doc)
                VALUES (?::uuid, ?, ?::uuid, ?::uuid, 'PAGE', 'Página', 50, 'PUBLISHED', now() - interval '1 minute', '<p>x</p>', '{}'::jsonb)""",
                page, t.tenantId(), courseId, sectionId));
        assertThat(api.put(student, base() + "/items/" + page + "/progress", "{\"deltaSeconds\":5,\"position\":5}")).hasStatus(404);
        assertThat(api.post(student, base() + "/items/" + page + "/progress/complete", "{}")).hasStatus(404);
        assertThat(TenantApi.<Integer>json(api.get(student, base() + "/progress"), "$.course.total")).isEqualTo(2);
    }

    @Test
    void participantsNeedEnrolViewAndOmitStrangersAndTeachers() {
        assertThat(api.post(student, base() + "/items/" + linkItem + "/progress/complete", "{}")).hasStatusOk();
        String ids = studentId + "," + outsiderId + "," + teacherId;
        assertThat(api.get(student, base() + "/progress/participants?userIds=" + ids)).hasStatus(403);
        var r = api.get(teacher, base() + "/progress/participants?userIds=" + ids);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$[*].userId")).containsExactly(studentId);
        assertThat(TenantApi.<Integer>json(r, "$[0].percent")).isEqualTo(50);
    }

    @Test
    void forumMessageCompletesTheActivityItemOnlyForStudents() {
        var created = api.post(teacher, base() + "/forum/activities",
                "{\"sectionId\":\"%s\",\"title\":\"Debate\",\"prompt\":\"Consigna\",\"policy\":\"OPEN\",\"acceptAnswers\":false,\"dueAt\":null}"
                        .formatted(sectionId));
        assertThat(created).hasStatus(201);
        String item = TenantApi.json(created, "$.itemId");
        String space = TenantApi.json(created, "$.spaceId");
        publishItem(item);
        String topics = base() + "/forum/spaces/" + space + "/topics";
        String body = "{\"category\":\"QUESTIONS\",\"title\":\"Aporte\",\"body\":\"Cuerpo\",\"attachmentIds\":[]}";

        String filter = "$.items[?(@.itemId=='" + item + "')].completed";
        assertThat(api.post(teacher, topics, body)).hasStatus(201);
        assertThat(TenantApi.<Boolean>json(api.get(teacher, base() + "/progress"), "$.tracked")).isFalse();
        assertThat(ProgressFlowTest.<Boolean>first(TenantApi.body(api.get(student, base() + "/progress")), filter)).isFalse();

        assertThat(api.post(student, topics, body)).hasStatus(201);
        String mine = TenantApi.body(api.get(student, base() + "/progress"));
        assertThat(ProgressFlowTest.<Boolean>first(mine, filter)).isTrue();
        assertThat(TenantApi.<Integer>json(api.get(student, base() + "/progress"), "$.course.done")).isEqualTo(1);
    }
}
