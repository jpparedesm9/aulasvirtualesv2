package cloud.aulasvirtuales.lms.shared.mail;

import java.util.UUID;

public interface EmailSender {

    /** Correo transaccional (restablecer contraseña, alta de tenant…): carril propio que el correo masivo no puede ocupar. */
    void send(EmailMessage message);

    /**
     * Correo masivo de un tenant (avisos): se reparte por turnos entre tenants y, si falta sitio, se descarta sin tocar el
     * carril transaccional y lanza {@link MailRejectedException} para que el llamador sepa que no saldrá. Por defecto equivale a
     * {@link #send}.
     */
    default void sendBulk(UUID tenantId, EmailMessage message) { send(message); }
}
