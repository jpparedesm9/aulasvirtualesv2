package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;

/** Un medio de entrega de correo (log, Brevo...). Cada envío recibe la configuración vigente: no guarda estado. */
public interface EmailProvider {

    /** Valor de {@code mail.provider} que selecciona este proveedor. */
    String id();

    /** Entrega el mensaje, de forma síncrona. */
    void send(MailConfig config, EmailMessage message) throws MailException;

    /** Comprueba que la configuración permite hablar con el proveedor y devuelve un texto para el administrador. */
    String verify(MailConfig config) throws MailException;
}
