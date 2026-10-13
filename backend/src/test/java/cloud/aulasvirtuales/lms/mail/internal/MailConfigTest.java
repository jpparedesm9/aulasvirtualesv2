package cloud.aulasvirtuales.lms.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class MailConfigTest {

    private static final String KEY = "xkeysib-clave-secreta-1234567890";

    @Test
    void emptyConfigUsesTheLogProviderAndIsNotConfigured() {
        MailConfig c = new MailConfig(null, null, null, null, null, null, null);

        assertThat(c.effectiveProvider()).isEqualTo("log");
        assertThat(c.isConfigured()).isFalse();
        assertThat(c.missing()).isEmpty();
    }

    @Test
    void brevoWithoutAnythingReportsWhatIsMissingInOrder() {
        MailConfig c = new MailConfig("brevo", "", "", "", "", null, null);

        assertThat(c.effectiveProvider()).isEqualTo("brevo");
        assertThat(c.missing()).isEqualTo(List.of("mail.from_address", "mail.brevo.api_key"));
        assertThat(c.isConfigured()).isFalse();
    }

    @Test
    void completeBrevoIsConfigured() {
        MailConfig c = new MailConfig("brevo", "no-reply@aulasvirtuales.cloud", "", "", KEY, null, null);

        assertThat(c.missing()).isEmpty();
        assertThat(c.isConfigured()).isTrue();
    }

    @Test
    void proposedValuesOverrideOnlyWhenNotBlank() {
        MailConfig stored = new MailConfig("brevo", "no-reply@aulasvirtuales.cloud", "Aulas", "ayuda@aulasvirtuales.cloud", KEY, null, null);

        MailConfig merged = stored.withProposed("", null, "x", " ", null, null, null);

        assertThat(merged.provider()).isEqualTo("brevo");
        assertThat(merged.fromAddress()).isEqualTo("no-reply@aulasvirtuales.cloud");
        assertThat(merged.fromName()).isEqualTo("x");
        assertThat(merged.replyTo()).isEqualTo("ayuda@aulasvirtuales.cloud");
        assertThat(merged.brevoApiKey()).isEqualTo(KEY);
    }

    @Test
    void toStringNeverIncludesTheApiKey() {
        MailConfig c = new MailConfig("brevo", "no-reply@aulasvirtuales.cloud", "Aulas", "", KEY, null, null);

        assertThat(c.toString()).doesNotContain(KEY).contains("no-reply@aulasvirtuales.cloud");
    }

    @Test
    void withoutAStoredProviderCloudflareIsTheDefaultOnceItIsComplete() {
        MailConfig c = new MailConfig(null, "noreply@aulasvirtuales.cloud", "", "", null, "9f2195939eccc3a8be1a44f6f3427f83", "cf-token-1234567890abcd");

        assertThat(c.effectiveProvider()).isEqualTo("cloudflare");
        assertThat(c.isConfigured()).isTrue();
    }

    @Test
    void incompleteCloudflareWithoutAStoredProviderStaysOnLog() {
        MailConfig c = new MailConfig(null, null, null, null, null, null, "cf-token-1234567890abcd");

        assertThat(c.effectiveProvider()).isEqualTo("log");
        assertThat(c.missing()).isEmpty();
    }

    @Test
    void cloudflareChosenWithoutAnythingReportsWhatIsMissingInOrder() {
        MailConfig c = new MailConfig("cloudflare", null, null, null, null, null, null);

        assertThat(c.missing()).isEqualTo(List.of("mail.from_address", "mail.cloudflare.account_id", "mail.cloudflare.api_token"));
    }

    @Test
    void toStringNeverIncludesTheCloudflareToken() {
        MailConfig c = new MailConfig("cloudflare", "noreply@aulasvirtuales.cloud", "", "", null, "9f2195939eccc3a8be1a44f6f3427f83", "cf-token-SECRETO-123456");

        assertThat(c.toString()).doesNotContain("cf-token-SECRETO-123456");
    }
}
