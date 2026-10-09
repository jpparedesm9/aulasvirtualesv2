package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/** Vídeo S3: GET prefirmado de 1 h, en línea, con la misma regla de visibilidad que Bunny (ADR-0028). */
@Import(MaterialFlowSupport.MemoryStorage.class)
class S3VideoPlaybackFlowTest extends MaterialFlowSupport {

    String playback(String itemId) { return "/api/tenant/items/" + itemId + "/playback"; }

    @Test
    void studentsGetAOneHourInlineUrlOnlyForPublishedItems() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[10]);
        assertThat(api.get(student, playback(item))).hasStatus(404);
        publishSection(s);
        publishItem(item);

        var r = api.get(student, playback(item));
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(r).bodyJson().extractingPath("$.type").isEqualTo("file");
        assertThat(r).bodyJson().extractingPath("$.embedUrl").isNull();
        String assetId = (String) itemVideo(item, "externalId");
        assertThat((String) TenantApi.json(r, "$.url")).startsWith("memory://get/" + key(assetId) + "?disposition=inline%3B");
        long expires = Instant.parse(TenantApi.json(r, "$.expiresAt")).getEpochSecond();
        long now = Instant.now().getEpochSecond();
        assertThat(expires).isBetween(now + 3600 - 60, now + 3600 + 60);
        assertThat(api.get(outsider, playback(item))).hasStatus(403);
    }

    @Test
    void teachersPreviewDraftsAndUnfinishedUploadsAreNotReady() {
        String s = section("Vídeos");
        assertThat(api.get(teacher, playback(s3VideoItem(s, "lista.mp4", new byte[4])))).hasStatusOk();
        String pending = TenantApi.json(requestS3Video(teacher, s, "subiendo.mp4", "video/mp4", 4), "$.itemId");
        assertThat(api.get(teacher, playback(pending))).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_NOT_READY");
    }

    @Test
    void studentsNeverGetAUrlForScheduledItemsDraftSectionsOrHiddenCourses() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[4]);
        publishItem(item);                                                 // ítem publicado dentro de una sección en borrador
        assertThat(api.get(student, playback(item))).hasStatus(404);
        publishSection(s);
        assertThat(api.get(student, playback(item))).hasStatusOk();
        String future = Instant.now().plusSeconds(3600).toString();
        assertThat(api.put(teacher, "/api/tenant/items/" + item + "/publication",
                "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(future))).hasStatusOk();
        assertThat(api.get(student, playback(item))).hasStatus(404);
        assertThat(api.get(teacher, playback(item))).hasStatusOk();
    }

    @Test
    void anotherInstitutionCannotSignOurVideos() {
        String item = s3VideoItem(section("Vídeos"), "clase.mp4", new byte[4]);
        TestFixtures.ProvisionedTenant other = fixtures.provision("s3p");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, playback(item))).hasStatus(404);
    }
}
