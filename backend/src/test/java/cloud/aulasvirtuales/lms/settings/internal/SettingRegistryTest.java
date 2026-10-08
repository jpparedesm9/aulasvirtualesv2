package cloud.aulasvirtuales.lms.settings.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import org.junit.jupiter.api.Test;

class SettingRegistryTest {

    private static String err(String key, String value) {
        return SettingRegistry.require(key).validator().apply(value);
    }

    @Test
    void secretsAreMarkedAsSuch() {
        assertThat(SettingRegistry.require(SettingKeys.STORAGE_ACCESS_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.STORAGE_SECRET_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.STORAGE_BUCKET).secret()).isFalse();
    }

    @Test
    void endpointMustBeHttpsOrLoopbackHttp() {
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "https://abc123.r2.cloudflarestorage.com")).isNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "http://localhost:9000")).isNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "http://evil.example")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "https://x.example/path")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "not a url")).isNotNull();
    }

    @Test
    void endpointRejectsUserInfoAndTreatsLoopbackCaseInsensitively() {
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "https://user:pw@abc.r2.cloudflarestorage.com")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "http://LOCALHOST:9000")).isNull();
    }

    @Test
    void bucketAndRegionFollowS3Rules() {
        assertThat(err(SettingKeys.STORAGE_BUCKET, "aulas-prod")).isNull();
        assertThat(err(SettingKeys.STORAGE_BUCKET, "Aulas_Prod")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_BUCKET, "ab")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_REGION, "auto")).isNull();
        assertThat(err(SettingKeys.STORAGE_REGION, "US East")).isNotNull();
    }

    @Test
    void credentialsRejectWhitespaceAndShortValues() {
        assertThat(err(SettingKeys.STORAGE_ACCESS_KEY, "AKIA1234567890")).isNull();
        assertThat(err(SettingKeys.STORAGE_ACCESS_KEY, "short")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_SECRET_KEY, "has space inside value")).isNotNull();
    }

    @Test
    void publicBaseUrlMustBeHttps() {
        assertThat(err(SettingKeys.STORAGE_PUBLIC_BASE_URL, "https://s3.aulasvirtuales.cloud/aulas")).isNull();
        assertThat(err(SettingKeys.STORAGE_PUBLIC_BASE_URL, "http://s3.aulasvirtuales.cloud")).isNotNull();
    }

    @Test
    void materialDefaultsArePositiveByteCounts() {
        for (String key : SettingKeys.MATERIAL_DEFAULTS) {
            assertThat(SettingRegistry.require(key).secret()).isFalse();
            assertThat(err(key, "209715200")).isNull();
            assertThat(err(key, " 5368709120 ")).isNull();
            assertThat(err(key, "0")).isNotNull();
            assertThat(err(key, "-1")).isNotNull();
            assertThat(err(key, "1.5")).isNotNull();
            assertThat(err(key, "mucho")).isNotNull();
            assertThat(err(key, "9999999999999999999")).isNotNull();
        }
        assertThat(SettingRegistry.require(SettingKeys.STORAGE_BUCKET).secret()).isFalse();
    }

    @Test
    void unknownKeysAreRejected() {
        assertThatThrownBy(() -> SettingRegistry.require("nope.nothing")).isInstanceOf(DomainException.class);
    }
}
