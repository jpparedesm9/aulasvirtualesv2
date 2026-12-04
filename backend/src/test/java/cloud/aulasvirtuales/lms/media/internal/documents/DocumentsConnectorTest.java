package cloud.aulasvirtuales.lms.media.internal.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfig;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConfigProvider;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceConnector;
import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoServiceProperties;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.DocumentsTestSettings;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class DocumentsConnectorTest extends AbstractIntegrationTest {

    static final String OTHER_PROJECT = "prj_01J9ZX4Y7Q8R2K5M3N6P0T1V2X";
    static final String KEY = DocumentsTestSettings.API_KEY;

    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired DocumentsConnector connector;
    @Autowired DocumentsConfigProvider config;
    @Autowired VideoServiceConnector video;
    @Autowired VideoServiceConfigProvider videoConfig;
    @Autowired VideoServiceProperties props;

    final FakeVideoService fake = FakeVideoService.get();
    UUID actor;

    @BeforeEach
    void setUp() {
        fake.reset();
        actor = BunnyTestSettings.rootId(dataSource);
        settings.update(actor, Map.of(SettingKeys.VIDEO_SERVICE_API_BASE_URL, fake.baseUrl()));
        fake.keyScope(KEY, FakeVideoService.PROJECT_ID, List.of("documents"));
    }

    @AfterEach
    void clear() {
        DocumentsTestSettings.clear(settings, actor);
        VideoServiceTestSettings.clear(settings, actor);
    }

    Map<String, String> stored(List<String> keys) {
        Map<String, String> m = new LinkedHashMap<>(settings.fresh().values());
        m.keySet().retainAll(keys);
        return m;
    }

    String stored(String key) { return settings.fresh().values().get(key); }

    static void assertRejected(ThrowingCallable call, String messageKey) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION);
            assertThat(e.messageKey()).isEqualTo(messageKey);
        });
    }

    void saveVideoKey(String apiKey) {
        VideoServiceConfig proposed = videoConfig.current()
                .withProposed(new VideoServiceConfig(fake.baseUrl(), "", "", apiKey, "", "", "", "", ""));
        video.save(actor, Map.of(SettingKeys.VIDEO_SERVICE_API_KEY, apiKey), proposed, () -> false);
    }

    @Test
    void savesOnlyKeyWithDocumentsService() {
        fake.keyScope(KEY, FakeVideoService.PROJECT_ID, List.of("video"));

        assertRejected(() -> connector.save(actor, KEY, null), "error.media.documents-key-not-documents");

        assertThat(fake.count("POST", "/v1/integration/connect")).isZero();
        assertThat(stored(SettingKeys.DOCUMENTS)).isEmpty();
    }

    @Test
    void rejectsOtherProjectBothWays() {
        VideoServiceTestSettings.configure(settings, actor, fake.baseUrl());
        fake.keyScope(KEY, OTHER_PROJECT, List.of("documents"));
        assertRejected(() -> connector.save(actor, KEY, null), "error.media.documents-project-mismatch");
        assertThat(stored(SettingKeys.DOCUMENTS)).isEmpty();

        VideoServiceTestSettings.clear(settings, actor);
        // clear() drops the base URL too: without it the next call would go to the public service
        settings.update(actor, Map.of(SettingKeys.VIDEO_SERVICE_API_BASE_URL, fake.baseUrl()));
        fake.keyScope(KEY, FakeVideoService.PROJECT_ID, List.of("documents"));
        connector.save(actor, KEY, null);
        long connects = fake.count("POST", "/v1/integration/connect");
        String videoKey = "vp_test_key_other_DDDDDDDDDDDDDDDDDDDDDDDD";
        fake.keyScope(videoKey, OTHER_PROJECT, List.of("video"));

        assertRejected(() -> saveVideoKey(videoKey), "error.media.documents-project-mismatch");

        assertThat(fake.count("POST", "/v1/integration/connect")).isEqualTo(connects);
        assertThat(stored(SettingKeys.VIDEO_SERVICE_API_KEY)).isNull();
    }

    @Test
    void savingDocumentsKeyLeavesVideoSettingsUntouched() {
        VideoServiceTestSettings.configure(settings, actor, fake.baseUrl());
        Map<String, String> before = stored(SettingKeys.VIDEO_SERVICE);

        connector.save(actor, KEY, null);

        assertThat(stored(SettingKeys.VIDEO_SERVICE)).isEqualTo(before);
        assertThat(fake.webhookUrl()).isEqualTo(props.webhookUrl());
    }

    @Test
    void documentsOnlyInstallWorks() {
        connector.save(actor, KEY, null);

        assertThat(stored(SettingKeys.DOCUMENTS_API_KEY)).isEqualTo(KEY);
        assertThat(stored(SettingKeys.DOCUMENTS_PROJECT_ID)).isEqualTo(FakeVideoService.PROJECT_ID);
        assertThat(stored(SettingKeys.DOCUMENTS_WEBHOOK_SECRET)).isEqualTo(FakeVideoService.WEBHOOK_SECRET);
        assertThat(stored(SettingKeys.DOCUMENTS_SECRETS_VERSION)).isEqualTo("a".repeat(64));
        assertThat(stored(SettingKeys.DOCUMENTS_REGISTERED_WEBHOOK_URL)).isEqualTo(props.webhookUrl());
        DocumentsConfig c = config.current();
        assertThat(c.isConfigured()).isTrue();
        assertThat(c.canVerifyWebhooks()).isTrue();
        assertThat(c.ocrRequested()).isTrue();
        assertThat(c.apiBaseUrl()).isEqualTo(fake.baseUrl());
    }

    @Test
    void ocrAloneIsStoredWithoutCallingTheService() {
        connector.save(actor, KEY, null);
        int calls = fake.requests().size();

        connector.save(actor, null, "off");

        assertThat(config.current().ocrRequested()).isFalse();
        assertThat(config.current().apiKey()).isEqualTo(KEY);
        assertThat(fake.requests()).hasSize(calls);
    }

    @Test
    void savingWithoutAnyKeyIsRejected() {
        assertRejected(() -> connector.save(actor, "  ", null), "error.media.documents-key-required");
    }

    @Test
    void rejectedWebhookUrlConnectsWithoutIt() {
        fake.rejectWebhookUrl();

        connector.save(actor, KEY, null);

        assertThat(config.current().isConfigured()).isTrue();
        assertThat(stored(SettingKeys.DOCUMENTS_REGISTERED_WEBHOOK_URL)).isNotEqualTo(props.webhookUrl());
    }

    @Test
    void refreshPicksRotatedSecret() {
        VideoServiceTestSettings.configure(settings, actor, fake.baseUrl());
        connector.save(actor, KEY, null);
        Map<String, String> videoBefore = stored(SettingKeys.VIDEO_SERVICE);
        String rotated = "whsec_rotated_BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB";
        fake.rotateWebhookSecret(rotated);

        connector.refresh();

        assertThat(stored(SettingKeys.DOCUMENTS_WEBHOOK_SECRET)).isEqualTo(rotated);
        assertThat(stored(SettingKeys.DOCUMENTS_SECRETS_VERSION)).isEqualTo("c".repeat(64));
        assertThat(stored(SettingKeys.VIDEO_SERVICE)).isEqualTo(videoBefore);
    }

    @Test
    void crossDisconnects() {
        VideoServiceTestSettings.configure(settings, actor, fake.baseUrl());
        connector.save(actor, KEY, null);
        Map<String, String> videoBefore = stored(SettingKeys.VIDEO_SERVICE);

        connector.disconnect(actor);

        assertThat(config.current().isConfigured()).isFalse();
        assertThat(stored(SettingKeys.DOCUMENTS_WEBHOOK_SECRET)).isNull();
        assertThat(stored(SettingKeys.VIDEO_SERVICE)).isEqualTo(videoBefore);

        connector.save(actor, KEY, null);
        video.disconnect(actor, () -> false);

        assertThat(config.current().isConfigured()).isTrue();
        assertThat(videoConfig.current().apiKey()).isEmpty();
    }

    @Test
    void toStringMasksSecrets() {
        connector.save(actor, KEY, null);

        assertThat(config.current().toString()).contains(FakeVideoService.PROJECT_ID)
                .doesNotContain(KEY).doesNotContain(FakeVideoService.WEBHOOK_SECRET);
    }
}
