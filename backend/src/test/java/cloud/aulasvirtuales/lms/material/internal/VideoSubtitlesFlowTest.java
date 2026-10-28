package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/** Idiomas de subtítulos y storyboard (spec 2026-10-28, B): el servicio los informa, AV los guarda al releer y {@code VideoInfo} los expone. */
@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoSubtitlesFlowTest extends VideoServiceFlowSupport {

    @Test
    void webhookRereadStoresLanguagesAndStoryboardAndLaterOverwritesThem() throws Exception {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.simulateUpload(vid);
        service.setStatus(vid, "ready", 120.0, 100L);
        assertThat(completeServiceVideoWithoutUpload(item, null)).hasStatusOk();
        assertThat(itemVideo(item, "subtitleLanguages")).isEqualTo(List.of());
        assertThat(itemVideo(item, "storyboard")).isEqualTo(false);

        service.setSubtitles(vid, List.of("es", "en"), true);
        assertThat(postWebhook("video.analysis_ready", vid, null)).hasStatusOk();
        assertThat(itemVideo(item, "subtitleLanguages")).isEqualTo(List.of("es", "en"));
        assertThat(itemVideo(item, "storyboard")).isEqualTo(true);

        service.setSubtitles(vid, null, false);   // gateway antiguo o subtítulos retirados
        assertThat(postWebhook("video.analysis_ready", vid, null)).hasStatusOk();
        assertThat(itemVideo(item, "subtitleLanguages")).isEqualTo(List.of());
        assertThat(itemVideo(item, "storyboard")).isEqualTo(false);
    }
}
