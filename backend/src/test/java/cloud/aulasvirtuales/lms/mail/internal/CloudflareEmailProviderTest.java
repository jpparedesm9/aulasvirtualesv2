package cloud.aulasvirtuales.lms.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.support.FakeCloudflare;
import cloud.aulasvirtuales.lms.support.FakeCloudflare.Scripted;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class CloudflareEmailProviderTest {

    private final FakeCloudflare fake = FakeCloudflare.get();
    private final CloudflareEmailProvider provider = providerAt(fake.baseUrl());

    private static CloudflareEmailProvider providerAt(String baseUrl) {
        MailProperties props = new MailProperties(true,
                new MailProperties.Brevo("https://api.brevo.com/v3", Duration.ofSeconds(5), Duration.ofSeconds(10)),
                new MailProperties.Cloudflare(baseUrl, Duration.ofSeconds(2), Duration.ofSeconds(5)),
                new MailProperties.Send(2, 10, Duration.ofSeconds(1), 1, Duration.ZERO, Duration.ZERO));
        return new CloudflareEmailProvider(props, JsonMapper.builder().build());
    }

    private static MailConfig config(String token, String fromName, String replyTo) {
        return new MailConfig("cloudflare", "noreply@aulasvirtuales.cloud", fromName, replyTo, null, FakeCloudflare.ACCOUNT_ID, token);
    }

    private static MailConfig config() { return config(FakeCloudflare.API_TOKEN, "Aulas Virtuales", "soporte@aulasvirtuales.cloud"); }

    private static EmailMessage message() { return new EmailMessage("alumno@aulas.test", "Hola", "Cuerpo del correo"); }

    @BeforeEach
    void reset() { fake.reset(); }

    @Test
    void idEsCloudflare() { assertThat(provider.id()).isEqualTo("cloudflare"); }

    @Test
    void enviaRemitenteConNombreDestinatarioAsuntoTextoYReplyTo() {
        provider.send(config(), message());

        assertThat(fake.sent()).containsExactly(new FakeCloudflare.Sent("noreply@aulasvirtuales.cloud", "Aulas Virtuales",
                "alumno@aulas.test", "Hola", "Cuerpo del correo", "soporte@aulasvirtuales.cloud", null));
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
    void sinNombreElRemitenteVaComoTextoYSinReplyTo() {
        provider.send(config(FakeCloudflare.API_TOKEN, "", ""), message());

        assertThat(fake.sent()).singleElement().satisfies(s -> {
            assertThat(s.from()).isEqualTo("noreply@aulasvirtuales.cloud");
            assertThat(s.fromName()).isNull();
            assertThat(s.replyTo()).isNull();
        });
    }

    @Test
    void tokenEquivocadoEsPermanenteYElMensajeNoLoFiltra() {
        String wrong = "cf-equivocado-999999999999";
        assertThatThrownBy(() -> provider.send(config(wrong, "", ""), message()))
                .isInstanceOfSatisfying(MailException.class, e -> {
                    assertThat(e.status()).isEqualTo(401);
                    assertThat(e.retryable()).isFalse();
                    assertThat(e.getMessage()).contains("token").doesNotContain(wrong);
                });
    }

    @Test
    void limiteDeTasaEsReintentableYTraeRetryAfter() {
        fake.script(new Scripted(429, 10004, "7"));

        assertThatThrownBy(() -> provider.send(config(), message()))
                .isInstanceOfSatisfying(MailException.class, e -> {
                    assertThat(e.status()).isEqualTo(429);
                    assertThat(e.retryable()).isTrue();
                    assertThat(e.retryAfter()).isEqualTo(Duration.ofSeconds(7));
                    assertThat(e.getMessage()).contains("429");
                });
    }

    @Test
    void permisoFaltanteSeExplicaPorSuCodigo() {
        fake.script(new Scripted(403, 10102, null));

        assertThatThrownBy(() -> provider.send(config(), message()))
                .isInstanceOfSatisfying(MailException.class, e -> {
                    assertThat(e.status()).isEqualTo(403);
                    assertThat(e.retryable()).isFalse();
                    assertThat(e.getMessage()).contains("Email Sending: Edit");
                });
    }

    @Test
    void reboteDefinitivoDelDestinatarioEsUnFallo() {
        fake.bounceAll();

        assertThatThrownBy(() -> provider.send(config(), message()))
                .isInstanceOfSatisfying(MailException.class, e -> {
                    assertThat(e.retryable()).isFalse();
                    assertThat(e.getMessage()).contains("rebotó");
                });
    }

    @Test
    void verifyAceptaTokenDeCuentaSinEnviarNada() {
        assertThat(provider.verify(config())).contains("token de cuenta");
        assertThat(fake.sendAttempts()).isZero();
    }

    @Test
    void verifyAceptaTambienTokenDeUsuario() {
        assertThat(provider.verify(config(FakeCloudflare.USER_TOKEN, "", ""))).contains("token de usuario");
    }

    @Test
    void verifyConTokenInvalidoFallaConElErrorDeLaCuenta() {
        assertThatThrownBy(() -> provider.verify(config("cf-nada-que-ver-000000000", "", "")))
                .isInstanceOfSatisfying(MailException.class, e -> assertThat(e.status()).isEqualTo(401));
    }

    @Test
    void idDeCuentaMalFormadoNoLlegaALaUrl() {
        MailConfig bad = new MailConfig("cloudflare", "noreply@aulasvirtuales.cloud", "", "", null, "../user", FakeCloudflare.API_TOKEN);

        assertThatThrownBy(() -> provider.send(bad, message()))
                .isInstanceOfSatisfying(MailException.class, e -> assertThat(e.getMessage()).contains("id de cuenta"));
        assertThat(fake.sendAttempts()).isZero();
    }

    @Test
    void sinRespuestaDelHostEsStatusCeroNoReintentable() {
        CloudflareEmailProvider unreachable = providerAt("http://127.0.0.1:1/client/v4");

        assertThatThrownBy(() -> unreachable.send(config(), message()))
                .isInstanceOfSatisfying(MailException.class, e -> {
                    assertThat(e.status()).isZero();
                    assertThat(e.transientFailure()).isTrue();
                    assertThat(e.retryable()).isFalse();
                });
    }

    @Test
    void describeRecortaElMotivo() {
        assertThat(CloudflareEmailProvider.describe(400, 10001, "x".repeat(500))).endsWith("…").hasSizeLessThan(260);
    }
}
