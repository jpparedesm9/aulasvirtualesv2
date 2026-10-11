package cloud.aulasvirtuales.lms.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.support.FakeBrevo;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class BrevoEmailProviderTest {

    private final BrevoEmailProvider brevo = new BrevoEmailProvider(
            new MailProperties(false, new MailProperties.Brevo(FakeBrevo.get().baseUrl(), Duration.ofSeconds(2), Duration.ofSeconds(5))),
            JsonMapper.builder().build());

    private static MailConfig config(String key) {
        return new MailConfig("brevo", "no-reply@aulasvirtuales.cloud", "Aulas Virtuales", "soporte@aulasvirtuales.cloud", key);
    }

    @BeforeEach
    void reset() { FakeBrevo.get().reset(); }

    @Test
    void sendsSenderRecipientSubjectTextAndReplyTo() {
        brevo.send(config(FakeBrevo.API_KEY), new EmailMessage("ana@example.test", "Hola", "Cuerpo"));

        assertThat(FakeBrevo.get().sent()).singleElement().isEqualTo(new FakeBrevo.Sent("no-reply@aulasvirtuales.cloud", "Aulas Virtuales",
                "ana@example.test", "Hola", "Cuerpo", "soporte@aulasvirtuales.cloud"));
    }

    @Test
    void omitsOptionalNameAndReplyTo() {
        brevo.send(new MailConfig("brevo", "no-reply@aulasvirtuales.cloud", null, null, FakeBrevo.API_KEY),
                new EmailMessage("ana@example.test", "Hola", "Cuerpo"));

        assertThat(FakeBrevo.get().sent()).singleElement().satisfies(s -> {
            assertThat(s.fromName()).isNull();
            assertThat(s.replyTo()).isNull();
        });
    }

    @Test
    void verifyReadsTheAccountWithoutSending() {
        assertThat(brevo.verify(config(FakeBrevo.API_KEY))).contains("Aulas Test");
        assertThat(FakeBrevo.get().sent()).isEmpty();
    }

    @Test
    void wrongKeyIsA401ThatMentionsKeyOrIpAndNeverTheKey() {
        assertThatThrownBy(() -> brevo.verify(config("xkeysib-equivocada-1234567")))
                .isInstanceOfSatisfying(MailException.class, e -> {
                    assertThat(e.status()).isEqualTo(401);
                    assertThat(e.transientFailure()).isFalse();
                    assertThat(e.getMessage()).contains("clave API").contains("IP").doesNotContain("xkeysib-equivocada");
                });
    }

    @Test
    void serverErrorsAndRateLimitsAreTransient() {
        FakeBrevo.get().failWith(503);
        assertThatThrownBy(() -> brevo.send(config(FakeBrevo.API_KEY), new EmailMessage("a@b.test", "s", "b")))
                .isInstanceOfSatisfying(MailException.class, e -> assertThat(e.transientFailure()).isTrue());
        FakeBrevo.get().failWith(429);
        assertThatThrownBy(() -> brevo.send(config(FakeBrevo.API_KEY), new EmailMessage("a@b.test", "s", "b")))
                .isInstanceOfSatisfying(MailException.class, e -> assertThat(e.getMessage()).contains("429"));
    }

    @Test
    void unreachableHostIsATransientFailureWithoutResponse() {
        BrevoEmailProvider down = new BrevoEmailProvider(
                new MailProperties(false, new MailProperties.Brevo("http://127.0.0.1:1/v3", Duration.ofSeconds(1), Duration.ofSeconds(2))),
                JsonMapper.builder().build());
        assertThatThrownBy(() -> down.verify(config(FakeBrevo.API_KEY)))
                .isInstanceOfSatisfying(MailException.class, e -> assertThat(e.status()).isZero());
    }

    @Test
    void describeIncludesBrevosReasonTruncated() {
        assertThat(BrevoEmailProvider.describe(400, "sender is not valid")).isEqualTo("Brevo rechazó el mensaje (HTTP 400): sender is not valid");
        assertThat(BrevoEmailProvider.describe(400, "x".repeat(500))).hasSizeLessThan(260).endsWith("…");
    }
}
