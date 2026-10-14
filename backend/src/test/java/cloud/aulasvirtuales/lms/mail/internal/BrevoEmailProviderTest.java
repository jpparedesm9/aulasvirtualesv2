package cloud.aulasvirtuales.lms.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.support.FakeBrevo;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class BrevoEmailProviderTest {

    private final FakeBrevo fake = FakeBrevo.get();
    private final BrevoEmailProvider provider = providerAt(fake.baseUrl());

    private static BrevoEmailProvider providerAt(String baseUrl) { return providerAt(baseUrl, Duration.ofSeconds(5)); }

    private static BrevoEmailProvider providerAt(String baseUrl, Duration requestTimeout) {
        MailProperties props = new MailProperties(true, new MailProperties.Brevo(baseUrl, Duration.ofSeconds(2), requestTimeout),
                new MailProperties.Cloudflare("https://api.cloudflare.com/client/v4", Duration.ofSeconds(5), Duration.ofSeconds(15)),
                new MailProperties.Send(2, 10, Duration.ofSeconds(1), 1, Duration.ZERO, Duration.ZERO));
        return new BrevoEmailProvider(props, JsonMapper.builder().build());
    }

    private static MailConfig config(String apiKey, String fromName, String replyTo) {
        return new MailConfig("brevo", "no-reply@aulas.test", fromName, replyTo, apiKey, null, null);
    }

    private static MailConfig config() { return config(FakeBrevo.API_KEY, "Aulas Virtuales", "soporte@aulas.test"); }

    @BeforeEach
    void reset() { fake.reset(); }

    @Test
    void idEsBrevo() { assertThat(provider.id()).isEqualTo("brevo"); }

    @Test
    void enviaRemitenteNombreDestinatarioAsuntoTextoYReplyTo() {
        provider.send(config(), new EmailMessage("alumno@aulas.test", "Hola", "Cuerpo del correo"));

        assertThat(fake.sent()).containsExactly(new FakeBrevo.Sent("no-reply@aulas.test", "Aulas Virtuales", "alumno@aulas.test",
                "Hola", "Cuerpo del correo", "soporte@aulas.test", null));
    }

    @Test
    void enviaLaVersionHtmlJuntoAlTexto() {
        provider.send(config(), new EmailMessage("alumno@aulas.test", "Hola", "Cuerpo", "<p>Cuerpo</p>"));

        assertThat(fake.sent()).singleElement().satisfies(s -> {
            assertThat(s.text()).isEqualTo("Cuerpo");
            assertThat(s.html()).isEqualTo("<p>Cuerpo</p>");
        });
    }

    @Test
    void omiteNombreYReplyToSiNoHay() {
        provider.send(config(FakeBrevo.API_KEY, "", ""), new EmailMessage("alumno@aulas.test", "Hola", "Cuerpo"));

        assertThat(fake.sent()).singleElement().satisfies(s -> {
            assertThat(s.fromName()).isNull();
            assertThat(s.replyTo()).isNull();
        });
    }

    @Test
    void verifyLeeLaCuentaSinEnviarNada() {
        assertThat(provider.verify(config())).contains("Aulas Test");
        assertThat(fake.sent()).isEmpty();
    }

    @Test
    void claveEquivocadaEsPermanenteYElMensajeNoLaFiltra() {
        String wrong = "xkeysib-equivocada-99999999";
        assertThatThrownBy(() -> provider.send(config(wrong, "", ""), new EmailMessage("a@aulas.test", "s", "b")))
                .isInstanceOfSatisfying(MailException.class, e -> {
                    assertThat(e.status()).isEqualTo(401);
                    assertThat(e.transientFailure()).isFalse();
                    assertThat(e.getMessage()).contains("clave API").contains("IP").doesNotContain(wrong);
                });
    }

    @Test
    void errorDelServidorYLimiteDeTasaSonTransitorios() {
        fake.failWith(503);
        assertThatThrownBy(() -> provider.send(config(), new EmailMessage("a@aulas.test", "s", "b")))
                .isInstanceOfSatisfying(MailException.class, e -> {
                    assertThat(e.status()).isEqualTo(503);
                    assertThat(e.transientFailure()).isTrue();
                });

        fake.failWith(429);
        assertThatThrownBy(() -> provider.verify(config()))
                .isInstanceOfSatisfying(MailException.class, e -> {
                    assertThat(e.transientFailure()).isTrue();
                    assertThat(e.getMessage()).contains("429");
                });
    }

    @Test
    void sinRespuestaDelHostEsStatusCeroTransitorio() {
        BrevoEmailProvider unreachable = providerAt("http://127.0.0.1:1/v3");

        assertThatThrownBy(() -> unreachable.verify(config()))
                .isInstanceOfSatisfying(MailException.class, e -> {
                    assertThat(e.status()).isZero();
                    assertThat(e.transientFailure()).isTrue();
                });
    }

    @Test
    void describeRecortaElMotivoDeBrevo() {
        String msg = BrevoEmailProvider.describe(400, "x".repeat(500));

        assertThat(msg).endsWith("…").hasSizeLessThan(260);
    }

    @Test
    void respuestaExitosaSinJsonCuentaComoEnviada() {
        for (String body : new String[] {"", "no-json"}) {
            fake.replyToSendWith(body);
            assertThatCode(() -> provider.send(config(), new EmailMessage("a@aulas.test", "s", "b"))).doesNotThrowAnyException();
        }
        assertThat(fake.sent()).hasSize(2);
    }

    @Test
    void tildesEnyeYEmojiLlegaIntactosEnUtf8() {
        String subject = "Contraseña — ¡Hola! 🎓";
        String body = "Señor Núñez: restablezca su clave aquí 🔑\nGracias.";

        provider.send(config(), new EmailMessage("alumno@aulas.test", subject, body));

        assertThat(fake.sent()).singleElement().satisfies(s -> {
            assertThat(s.subject()).isEqualTo(subject);
            assertThat(s.text()).isEqualTo(body);
        });
    }

    @Test
    void unaRespuestaLentaAgotaElTiempoComoFalloTransitorioSinEstado() {
        BrevoEmailProvider slow = providerAt(fake.baseUrl(), Duration.ofMillis(200));
        fake.delayNextResponses(Duration.ofSeconds(2));

        assertThatThrownBy(() -> slow.send(config(), new EmailMessage("a@aulas.test", "s", "b")))
                .isInstanceOfSatisfying(MailException.class, e -> {
                    assertThat(e.status()).isZero();
                    assertThat(e.transientFailure()).isTrue();
                    assertThat(e.getMessage()).contains("Tiempo de espera agotado").doesNotContain(FakeBrevo.API_KEY);
                });
    }
}
