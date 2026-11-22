package cloud.aulasvirtuales.lms.shared.i18n;

import java.util.Locale;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

/**
 * Class: Messages
 *
 * Acceso a los mensajes localizados (messages*.properties). Si la clave no existe devuelve la propia clave en lugar de fallar.
 */
@Component
public class Messages {
    private final MessageSource messageSource;

    public Messages(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    /**
     * Function: get
     *
     * Parameters:
     *
     *    key  - Clave del mensaje.
     *    args - Argumentos del formato.
     *
     * Returns:
     *
     *    El mensaje en el idioma de la petición actual ({@code LocaleContextHolder}).
     */
    public String get(String key, Object... args) {
        return get(LocaleContextHolder.getLocale(), key, args);
    }

    /**
     * Function: get
     *
     * Parameters:
     *
     *    locale - Idioma explícito (p. ej. el del destinatario de un correo).
     *    key    - Clave del mensaje.
     *    args   - Argumentos del formato.
     *
     * Returns:
     *
     *    El mensaje en ese idioma, o la clave si no existe.
     */
    public String get(Locale locale, String key, Object... args) {
        return messageSource.getMessage(key, args, key, locale);
    }
}
