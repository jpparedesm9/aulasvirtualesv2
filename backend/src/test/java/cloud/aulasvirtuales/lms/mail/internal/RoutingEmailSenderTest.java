package cloud.aulasvirtuales.lms.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RoutingEmailSenderTest {

    /** Proveedor de prueba que anota lo que recibe. */
    static final class Recording implements EmailProvider {
        final String id;
        final List<EmailMessage> sent = new ArrayList<>();
        Recording(String id) { this.id = id; }
        @Override public String id() { return id; }
        @Override public void send(MailConfig config, EmailMessage message) { sent.add(message); }
        @Override public String verify(MailConfig config) { return "ok"; }
    }

    private final Map<String, String> values = new HashMap<>();
    private final Recording log = new Recording("log");
    private final Recording brevo = new Recording("brevo");
    private RoutingEmailSender router;

    private static final EmailMessage MAIL = new EmailMessage("ana@example.test", "Hola", "Cuerpo");

    @BeforeEach
    void setUp() {
        PlatformSettings settings = mock(PlatformSettings.class);
        when(settings.snapshot()).thenAnswer(i -> new PlatformSettings.Snapshot(1, Map.copyOf(values)));
        router = new RoutingEmailSender(new MailConfigProvider(settings), List.of(log, brevo));
    }

    @Test
    void withoutSettingsItOnlyLogs() {
        router.send(MAIL);
        assertThat(log.sent).containsExactly(MAIL);
        assertThat(brevo.sent).isEmpty();
    }

    @Test
    void switchingTheProviderSettingSwitchesTheProviderWithoutRestart() {
        values.put(SettingKeys.MAIL_PROVIDER, "brevo");
        values.put(SettingKeys.MAIL_FROM_ADDRESS, "no-reply@aulasvirtuales.cloud");
        values.put(SettingKeys.MAIL_BREVO_API_KEY, "xkeysib-0000000000000000");
        router.send(MAIL);
        assertThat(brevo.sent).containsExactly(MAIL);

        values.put(SettingKeys.MAIL_PROVIDER, "log");
        router.send(MAIL);
        assertThat(log.sent).containsExactly(MAIL);
    }

    @Test
    void anIncompleteRealProviderFailsInsteadOfFallingBackToTheLog() {
        values.put(SettingKeys.MAIL_PROVIDER, "brevo");
        assertThatThrownBy(() -> router.send(MAIL)).isInstanceOf(MailException.class)
                .hasMessageContaining("mail.from_address").hasMessageContaining("mail.brevo.api_key");
        assertThat(log.sent).isEmpty();
    }

    @Test
    void unknownProviderFails() {
        values.put(SettingKeys.MAIL_PROVIDER, "ses");
        assertThatThrownBy(() -> router.send(MAIL)).isInstanceOf(MailException.class).hasMessageContaining("ses");
    }
}
