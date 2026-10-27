package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceSignatures;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/** Reproducción embebida del servicio de vídeo (spec VIDEO_SERVICE §3.5) y espacio de comentarios (VideoSpaces). */
@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoServicePlaybackFlowTest extends VideoServiceFlowSupport {

    static final Pattern EMBED = Pattern.compile("^(http://127\\.0\\.0\\.1:\\d+)/delivery/embed/(vid_[^?]+)\\?t=(prj_[^.]+)\\.(\\d+)\\.([0-9a-f]{64})&progress=5$");

    String playback(String itemId) { return "/api/tenant/items/" + itemId + "/playback"; }

    String byItem(String itemId) { return "/api/tenant/courses/" + courseId + "/forum/video/by-item/" + itemId; }

    String readyItem(String sectionId) {
        String item = serviceVideoItem(sectionId, "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.simulateUpload(vid);
        service.setStatus(vid, "ready", 10.0, 100L);
        assertThat(completeServiceVideoWithoutUpload(item, null)).hasStatusOk();
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        return item;
    }

    String processingItem(String sectionId) {
        String item = serviceVideoItem(sectionId, "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.simulateUpload(vid);
        service.setStatus(vid, "processing", null, null);
        assertThat(completeServiceVideoWithoutUpload(item, null)).hasStatusOk();
        assertThat(videoStatusOf(item)).isEqualTo("PROCESSING");
        return item;
    }

    @Test
    void tokenMatchesReferenceSigner() {
        String item = readyItem(section("Vídeos"));
        String vid = serviceIdOf(item);
        var r = api.get(teacher, playback(item));
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.type")).isEqualTo("iframe");
        assertThat(TenantApi.<String>json(r, "$.protocol")).isEqualTo("video-service");
        String embed = TenantApi.json(r, "$.embedUrl");
        Matcher m = EMBED.matcher(embed);
        assertThat(m.matches()).as(embed).isTrue();
        String origin = m.group(1);
        long exp = Long.parseLong(m.group(4));
        String sig = VideoServiceSignatures.playbackToken(FakeVideoService.PLAYBACK_SECRET, vid, exp);
        assertThat(m.group(2)).isEqualTo(vid);
        assertThat(m.group(3)).isEqualTo(FakeVideoService.PROJECT_ID);
        assertThat(m.group(5)).isEqualTo(sig);
        assertThat(TenantApi.<String>json(r, "$.base")).isEqualTo(origin + "/delivery/p/" + FakeVideoService.PROJECT_ID + "/" + exp + "/" + sig + "/" + vid);
        assertThat(TenantApi.<String>json(r, "$.playerOrigin")).isEqualTo(origin);
        assertThat(service.count("GET", "/v1/videos/" + vid + "*")).isLessThanOrEqualTo(1);   // solo la lectura del complete, nunca al reproducir
    }

    @Test
    void noHttpCallToTheServiceWhenPlaying() {
        String item = readyItem(section("Vídeos"));
        int before = service.requests().size();
        assertThat(api.get(teacher, playback(item))).hasStatusOk();
        assertThat(service.requests()).hasSize(before);
    }

    @Test
    void expWithinTtl() {
        String item = readyItem(section("Vídeos"));
        Instant before = Instant.now();
        var r = api.get(teacher, playback(item));
        Instant after = Instant.now();
        Matcher m = EMBED.matcher(TenantApi.<String>json(r, "$.embedUrl"));
        assertThat(m.matches()).isTrue();
        long exp = Long.parseLong(m.group(4));
        assertThat(exp).isBetween(before.plus(Duration.ofHours(2)).getEpochSecond(), after.plus(Duration.ofHours(2)).getEpochSecond());
        assertThat(Instant.parse(TenantApi.<String>json(r, "$.expiresAt")).getEpochSecond()).isEqualTo(exp);
    }

    @Test
    void processingIsPlayable() {
        String item = processingItem(section("Vídeos"));
        var r = api.get(teacher, playback(item));
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.protocol")).isEqualTo("video-service");
    }

    @Test
    void createdIs409() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        assertThat(api.get(teacher, playback(item))).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_NOT_READY");
    }

    @Test
    void youTubeKeepsItsProtocolWithoutServiceFields() {
        String yt = youtube(section("Vídeos"), "https://youtu.be/dQw4w9WgXcQ");
        var r = api.get(teacher, playback(yt));
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.protocol")).isEqualTo("youtube");
        assertThat(TenantApi.<Object>json(r, "$.base")).isNull();
        assertThat(TenantApi.<Object>json(r, "$.playerOrigin")).isNull();
    }

    @Test
    void commentSpaceExistsForReadyVideoServiceItem() {
        String item = readyItem(section("Vídeos"));
        assertThat(api.get(teacher, byItem(item))).hasStatusOk().bodyJson().extractingPath("$.spaceId").isNotNull();
    }

    @Test
    void absentWhileProcessing() {
        String item = processingItem(section("Vídeos"));
        assertThat(api.get(teacher, byItem(item))).hasStatus(404);
    }
}
