package cloud.aulasvirtuales.lms.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import cloud.aulasvirtuales.lms.mail.internal.MailTester.TestResult;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

class MailTesterTest {

    private static final MailConfig BREVO = new MailConfig("brevo", "no-reply@aulas.test", null, null, "xkeysib-SECRET", null, null);

    /** Proveedor falso: {@code verifyError}, si no es nulo, hace fallar la verificación; anota los envíos. */
    private static class FakeProvider implements EmailProvider {
        final String id;
        final MailException verifyError;
        final List<EmailMessage> sent = new ArrayList<>();
        int verifications;

        FakeProvider(String id, MailException verifyError) {
            this.id = id;
            this.verifyError = verifyError;
        }

        @Override public String id() { return id; }

        @Override
        public void send(MailConfig config, EmailMessage message) { sent.add(message); }

        @Override
        public String verify(MailConfig config) {
            verifications++;
            if (verifyError != null) throw verifyError;
            return "Clave válida";
        }
    }

    private static MailTester testerOf(EmailProvider... providers) {
        // el probador usa solo provider(MailConfig): ni los ajustes ni el despachador intervienen
        ResourceBundleMessageSource ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        ms.setFallbackToSystemLocale(false);
        return new MailTester(new RoutingEmailSender(mock(MailConfigProvider.class), List.of(providers), mock(MailDispatcher.class)),
                new Messages(ms));
    }

    @Test
    void anIncompleteConfigurationStopsAtTheConfigStep() {
        FakeProvider brevo = new FakeProvider("brevo", null);

        TestResult r = testerOf(brevo).test(new MailConfig("brevo", "", null, null, "", null, null), "ana@example.test");

        assertThat(r.ok()).isFalse();
        assertThat(r.step()).isEqualTo("config");
        assertThat(r.message()).contains("mail.from_address").contains("mail.brevo.api_key");
        assertThat(brevo.verifications).isZero();
        assertThat(brevo.sent).isEmpty();
    }

    @Test
    void aRejectedKeyStopsAtTheVerifyStepWithTheProviderReason() {
        FakeProvider brevo = new FakeProvider("brevo", new MailException(401, "Clave rechazada o IP no autorizada"));

        TestResult r = testerOf(brevo).test(BREVO, "ana@example.test");

        assertThat(r.ok()).isFalse();
        assertThat(r.step()).isEqualTo("verify");
        assertThat(r.message()).contains("Clave rechazada").doesNotContain("xkeysib-SECRET");
        assertThat(brevo.sent).isEmpty();
    }

    @Test
    void withoutARecipientItOnlyVerifies() {
        FakeProvider brevo = new FakeProvider("brevo", null);

        for (String blank : new String[] {null, "", "  "}) {
            TestResult r = testerOf(brevo).test(BREVO, blank);

            assertThat(r.ok()).isTrue();
            assertThat(r.step()).isEqualTo("done");
            assertThat(r.message()).contains("Clave válida");
        }
        assertThat(brevo.sent).isEmpty();
    }

    @Test
    void withARecipientItAlsoSendsAndSaysSo() {
        FakeProvider brevo = new FakeProvider("brevo", null);

        TestResult r = testerOf(brevo).test(BREVO, "ana@example.test");

        assertThat(r.ok()).isTrue();
        assertThat(r.step()).isEqualTo("done");
        assertThat(r.message()).contains("enviado a ana@example.test");
        assertThat(brevo.sent).singleElement().satisfies(m -> {
            assertThat(m.to()).isEqualTo("ana@example.test");
            assertThat(m.subject()).isEqualTo("Prueba de correo de Aulas Virtuales");
            assertThat(m.body()).contains("correo de prueba");
            assertThat(m.html()).startsWith("<!DOCTYPE html>").contains("El envío de correo funciona");
        });
    }

    @Test
    void aFailedSendStopsAtTheSendStep() {
        FakeProvider brevo = new FakeProvider("brevo", null) {
            @Override public void send(MailConfig config, EmailMessage message) { throw new MailException(400, "Remitente no validado"); }
        };

        TestResult r = testerOf(brevo).test(BREVO, "ana@example.test");

        assertThat(r.ok()).isFalse();
        assertThat(r.step()).isEqualTo("send");
        assertThat(r.message()).contains("Remitente no validado");
    }

    @Test
    void withTheLogProviderTheMessageSaysItWasLogged() {
        FakeProvider log = new FakeProvider("log", null);

        TestResult r = testerOf(log).test(new MailConfig(null, null, null, null, null, null, null), "ana@example.test");

        assertThat(r.ok()).isTrue();
        assertThat(r.message()).contains("registrado en el log");
        assertThat(log.sent).hasSize(1);
    }

    @Test
    void anUnknownProviderStopsAtTheConfigStep() {
        TestResult r = testerOf(new FakeProvider("log", null)).test(new MailConfig("ses", "a@b.co", null, null, null, null, null), null);

        assertThat(r.ok()).isFalse();
        assertThat(r.step()).isEqualTo("config");
        assertThat(r.message()).contains("ses");
    }
}
