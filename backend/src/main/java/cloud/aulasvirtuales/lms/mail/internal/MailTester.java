package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/** «Probar conexión» y «Enviar correo de prueba» del portal, con la configuración propuesta y sin guardar nada. */
@Component
public class MailTester {

    public record TestResult(boolean ok, String step, String message, long elapsedMs) { }

    private final RoutingEmailSender router;

    public MailTester(RoutingEmailSender router) {
        this.router = router;
    }

    /** Comprueba credenciales y, si {@code sendTo} no está vacío, envía además un correo de prueba a esa dirección. */
    public TestResult test(MailConfig c, String sendTo) {
        long t0 = System.nanoTime();
        EmailProvider p;
        try {
            p = router.provider(c);
        } catch (MailException e) {
            return new TestResult(false, "config", e.getMessage(), 0);
        }
        String verified;
        try {
            verified = p.verify(c);
        } catch (MailException e) {
            return new TestResult(false, "verify", e.getMessage(), ms(t0));
        }
        if (sendTo == null || sendTo.isBlank()) return new TestResult(true, "done", verified, ms(t0));
        try {
            p.send(c, new EmailMessage(sendTo.trim(), "Prueba de correo — Aulas Virtuales",
                    "Este es un correo de prueba enviado desde el portal de la plataforma.\n\n"
                            + "Si lo recibes, el proveedor «" + c.effectiveProvider() + "» está bien configurado.\n"));
        } catch (MailException e) {
            return new TestResult(false, "send", e.getMessage(), ms(t0));
        }
        String sent = MailConfig.LOG.equals(c.effectiveProvider()) ? "registrado en el log (no se envía)" : "enviado a " + sendTo.trim();
        return new TestResult(true, "done", verified + "; correo de prueba " + sent, ms(t0));
    }

    private static long ms(long t0) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0); }
}
