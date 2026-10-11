package cloud.aulasvirtuales.lms.mail.internal;

import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;

/**
 * Un proveedor de correo saliente. Añadir otro (SES, SMTP…) es implementar esta interfaz como {@code @Component} con un
 * {@link #id()} nuevo, añadir sus credenciales a los ajustes y al validador de {@code mail.provider}; el resto no cambia.
 */
public interface EmailProvider {

    /** Valor de {@code mail.provider} que lo selecciona. */
    String id();

    /** Envía un mensaje. Lanza {@link MailException} si el proveedor lo rechaza o no responde. */
    void send(MailConfig config, EmailMessage message);

    /** Comprueba las credenciales sin enviar nada y devuelve una descripción breve (p. ej. la cuenta). */
    String verify(MailConfig config);
}
