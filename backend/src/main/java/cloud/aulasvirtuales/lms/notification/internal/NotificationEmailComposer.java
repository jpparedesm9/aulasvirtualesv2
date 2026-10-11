package cloud.aulasvirtuales.lms.notification.internal;

import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Compone el correo (texto plano) de un aviso en el idioma del destinatario: asunto y cuerpo salen de las
 * claves {@code notification.<código>.email.*}, seguidos del enlace absoluto (si lo hay) y del pie con el
 * enlace a las preferencias. Los parámetros se pasan como argumentos de la plantilla, nunca dentro de ella.
 */
@Component
class NotificationEmailComposer {

    private static final String PREFERENCES_PATH = "/profile/notifications";

    private final Messages messages;

    NotificationEmailComposer(Messages messages) {
        this.messages = messages;
    }

    record Composed(String subject, String body) {
    }

    Composed compose(NotificationType type, List<String> params, String link, UserAccount recipient, TenantInfo tenant) {
        Locale locale = Locale.forLanguageTag(recipient.locale());
        String prefix = "notification." + type.code() + ".email.";
        String origin = "https://" + tenant.primaryHostname();

        StringBuilder body = new StringBuilder(messages.get(locale, prefix + "body", params.toArray()));
        if (link != null) {
            body.append("\n\n").append(origin).append(link);
        }
        body.append("\n\n").append(messages.get(locale, "notification.email.footer", origin + PREFERENCES_PATH));
        // El asunto es una cabecera: sin caracteres de control (CR/LF) para impedir inyección de cabeceras.
        String subject = messages.get(locale, prefix + "subject", params.toArray()).replaceAll("\\p{Cntrl}+", " ").strip();
        return new Composed(subject, body.toString());
    }
}
