package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoPlaybackFlowTest extends VideoFlowSupport {

    static final Pattern EMBED = Pattern.compile("^https://player\\.mediadelivery\\.net/embed/12345/([0-9a-f-]{36})\\?token=([0-9a-f]{64})&expires=(\\d+)$");

    @Autowired Videos videos;

    String playback(String itemId) { return "/api/tenant/items/" + itemId + "/playback"; }

    String readyVideo(String sectionId) {
        String item = videoItem(sectionId, "clase.mp4", 10);
        bunny.setStatus(guidOf(item), 4, 60, 500);
        UUID videoId = UUID.fromString(videoIdOf(item));
        TenantContext.runAs(t.tenantId(), () -> videos.refreshFromProvider(videoId));
        return item;
    }

    @Test
    void studentsGetASignedFifteenMinuteUrlOnlyForPublishedItems() {
        String s = section("Vídeos");
        String item = readyVideo(s);
        assertThat(api.get(student, playback(item))).hasStatus(404);       // borrador: ni siquiera existe para la alumna
        publishSection(s);
        publishItem(item);

        var r = api.get(student, playback(item));
        assertThat(r).hasStatusOk();
        assertThat(r).bodyJson().extractingPath("$.type").isEqualTo("iframe");
        assertThat(r).bodyJson().extractingPath("$.url").isNull();
        assertThat(r).bodyJson().extractingPath("$.protocol").isEqualTo("bunny");
        assertThat(r).bodyJson().extractingPath("$.base").isNull();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        String url = TenantApi.json(r, "$.embedUrl");
        Matcher m = EMBED.matcher(url);
        assertThat(m.matches()).as(url).isTrue();
        assertThat(m.group(1)).isEqualTo(guidOf(item));
        long expires = Long.parseLong(m.group(3));
        long now = Instant.now().getEpochSecond();
        assertThat(expires).isBetween(now + 900 - 60, now + 900 + 60);
        assertThat(m.group(2)).isEqualTo(sha256(FakeBunny.TOKEN_KEY + guidOf(item) + expires));
        assertThat(Instant.parse(TenantApi.json(r, "$.expiresAt")).getEpochSecond()).isEqualTo(expires);
        assertThat(api.get(outsider, playback(item))).hasStatus(403);
    }

    @Test
    void teachersPreviewTheirDrafts() {
        String item = readyVideo(section("Vídeos"));
        assertThat(api.get(teacher, playback(item))).hasStatusOk();
    }

    @Test
    void notReadyAndMissingTokenKeyAreConflicts() {
        String s = section("Vídeos");
        String pending = videoItem(s, "pendiente.mp4", 10);
        assertThat(api.get(teacher, playback(pending))).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_NOT_READY");
        String ready = readyVideo(s);
        settings.clear(rootId, SettingKeys.BUNNY_TOKEN_KEY);
        assertThat(api.get(teacher, playback(ready))).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEDIA_NOT_CONFIGURED");
    }

    @Test
    void youTubeItemsReturnTheirNoCookieEmbedAndOtherKindsAreNotFound() {
        String s = section("Vídeos");
        String yt = youtube(s, "https://youtu.be/dQw4w9WgXcQ");
        var r = api.get(teacher, playback(yt));
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.embedUrl").isEqualTo("https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ");
        assertThat(r).bodyJson().extractingPath("$.type").isEqualTo("iframe");
        assertThat(r).bodyJson().extractingPath("$.protocol").isEqualTo("youtube");
        assertThat(r).bodyJson().extractingPath("$.expiresAt").isNull();
        assertThat(api.get(teacher, playback(link(s, "Enlace", "https://example.org")))).hasStatus(404);
    }

    @Test
    void anotherInstitutionCannotSignOurVideos() {
        String item = readyVideo(section("Vídeos"));
        TestFixtures.ProvisionedTenant other = fixtures.provision("pbk");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, playback(item))).hasStatus(404);
    }

    @Test
    void studentsNeverGetAUrlForScheduledItemsDraftSectionsOrHiddenCourses() {
        String s = section("Vídeos");
        String item = readyVideo(s);
        publishItem(item);                                                  // ítem publicado dentro de una sección en borrador
        assertThat(api.get(student, playback(item))).hasStatus(404);
        publishSection(s);
        assertThat(api.get(student, playback(item))).hasStatusOk();

        String future = Instant.now().plusSeconds(3600).toString();
        assertThat(api.put(teacher, "/api/tenant/items/" + item + "/publication",
                "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(future))).hasStatusOk();
        assertThat(api.get(student, playback(item))).hasStatus(404);
        assertThat(api.get(teacher, playback(item))).hasStatusOk();

        publishItem(item);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"visible\":false}")).hasStatusOk();
        assertThat(api.get(student, playback(item))).hasStatus(404);
        assertThat(api.get(teacher, playback(item))).hasStatusOk();
    }

    @Test
    void turningThePermissionOffKeepsBunnyVideosPlayable() {
        String s = section("Vídeos");
        String item = readyVideo(s);
        setVideoProvider(null);
        var r = api.get(teacher, playback(item));
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.type").isEqualTo("iframe");
        assertThat(EMBED.matcher(TenantApi.json(r, "$.embedUrl")).matches()).isTrue();
        assertThat(requestVideoUpload(teacher, s, "nuevo.mp4", 10)).bodyJson().extractingPath("$.provider").isEqualTo("S3");
    }
}
