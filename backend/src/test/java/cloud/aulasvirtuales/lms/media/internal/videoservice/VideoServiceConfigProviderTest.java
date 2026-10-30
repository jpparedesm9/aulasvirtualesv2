package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;

class VideoServiceConfigProviderTest {

    private static final String KEY = "vp_ABCDEFGHIJKLMNOPQRSTUV";
    private static final String PLAYBACK = "0123456789abcdef".repeat(4);
    private static final String WEBHOOK = "whsec_abcdefghijklmnopqrstuvwxyz012345";

    private static VideoServiceConfigProvider providerWith(Map<String, String> values) {
        PlatformSettings settings = mock(PlatformSettings.class);
        when(settings.snapshot()).thenReturn(new PlatformSettings.Snapshot(1, values));
        return new VideoServiceConfigProvider(settings);
    }

    private static Map<String, String> full() {
        return Map.of(SettingKeys.VIDEO_SERVICE_API_BASE_URL, "https://video-api.kiwikoders.com",
                SettingKeys.VIDEO_SERVICE_DELIVERY_BASE_URL, "https://video.kiwikoders.com:8443/",
                SettingKeys.VIDEO_SERVICE_PROJECT_ID, "prj_01ARZ3NDEKTSV4RRFFQ69G5FAV",
                SettingKeys.VIDEO_SERVICE_API_KEY, KEY,
                SettingKeys.VIDEO_SERVICE_PLAYBACK_SECRET, PLAYBACK);
    }

    @Test
    void withoutSettingsItIsNotConfiguredAndAnalysisDefaultsToOn() {
        VideoServiceConfigProvider provider = providerWith(Map.of());
        VideoServiceConfig c = provider.current();
        assertThat(c.isConfigured()).isFalse();
        assertThat(c.canVerifyWebhooks()).isFalse();
        assertThat(c.analysisRequested()).isTrue();
        assertThat(c.deliveryOrigin()).isEmpty();
        assertThatThrownBy(provider::require).isInstanceOf(DomainException.class);
    }

    @Test
    void configuredWhenTheFiveRequiredSettingsArePresent() {
        VideoServiceConfig c = providerWith(full()).current();
        assertThat(c.isConfigured()).isTrue();
        assertThat(c.canVerifyWebhooks()).isFalse();
        assertThat(c.deliveryOrigin()).isEqualTo("https://video.kiwikoders.com:8443");
        assertThat(providerWith(full()).require().projectId()).isEqualTo("prj_01ARZ3NDEKTSV4RRFFQ69G5FAV");
    }

    @Test
    void webhookSecretEnablesVerificationAndAnalysisOffIsHonoured() {
        VideoServiceConfig c = new VideoServiceConfig("https://a.example", "https://b.example", "prj_x", KEY, PLAYBACK, WEBHOOK, "", "off", "pt-BR");
        assertThat(c.canVerifyWebhooks()).isTrue();
        assertThat(c.analysisRequested()).isFalse();
        assertThat(new VideoServiceConfig(null, null, null, null, null, null, null, "on", null).analysisRequested()).isTrue();
        assertThat(new VideoServiceConfig(null, null, null, null, null, null, null, "", null).analysisRequested()).isTrue();
    }

    @Test
    void toStringNeverExposesSecrets() {
        VideoServiceConfig c = new VideoServiceConfig("https://a.example", "https://b.example", "prj_01ARZ3NDEKTSV4RRFFQ69G5FAV", KEY, PLAYBACK, WEBHOOK, "p", "on", "es");
        assertThat(c.toString()).doesNotContain("vp_").doesNotContain(KEY).doesNotContain(PLAYBACK).doesNotContain(WEBHOOK);
    }

    @Test
    void withProposedOverridesOnlyNonBlankValues() {
        VideoServiceConfig current = providerWith(full()).current();
        VideoServiceConfig proposed = new VideoServiceConfig("", "", "", "vp_NEWNEWNEWNEWNEWNEWNEW", "", WEBHOOK, "", "", "");
        VideoServiceConfig merged = current.withProposed(proposed);
        assertThat(merged.apiKey()).isEqualTo("vp_NEWNEWNEWNEWNEWNEWNEW");
        assertThat(merged.apiBaseUrl()).isEqualTo("https://video-api.kiwikoders.com");
        assertThat(merged.playbackSecret()).isEqualTo(PLAYBACK);
        assertThat(merged.canVerifyWebhooks()).isTrue();
    }

    @Test
    void databaseFailuresMeanNotConfiguredAndLeaveOnlyTheExceptionClassInTheLog() {
        PlatformSettings settings = mock(PlatformSettings.class);
        when(settings.snapshot()).thenThrow(new DataAccessResourceFailureException("jdbc:postgresql://secreto/clave-super-secreta"));
        Logger logger = (Logger) LoggerFactory.getLogger(VideoServiceConfigProvider.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            VideoServiceConfigProvider provider = new VideoServiceConfigProvider(settings);
            assertThat(provider.current().isConfigured()).isFalse();
            assertThatThrownBy(provider::require).isInstanceOf(DomainException.class);
            assertThat(appender.list).isNotEmpty().allSatisfy(e -> {
                assertThat(e.getLevel()).isEqualTo(Level.WARN);
                assertThat(e.getFormattedMessage()).contains("DataAccessResourceFailureException").doesNotContain("secreto");
                assertThat(e.getThrowableProxy()).isNull();
            });
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void otherErrorsAreNotSwallowed() {
        PlatformSettings settings = mock(PlatformSettings.class);
        when(settings.snapshot()).thenThrow(new IllegalStateException("bug"));
        assertThatThrownBy(() -> new VideoServiceConfigProvider(settings).current()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void propertiesDefaultsAndPlaybackTtlCap() {
        VideoServiceProperties p = new VideoServiceProperties(null, null, null, null, null, null, null);
        assertThat(p.playbackTtl()).isEqualTo(Duration.ofHours(2));
        assertThat(p.posterValidity()).isEqualTo(Duration.ofHours(3));
        assertThat(p.webhookUrl()).endsWith("/api/webhooks/video-service");
        assertThat(p.knowledge().maxKnowledgeBytes()).isEqualTo(8L * 1024 * 1024);
        assertThat(p.index().enabled()).isTrue();
        assertThatThrownBy(() -> new VideoServiceProperties("https://api.x.test/", null, null, Duration.parse("PT25H"), null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new VideoServiceProperties(null, null, null, null, null, null, Duration.ofHours(24)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new VideoServiceProperties(null, null, null, null, null, null, Duration.ofMinutes(30)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new VideoServiceProperties(null, null, null, null, null, null, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new VideoServiceProperties(null, null, null, null, null, null, Duration.ofHours(23)).posterValidity()).isEqualTo(Duration.ofHours(23));
        assertThat(new VideoServiceProperties(null, null, null, null, null, null, Duration.ofHours(1)).posterValidity()).isEqualTo(Duration.ofHours(1));
        assertThat(new VideoServiceProperties("https://api.x.test/", null, null, Duration.ofHours(24), null, null, null).webhookUrl())
                .isEqualTo("https://api.x.test/api/webhooks/video-service");
    }
}
