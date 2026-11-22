package cloud.aulasvirtuales.lms.shared.i18n;

import java.util.Locale;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

/**
 * Class: Messages
 *
 * Access to the localized messages (messages*.properties). If the key does not exist it returns the key itself instead of failing.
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
     *    key  - Message key.
     *    args - Format arguments.
     *
     * Returns:
     *
     *    The message in the current request's language ({@code LocaleContextHolder}).
     */
    public String get(String key, Object... args) {
        return get(LocaleContextHolder.getLocale(), key, args);
    }

    /**
     * Function: get
     *
     * Parameters:
     *
     *    locale - Explicit language (e.g. the recipient's of an email).
     *    key    - Message key.
     *    args   - Format arguments.
     *
     * Returns:
     *
     *    The message in that language, or the key if it does not exist.
     */
    public String get(Locale locale, String key, Object... args) {
        return messageSource.getMessage(key, args, key, locale);
    }
}
