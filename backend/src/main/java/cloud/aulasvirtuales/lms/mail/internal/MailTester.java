package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailLayout;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Prueba de correo desde el portal: comprueba la configuración propuesta, verifica el proveedor y, si se da un destinatario,
 * envía un correo de prueba. Es síncrona y no pasa por el {@link MailDispatcher}: el administrador espera el resultado. Sus
 * mensajes pueden incluir el motivo que da el proveedor (a diferencia del log de envíos, que solo registra el tipo de fallo).
 */
@Component
public class MailTester {

    /** @param step hasta dónde llegó: {@code config}, {@code verify}, {@code send} o {@code done} */
    public record TestResult(boolean ok, String step, String message, long elapsedMs) { }

    /** El portal superadmin está en español. */
    private static final Locale PORTAL = Locale.forLanguageTag("es");

    private final RoutingEmailSender router;
    private final Messages messages;

    public MailTester(RoutingEmailSender router, Messages messages) {
        this.router = router;
        this.messages = messages;
    }

    /** Sin {@code sendTo} (nulo o en blanco) solo verifica; con él, además envía un correo de prueba. */
    public TestResult test(MailConfig c, String sendTo) {
        long start = System.nanoTime();
        EmailProvider provider;
        try {
            provider = router.provider(c);
        } catch (MailException e) {
            return result(false, "config", e.getMessage(), start);
        }
        String verified;
        try {
            verified = provider.verify(c);
        } catch (MailException e) {
            return result(false, "verify", e.getMessage(), start);
        }
        if (sendTo == null || sendTo.isBlank()) return result(true, "done", verified, start);
        String to = sendTo.trim();
        try {
            provider.send(c, EmailLayout.of("Aulas Virtuales").lang(PORTAL.toLanguageTag())
                    .heading(messages.get(PORTAL, "mail.test.heading"))
                    .text(messages.get(PORTAL, "mail.test.body"))
                    .footer(messages.get(PORTAL, "mail.test.footer"))
                    .build(to, messages.get(PORTAL, "mail.test.subject")));
        } catch (MailException e) {
            return result(false, "send", e.getMessage(), start);
        }
        String sent = MailConfig.LOG.equals(provider.id()) ? "Correo de prueba registrado en el log" : "Correo de prueba enviado a " + to;
        return result(true, "done", verified + ". " + sent, start);
    }

    private static TestResult result(boolean ok, String step, String message, long startNanos) {
        return new TestResult(ok, step, message, (System.nanoTime() - startNanos) / 1_000_000);
    }
}
