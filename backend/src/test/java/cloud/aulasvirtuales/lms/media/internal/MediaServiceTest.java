package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class MediaServiceTest extends AbstractIntegrationTest {

    @Autowired Videos videos;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void seed() { t = fixtures.provision("med"); }

    @Test
    void createsReadyYouTubeVideosWithANoCookieEmbed() {
        VideoView v = TenantContext.runAs(t.tenantId(), () ->
                videos.createYouTube(videos.parseYouTube("https://youtu.be/dQw4w9WgXcQ"), "Clase 1", t.adminUserId()));
        assertThat(v.provider()).isEqualTo(MediaProvider.YOUTUBE);
        assertThat(v.status()).isEqualTo(VideoStatus.READY);
        assertThat(v.title()).isEqualTo("Clase 1");
        assertThat(v.embedUrl()).isEqualTo("https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ");
        assertThat(TenantContext.runAs(t.tenantId(), () -> videos.find(v.id()))).contains(v);
        assertThat(TenantContext.runAs(t.tenantId(), () -> videos.findAll(List.of(v.id())))).containsOnlyKeys(v.id());
    }

    @Test
    void blankTitlesFallBackAndInvalidLinksAreRejected() {
        VideoView v = TenantContext.runAs(t.tenantId(), () ->
                videos.createYouTube(videos.parseYouTube("https://www.youtube.com/watch?v=dQw4w9WgXcQ"), "  ", t.adminUserId()));
        assertThat(v.title()).isEqualTo(MediaService.FALLBACK_TITLE);
        assertThatThrownBy(() -> videos.parseYouTube("https://vimeo.com/1"))
                .satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.LINK_INVALID));
    }

    @Test
    void videosAreIsolatedPerInstitutionAndCanBeDeleted() {
        VideoView v = TenantContext.runAs(t.tenantId(), () ->
                videos.createYouTube(videos.parseYouTube("https://youtu.be/dQw4w9WgXcQ"), "Mía", t.adminUserId()));
        TestFixtures.ProvisionedTenant other = fixtures.provision("med2");
        assertThat(TenantContext.runAs(other.tenantId(), () -> videos.find(v.id()))).isEmpty();
        TenantContext.runAs(t.tenantId(), () -> videos.delete(v.id()));
        assertThat(TenantContext.runAs(t.tenantId(), () -> videos.find(v.id()))).isEmpty();
    }

    @Test
    void titleFallsBackWhenOEmbedIsDisabledInTests() {
        assertThat(videos.youTubeTitle(videos.parseYouTube("https://youtu.be/dQw4w9WgXcQ"))).isEqualTo(MediaService.FALLBACK_TITLE);
    }

    @Test
    void truncateNeverSplitsASurrogatePair() {
        assertThat(MediaService.truncate("a".repeat(254) + "😀" + "b")).isEqualTo("a".repeat(254) + "😀");
        assertThat(MediaService.truncate("a".repeat(255) + "😀")).isEqualTo("a".repeat(255));
    }

    @Test
    void abbreviateStripsControlCharactersAndCutsByCodePoints() {
        assertThat(MediaService.abbreviate("ab\ncd\te\u0000f")).isEqualTo("ab cd e f");
        assertThat(MediaService.abbreviate("a".repeat(79) + "😀😀")).isEqualTo("a".repeat(79) + "😀…");
    }
}
