package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/** The backend decides the destination: the video service only if it is configured and not overridden by S3 (ADR-0028). */
@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoDestinationFlowTest extends VideoServiceFlowSupport {

    @Test
    void assignedAndConfiguredVideosGoToTheVideoService() {
        var r = requestServiceVideo(teacher, section("Vídeos"), "clase.mp4", 10);
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.provider").isEqualTo("VIDEO_SERVICE");
        assertThat(r).bodyJson().extractingPath("$.assetId").isNull();
        assertThat(service.count("POST", "/v1/videos")).isEqualTo(1);
        assertThat(quota("videoProvider")).isEqualTo("VIDEO_SERVICE");
    }

    @Test
    void institutionsAssignedToS3UploadThereEvenWithTheServiceConfigured() {
        setVideoProvider(MediaProvider.S3);
        assertThat(requestServiceVideo(teacher, section("Vídeos"), "clase.mp4", 10)).hasStatus(201)
                .bodyJson().extractingPath("$.provider").isEqualTo("S3");
        assertThat(service.count("POST", "/v1/videos")).isZero();
        assertThat(quota("videoProvider")).isEqualTo("S3");
    }

    @Test
    void assignedWithoutTheServiceConfiguredFallsBackToS3() {
        VideoServiceTestSettings.clear(settings, rootId);
        String s = section("Vídeos");
        assertThat(requestServiceVideo(teacher, s, "clase.mp4", 10)).hasStatus(201).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        assertThat(itemTitles(teacher, s)).containsExactly("clase");
        assertThat(service.count("POST", "/v1/videos")).isZero();
    }

    @Test
    void otherFormatsAreAcceptedOnTheVideoServiceButNotOnS3() {
        String s = section("Vídeos");
        assertThat(requestS3Video(teacher, s, "clase.mov", "video/quicktime", 10)).hasStatus(201)
                .bodyJson().extractingPath("$.provider").isEqualTo("VIDEO_SERVICE");
        setVideoProvider(MediaProvider.S3);
        assertThat(requestS3Video(teacher, s, "clase.mov", "video/quicktime", 10)).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VIDEO_FORMAT_UNSUPPORTED");
    }

    @Test
    void switchingToS3SendsNewVideosThereAndKeepsTheServiceOnes() {
        String s = section("Vídeos");
        String serviceItem = serviceVideoItem(s, "servicio.mp4", 10);
        setVideoProvider(MediaProvider.S3);
        assertThat(requestServiceVideo(teacher, s, "s3.mp4", 10)).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        assertThat(itemVideo(serviceItem, "provider")).isEqualTo("VIDEO_SERVICE");
        assertThat(serviceIdOf(serviceItem)).isNotBlank();
    }
}
