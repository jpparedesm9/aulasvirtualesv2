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

    static final StorageProperties PREVIEW_ENV = new StorageProperties("", "us-east-1", "env-bucket", "", "", true, "", 1, true);

    /** A provider whose portal holds {@code stored}; secrecy comes from {@code PlatformSettings.view}, as in production. */
    private static StorageConfigProvider withStored(Map<String, String> stored) {
        cloud.aulasvirtuales.lms.settings.PlatformSettings s = org.mockito.Mockito.mock(cloud.aulasvirtuales.lms.settings.PlatformSettings.class);
        org.mockito.Mockito.when(s.fresh()).thenReturn(new cloud.aulasvirtuales.lms.settings.PlatformSettings.Snapshot(1, stored));
        org.mockito.Mockito.when(s.snapshot()).thenReturn(new cloud.aulasvirtuales.lms.settings.PlatformSettings.Snapshot(1, stored));
        org.mockito.Mockito.when(s.view(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            java.util.Collection<String> keys = inv.getArgument(0);
            return keys.stream().map(k -> new cloud.aulasvirtuales.lms.settings.SettingView(k,
                    k.equals(SettingKeys.STORAGE_ACCESS_KEY) || k.equals(SettingKeys.STORAGE_SECRET_KEY), stored.containsKey(k), null, null)).toList();
        });
        return new StorageConfigProvider(PREVIEW_ENV, s);
    }

    private static final Map<String, String> STORED = Map.of(SettingKeys.STORAGE_ENDPOINT, "https://stored.example.com",
            SettingKeys.STORAGE_BUCKET, "stored-bucket", SettingKeys.STORAGE_ACCESS_KEY, "AKIASTORED0001",
            SettingKeys.STORAGE_SECRET_KEY, "stored-secret-123", SettingKeys.STORAGE_PATH_STYLE, "off");

    @Test
    void previewWithABlankNonSecretFallsBackToTheEnvironment() {
        StorageProperties p = withStored(STORED).preview(Map.of(SettingKeys.STORAGE_BUCKET, "  ", SettingKeys.STORAGE_ENDPOINT, ""));
        assertThat(p.bucket()).isEqualTo("env-bucket");
        assertThat(p.endpoint()).isEmpty();
    }

    @Test
    void previewWithABlankSecretKeepsTheStoredSecret() {
        StorageProperties p = withStored(STORED).preview(Map.of(SettingKeys.STORAGE_SECRET_KEY, "", SettingKeys.STORAGE_ACCESS_KEY, " "));
        assertThat(p.secretKey()).isEqualTo("stored-secret-123");
        assertThat(p.accessKey()).isEqualTo("AKIASTORED0001");
    }

    @Test
    void previewWithANonBlankValueOverrides() {
        StorageProperties p = withStored(STORED).preview(Map.of(SettingKeys.STORAGE_BUCKET, " proposed-bucket ",
                SettingKeys.STORAGE_SECRET_KEY, "proposed-secret-1"));
        assertThat(p.bucket()).isEqualTo("proposed-bucket");
        assertThat(p.secretKey()).isEqualTo("proposed-secret-1");
    }

    @Test
    void previewWithAnAbsentKeyKeepsTheStoredValue() {
        StorageProperties p = withStored(STORED).preview(Map.of(SettingKeys.STORAGE_REGION, "auto"));
        assertThat(p.endpoint()).isEqualTo("https://stored.example.com");
        assertThat(p.bucket()).isEqualTo("stored-bucket");
        assertThat(p.region()).isEqualTo("auto");
        assertThat(p.pathStyle()).isFalse();
    }

    @Test
    void previewOfPathStyle() {
        assertThat(withStored(STORED).preview(Map.of(SettingKeys.STORAGE_PATH_STYLE, "on")).pathStyle()).isTrue();
        assertThat(withStored(Map.of()).preview(Map.of(SettingKeys.STORAGE_PATH_STYLE, "off")).pathStyle()).isFalse();
        assertThat(withStored(STORED).preview(Map.of(SettingKeys.STORAGE_PATH_STYLE, "")).pathStyle()).isTrue();   // deleted: env's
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
