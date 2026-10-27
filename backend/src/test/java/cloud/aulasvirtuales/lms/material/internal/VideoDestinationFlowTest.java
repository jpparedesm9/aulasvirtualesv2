package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/** El backend decide el destino: Bunny solo con permiso Y Bunny configurado; en cualquier otro caso S3 (ADR-0028). */
@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoDestinationFlowTest extends VideoFlowSupport {

    @Test
    void withPermissionAndBunnyConfiguredVideosGoToBunny() {
        var r = requestVideoUpload(teacher, section("Vídeos"), "clase.mp4", 10);
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.provider").isEqualTo("BUNNY");
        assertThat(r).bodyJson().extractingPath("$.uploadUrl").isNull();
        assertThat(bunny.count("POST", "/videos")).isEqualTo(1);
        assertThat(quota("videoProvider")).isEqualTo("BUNNY");
    }

    @Test
    void withoutPermissionVideosGoToS3EvenWithBunnyConfigured() {
        setVideoProvider(null);
        assertThat(requestVideoUpload(teacher, section("Vídeos"), "clase.mp4", 10)).hasStatus(201)
                .bodyJson().extractingPath("$.provider").isEqualTo("S3");
        assertThat(bunny.count("POST", "/videos")).isZero();
        assertThat(quota("videoProvider")).isEqualTo("S3");
    }

    @Test
    void permissionWithoutBunnyConfiguredFallsBackToS3() {
        BunnyTestSettings.clear(settings, rootId);
        String s = section("Vídeos");
        assertThat(requestVideoUpload(teacher, s, "clase.mp4", 10)).hasStatus(201).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        assertThat(itemTitles(teacher, s)).containsExactly("clase");
        assertThat(bunny.count("POST", "/videos")).isZero();
    }

    @Test
    void otherFormatsAreAcceptedOnBunnyButNotOnS3() {
        String s = section("Vídeos");
        assertThat(requestS3Video(teacher, s, "clase.mov", "video/quicktime", 10)).hasStatus(201)
                .bodyJson().extractingPath("$.provider").isEqualTo("BUNNY");
        setVideoProvider(null);
        assertThat(requestS3Video(teacher, s, "clase.mov", "video/quicktime", 10)).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VIDEO_FORMAT_UNSUPPORTED");
    }

    @Test
    void theMaxPerVideoCanBeRaisedForBunnyButIsCappedOnS3() {
        setVideoQuota(null, 5_368_709_120L);
        assertThat(quota("maxVideoBytes")).isEqualTo(5_368_709_120L);
        setVideoProvider(null);
        assertThat(quota("maxVideoBytes")).isEqualTo(1_073_741_824);
    }

    @Test
    void turningThePermissionOffSendsNewVideosToS3AndKeepsTheBunnyOnes() {
        String s = section("Vídeos");
        String bunnyItem = videoItem(s, "bunny.mp4", 10);
        setVideoProvider(null);
        assertThat(requestVideoUpload(teacher, s, "s3.mp4", 10)).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        assertThat(itemVideo(bunnyItem, "provider")).isEqualTo("BUNNY");
        assertThat(guidOf(bunnyItem)).isNotBlank();
    }
}
