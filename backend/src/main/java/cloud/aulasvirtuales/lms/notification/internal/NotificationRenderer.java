package cloud.aulasvirtuales.lms.notification.internal;

import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Compone título y cuerpo de un aviso en el idioma pedido a partir de su tipo y parámetros guardados: el texto no se
 * almacena, así que cambiar de idioma cambia también los avisos ya recibidos.
 */
@Component
public class NotificationRenderer {

    public record Rendered(String title, String body) { }

    private final NotificationTypeRegistry registry;
    private final Messages messages;

    public NotificationRenderer(NotificationTypeRegistry registry, Messages messages) {
        this.registry = registry;
        this.messages = messages;
    }

    /** Un tipo retirado (ya no registrado) se muestra con el texto genérico {@code notification.unknown.*}. */
    public Rendered render(String type, List<String> params, Locale locale) {
        if (registry.find(type).isEmpty()) {
            return new Rendered(messages.get(locale, "notification.unknown.title"), messages.get(locale, "notification.unknown.body"));
        }
        Object[] args = params.toArray();
        return new Rendered(messages.get(locale, "notification." + type + ".title", args), messages.get(locale, "notification." + type + ".body", args));
    }
}
