package cloud.aulasvirtuales.lms.settings.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import org.junit.jupiter.api.Test;

class MailSettingRegistryTest {

    private static String check(String key, String value) {
        return SettingRegistry.require(key).validator().apply(value);
    }

    @Test
    void knowsEveryMailKeyAndMarksOnlyTheApiKeyAsSecret() {
        assertThat(SettingKeys.MAIL).containsExactlyInAnyOrder(SettingKeys.MAIL_PROVIDER, SettingKeys.MAIL_FROM_ADDRESS,
                SettingKeys.MAIL_FROM_NAME, SettingKeys.MAIL_REPLY_TO, SettingKeys.MAIL_BREVO_API_KEY);
        assertThat(SettingRegistry.require(SettingKeys.MAIL_BREVO_API_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.MAIL_PROVIDER).secret()).isFalse();
        assertThat(SettingRegistry.require(SettingKeys.MAIL_FROM_ADDRESS).secret()).isFalse();
        assertThat(SettingRegistry.require(SettingKeys.MAIL_FROM_NAME).secret()).isFalse();
        assertThat(SettingRegistry.require(SettingKeys.MAIL_REPLY_TO).secret()).isFalse();
    }

    @Test
    void providerAcceptsOnlyLogAndBrevo() {
        assertThat(check(SettingKeys.MAIL_PROVIDER, "log")).isNull();
        assertThat(check(SettingKeys.MAIL_PROVIDER, "brevo")).isNull();
        assertThat(check(SettingKeys.MAIL_PROVIDER, "smtp")).isNotNull();
        assertThat(check(SettingKeys.MAIL_PROVIDER, "")).isNotNull();
        assertThat(check(SettingKeys.MAIL_PROVIDER, "BREVO")).isNotNull();
    }

    @Test
    void addressesMustBeSimpleAndRejectHeaderInjection() {
        for (String key : new String[] {SettingKeys.MAIL_FROM_ADDRESS, SettingKeys.MAIL_REPLY_TO}) {
            assertThat(check(key, "no-reply@aulasvirtuales.cloud")).isNull();
            assertThat(check(key, "Aulas <a@b.co>")).isNotNull();
            assertThat(check(key, "a@b")).isNotNull();
            assertThat(check(key, "a b@c.co")).isNotNull();
            assertThat(check(key, "a@b.co\r\nBcc: x@y.co")).isNotNull();
        }
    }

    @Test
    void fromNameLimitsLengthAndRejectsControlCharacters() {
        assertThat(check(SettingKeys.MAIL_FROM_NAME, "Aulas Virtuales")).isNull();
        assertThat(check(SettingKeys.MAIL_FROM_NAME, "a".repeat(100))).isNull();
        assertThat(check(SettingKeys.MAIL_FROM_NAME, "a".repeat(101))).isNotNull();
        assertThat(check(SettingKeys.MAIL_FROM_NAME, "A\nB")).isNotNull();
    }

    @Test
    void brevoApiKeyIs16To256CharsWithoutWhitespace() {
        assertThat(check(SettingKeys.MAIL_BREVO_API_KEY, "k".repeat(16))).isNull();
        assertThat(check(SettingKeys.MAIL_BREVO_API_KEY, "k".repeat(256))).isNull();
        assertThat(check(SettingKeys.MAIL_BREVO_API_KEY, "k".repeat(15))).isNotNull();
        assertThat(check(SettingKeys.MAIL_BREVO_API_KEY, "k".repeat(257))).isNotNull();
        assertThat(check(SettingKeys.MAIL_BREVO_API_KEY, "k".repeat(10) + " " + "k".repeat(10))).isNotNull();
    }
}
