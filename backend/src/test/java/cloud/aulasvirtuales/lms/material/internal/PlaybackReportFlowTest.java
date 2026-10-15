package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/** Informe de arranque y cortes de una reproducción S3 (spec 2026-10-14 §3.2): registro y contadores, sin base de datos. */
@Import(MaterialFlowSupport.MemoryStorage.class)
class PlaybackReportFlowTest extends MaterialFlowSupport {

    @Autowired MeterRegistry registry;

    String report(String itemId) { return "/api/tenant/items/" + itemId + "/playback/report"; }

    static final String BODY = "{\"startupMs\":850,\"stalls\":2,\"playedSeconds\":120}";

    double count(String name) { return registry.counter(name, "delivery", "presigned").count(); }

    @Test
    void recordsAReportForAVisibleS3Video() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[10]);
        publishSection(s);
        publishItem(item);
        double reports = count("video.playback.reports");
        double stalls = count("video.playback.stalls");

        assertThat(api.post(student, report(item), BODY)).hasStatus(204);

        assertThat(count("video.playback.reports")).isEqualTo(reports + 1);
        assertThat(count("video.playback.stalls")).isEqualTo(stalls + 2);
        assertThat(registry.summary("video.playback.startup.ms", "delivery", "presigned").max()).isGreaterThanOrEqualTo(850);
    }

    @Test
    void teachersMayReportOnDraftsStudentsMayNot() {
        String item = s3VideoItem(section("Vídeos"), "borrador.mp4", new byte[4]);
        assertThat(api.post(teacher, report(item), BODY)).hasStatus(204);
        assertThat(api.post(student, report(item), BODY)).hasStatus(404);
    }

    @Test
    void rejectsNonS3VideosOutOfRangeValuesAndOutsiders() {
        String s = section("Vídeos");
        String yt = youtube(s, "https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        String item = s3VideoItem(s, "clase.mp4", new byte[4]);
        publishSection(s);
        publishItem(yt);
        publishItem(item);
        assertThat(api.post(student, report(yt), BODY)).hasStatus(404);
        assertThat(api.post(student, report(item), "{\"startupMs\":-1,\"stalls\":0,\"playedSeconds\":0}")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(api.post(student, report(item), "{\"startupMs\":0,\"stalls\":1001,\"playedSeconds\":0}")).hasStatus(422);
        assertThat(api.post(outsider, report(item), BODY)).hasStatus(403);
    }
}
