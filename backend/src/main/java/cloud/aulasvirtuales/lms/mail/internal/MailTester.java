package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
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

    private final RoutingEmailSender router;

    public MailTester(RoutingEmailSender router) {
        this.router = router;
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
            provider.send(c, new EmailMessage(to, "Prueba de correo de Aulas Virtuales",
                    "Este es un correo de prueba enviado desde el portal de Aulas Virtuales. Si lo lees, el envío funciona."));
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
