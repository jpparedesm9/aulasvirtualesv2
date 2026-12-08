package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StorageConfigProviderTest {

    static final StorageProperties ENV = new StorageProperties("", "us-east-1", "aulas", "", "", true, "", 10_485_760L, true);

    @Test
    void databaseValuesOverrideEnvironmentKeyByKey() {
        StorageProperties p = StorageConfigProvider.merge(ENV, Map.of(
                SettingKeys.STORAGE_ENDPOINT, "https://acct.r2.cloudflarestorage.com", SettingKeys.STORAGE_REGION, "auto",
                SettingKeys.STORAGE_ACCESS_KEY, "AKIA1234567890", SettingKeys.STORAGE_SECRET_KEY, "secret-value-123"));
        assertThat(p.endpoint()).isEqualTo("https://acct.r2.cloudflarestorage.com");
        assertThat(p.region()).isEqualTo("auto");
        assertThat(p.bucket()).isEqualTo("aulas");               // no value in the DB: the environment's
        assertThat(p.pathStyle()).isTrue();
        assertThat(p.maxUploadBytes()).isEqualTo(10_485_760L);
        assertThat(p.isConfigured()).isTrue();
    }

    @Test
    void portalValuesOverrideEnvForPathStyleAndConditionalPut() {
        StorageProperties env = new StorageProperties("https://e", "auto", "b", "ak", "sk", true, "", 1, true);
        StorageProperties p = StorageConfigProvider.merge(env, Map.of(SettingKeys.STORAGE_PATH_STYLE, "off", SettingKeys.STORAGE_CONDITIONAL_PUT, "off"));
        assertThat(p.pathStyle()).isFalse();
        assertThat(p.conditionalPut()).isFalse();
    }

    @Test
    void withoutPortalValuesTheEnvWins() {
        StorageProperties env = new StorageProperties("https://e", "auto", "b", "ak", "sk", true, "", 1, true);
        StorageProperties p = StorageConfigProvider.merge(env, Map.of());
        assertThat(p.pathStyle()).isTrue();
        assertThat(p.conditionalPut()).isTrue();

        StorageProperties off = new StorageProperties("https://e", "auto", "b", "ak", "sk", false, "", 1, false);
        StorageProperties q = StorageConfigProvider.merge(off, Map.of());
        assertThat(q.pathStyle()).isFalse();
        assertThat(q.conditionalPut()).isFalse();
    }

    @Test
    void portalCanTurnPathStyleAndConditionalPutOnOverAnEnvThatHasThemOff() {
        StorageProperties env = new StorageProperties("https://e", "auto", "b", "ak", "sk", false, "", 1, false);
        StorageProperties p = StorageConfigProvider.merge(env, Map.of(SettingKeys.STORAGE_PATH_STYLE, "on", SettingKeys.STORAGE_CONDITIONAL_PUT, "on"));
        assertThat(p.pathStyle()).isTrue();
        assertThat(p.conditionalPut()).isTrue();
    }

    @Test
    void nothingConfiguredMeansNotConfigured() {
        StorageProperties p = StorageConfigProvider.merge(ENV, Map.of());
        assertThat(p.isConfigured()).isFalse();
        assertThat(p.publicBaseUrl()).isEmpty();               // never null
    }

    @Test
    void toStringMasksCredentials() {
        StorageProperties p = new StorageProperties("https://e", "auto", "b", "AKIA1234567890", "secret-value-123", true, "", 1L, true);
        assertThat(p.toString()).doesNotContain("AKIA1234567890").doesNotContain("secret-value-123");
    }

    @Test
    void settingsFailureFallsBackToTheEnvironmentConfiguration() {
        cloud.aulasvirtuales.lms.settings.PlatformSettings failing = org.mockito.Mockito.mock(cloud.aulasvirtuales.lms.settings.PlatformSettings.class);
        org.mockito.Mockito.when(failing.snapshot()).thenThrow(new IllegalStateException("boom"));
        StorageConfigProvider provider = new StorageConfigProvider(ENV, failing);

        assertThat(provider.current().bucket()).isEqualTo("aulas");
        assertThat(provider.current().isConfigured()).isFalse();
    }
}
