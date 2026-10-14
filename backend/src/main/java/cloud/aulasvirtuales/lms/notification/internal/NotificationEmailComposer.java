package cloud.aulasvirtuales.lms.notification.internal;

import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailLayout;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Compone el correo de un aviso en el idioma del destinatario, con la plantilla común ({@link EmailLayout}): título del
 * aviso, cuerpo de las claves {@code notification.<código>.email.*}, botón al enlace absoluto (si lo hay) y pie con el enlace
 * a las preferencias. Sale en HTML y en texto plano. Los parámetros se pasan como argumentos de la plantilla, nunca dentro de
 * ella, y se escapan en el HTML.
 */
@Component
class NotificationEmailComposer {

    private static final String PREFERENCES_PATH = "/profile/notifications";

    private final Messages messages;

    NotificationEmailComposer(Messages messages) {
        this.messages = messages;
    }

    record Composed(String subject, String body, String html) {

        EmailMessage to(String address) { return new EmailMessage(address, subject, body, html); }
    }

    Composed compose(NotificationType type, List<String> params, String link, UserAccount recipient, TenantInfo tenant) {
        Locale locale = Locale.forLanguageTag(recipient.locale());
        Object[] args = params.toArray();
        String base = "notification." + type.code() + ".";
        String origin = "https://" + tenant.primaryHostname();

        String subject = messages.get(locale, base + "email.subject", args);
        // Un tipo sin título propio (solo pruebas) no debe mostrar la clave: se usa el asunto
        String heading = messages.get(locale, base + "title", args);
        if (heading.equals(base + "title")) heading = subject;
        String preheader = messages.get(locale, base + "body", args);
        if (preheader.equals(base + "body")) preheader = "";

        EmailLayout layout = EmailLayout.of(tenant.name()).lang(locale.toLanguageTag())
                .preheader(preheader)
                .heading(heading)
                .text(messages.get(locale, base + "email.body", args));
        if (link != null) layout.action(messages.get(locale, "notification.email.action"), origin + link, null);
        layout.footer(messages.get(locale, "notification.email.footer", origin + PREFERENCES_PATH))
                .footer(messages.get(locale, "mail.layout.footer", tenant.name()));
        // build() quita del asunto los caracteres de control (CR/LF) para impedir inyección de cabeceras
        EmailMessage m = layout.build(recipient.email(), subject);
        return new Composed(m.subject(), m.body(), m.html());
    }
}
