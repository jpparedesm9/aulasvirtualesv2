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
    void beatsAccumulateButAreCappedByRealTime() {
        beat(student, video, 30, 30, 100);                 // primer latido: hasta 30 s
        String second = beat(student, video, 30, 60, 100); // inmediato: solo +2 s, nunca 30
        String mine = TenantApi.body(api.get(student, base() + "/progress"));
        assertThat(ProgressFlowTest.<Integer>first(mine, "$.items[?(@.itemId=='" + video + "')].position")).isEqualTo(60);
        assertThat(second).contains("\"completed\":false");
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

    @Test
    void editorsAndOutsidersAreNotTracked() {
        assertThat(api.put(teacher, base() + "/items/" + video + "/progress", "{\"deltaSeconds\":5,\"position\":5}")).hasStatus(403);
        assertThat(TenantApi.<Boolean>json(api.get(teacher, base() + "/progress"), "$.tracked")).isFalse();
        assertThat(api.put(outsider, base() + "/items/" + video + "/progress", "{\"deltaSeconds\":5,\"position\":5}").getResponse().getStatus()).isIn(403, 404);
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
        var r = api.put(student, "/api/tenant/courses/" + otherCourse + "/items/" + video + "/progress", "{\"deltaSeconds\":5,\"position\":5}");
        assertThat(r.getResponse().getStatus()).isIn(403, 404);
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
