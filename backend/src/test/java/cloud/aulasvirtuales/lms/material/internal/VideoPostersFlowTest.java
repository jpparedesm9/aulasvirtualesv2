package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;

/**
 * {@code GET /courses/{id}/material/video-posters}: pósters firmados de los vídeos del servicio, en un endpoint aparte (el token autoriza
 * todos los recursos del vídeo y no debe viajar en el material). Misma visibilidad que el material; nunca se cachea ni se registra.
 */
@Import(MaterialFlowSupport.MemoryStorage.class)
@ExtendWith(OutputCaptureExtension.class)
class VideoPostersFlowTest extends VideoServiceFlowSupport {

    static final Pattern POSTER = Pattern.compile("^http://127\\.0\\.0\\.1:\\d+/delivery/p/prj_[^/]+/\\d+/[0-9a-f]{64}/vid_[^/]+/poster\\.jpg$");

    String posters() { return "/api/tenant/courses/" + courseId + "/material/video-posters"; }

    String readyItem(String sectionId) {
        String item = serviceVideoItem(sectionId, "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.simulateUpload(vid);
        service.setStatus(vid, "ready", 10.0, 100L);
        assertThat(completeServiceVideoWithoutUpload(item, null)).hasStatusOk();
        return item;
    }

    Map<String, String> postersOf(String token) {
        var r = api.get(token, posters());
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.posters");
    }

    @Test
    void editorGetsEveryReadyServiceVideoNoStoreAndOnlyThatShape() throws Exception {
        String s = section("Vídeos");
        String ready = readyItem(s);
        String created = serviceVideoItem(s, "otra.mp4", 10);   // CREATED: aún sin póster
        youtube(s, "https://youtu.be/dQw4w9WgXcQ");
        var r = api.get(teacher, posters());
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        Map<String, String> p = TenantApi.json(r, "$.posters");
        assertThat(p).containsOnlyKeys(ready).doesNotContainKey(created);
        assertThat(p.get(ready)).matches(POSTER).contains("/" + serviceIdOf(ready) + "/poster.jpg");
        assertThat(TenantApi.<Map<String, Object>>json(r, "$")).containsOnlyKeys("posters");
    }

    @Test
    void sameUrlOnTwoCallsInTheSameHour() {
        String ready = readyItem(section("Vídeos"));
        Map<String, String> a = postersOf(teacher);
        Map<String, String> b = postersOf(teacher);
        // dentro de una hora la URL es idéntica; solo puede cambiar si la prueba cruza justo el cambio de hora
        if (a.get(ready).equals(b.get(ready))) assertThat(b).isEqualTo(a);
        else assertThat(java.time.Instant.now().getEpochSecond() % 3600).isLessThan(5);
    }

    @Test
    void studentOnlySeesPublishedItems() {
        String s = section("Vídeos");
        String live = readyItem(s);
        String draft = readyItem(s);
        publishSection(s);
        publishItem(live);
        assertThat(postersOf(student)).containsOnlyKeys(live);
        assertThat(postersOf(teacher)).containsOnlyKeys(live, draft);
    }

    @Test
    void studentSeesNothingWhileTheSectionIsDraft() {
        String s = section("Vídeos");
        String item = readyItem(s);
        publishItem(item);
        assertThat(postersOf(student)).isEmpty();
    }

    @Test
    void hiddenCourseIs404ForStudent() {
        String s = section("Vídeos");
        String item = readyItem(s);
        publishSection(s);
        publishItem(item);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"visible\":false}")).hasStatusOk();
        assertThat(api.get(student, posters())).hasStatus(404);
    }

    @Test
    void unconfiguredServiceGivesAnEmptyMapAndNoCall() {
        String s = section("Vídeos");
        readyItem(s);
        cloud.aulasvirtuales.lms.support.VideoServiceTestSettings.clear(settings, rootId);
        int before = service.requests().size();
        assertThat(postersOf(teacher)).isEmpty();
        assertThat(service.requests()).hasSize(before);
    }

    @Test
    void theMaterialPayloadNeverCarriesTheToken() throws Exception {
        String s = section("Vídeos");
        readyItem(s);
        String url = postersOf(teacher).values().iterator().next();
        String sig = url.split("/")[url.split("/").length - 3];
        assertThat(getMaterial(teacher, false).getResponse().getContentAsString()).doesNotContain(sig).doesNotContain("poster.jpg");
    }

    @Test
    void theUrlIsNeverLogged(CapturedOutput output) {
        String s = section("Vídeos");
        readyItem(s);
        String url = postersOf(teacher).values().iterator().next();
        String sig = url.split("/")[url.split("/").length - 3];
        assertThat(output.getAll()).doesNotContain(sig).doesNotContain("poster.jpg");
    }

    @Test
    void everyVisibleItemSharingAVideoGetsTheSameUrlAndHiddenOnesNone() {
        String s = section("Vídeos");
        String a = readyItem(s);
        String b = readyItem(s);
        String hidden = readyItem(s);
        tenantSql(jdbc -> {
            jdbc.update("UPDATE course_item SET video_id = (SELECT video_id FROM course_item WHERE id = ?::uuid) WHERE id = ?::uuid", a, b);
            jdbc.update("UPDATE course_item SET video_id = (SELECT video_id FROM course_item WHERE id = ?::uuid) WHERE id = ?::uuid", a, hidden);
        });
        publishSection(s);
        publishItem(a);
        publishItem(b);
        Map<String, String> forStudent = postersOf(student);
        assertThat(forStudent).containsOnlyKeys(a, b);
        assertThat(forStudent.get(a)).isEqualTo(forStudent.get(b));
        assertThat(postersOf(teacher)).containsOnlyKeys(a, b, hidden);
    }

    @Test
    void scheduledItemAndSectionAreHiddenFromTheStudent() {
        String live = section("Vídeos");
        String liveItem = readyItem(live);
        String scheduledItem = readyItem(live);
        String later = section("Más tarde");
        String inSection = readyItem(later);
        publishSection(live);
        publishItem(liveItem);
        String inOneHour = java.time.Instant.now().plus(java.time.Duration.ofHours(1)).toString();
        assertThat(api.put(teacher, "/api/tenant/items/" + scheduledItem + "/publication",
                "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(inOneHour))).hasStatusOk();
        assertThat(api.put(teacher, "/api/tenant/sections/" + later + "/publication",
                "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(inOneHour))).hasStatusOk();
        publishItem(inSection);
        assertThat(postersOf(student)).containsOnlyKeys(liveItem);
    }

    @Test
    void nonMemberGetsTheSameRefusalAsTheMaterial() {
        readyItem(section("Vídeos"));
        int expected = getMaterial(outsider, false).getResponse().getStatus();
        assertThat(expected).isIn(403, 404);
        assertThat(api.get(outsider, posters())).hasStatus(expected);
    }
}
