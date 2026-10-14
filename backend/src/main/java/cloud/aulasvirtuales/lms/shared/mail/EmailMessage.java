package cloud.aulasvirtuales.lms.shared.mail;

/**
 * Un correo saliente. {@code body} es la versión en texto plano (siempre presente: la leen los clientes sin HTML y el
 * proveedor log); {@code html}, si no es nulo, es la versión con formato que se envía junto a ella (multipart/alternative).
 */
public record EmailMessage(String to, String subject, String body, String html) {

    public EmailMessage(String to, String subject, String body) {
        this(to, subject, body, null);
    }
}
