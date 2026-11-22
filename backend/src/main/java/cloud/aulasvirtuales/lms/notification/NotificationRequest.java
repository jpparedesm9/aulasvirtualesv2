package cloud.aulasvirtuales.lms.notification;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Class: NotificationRequest
 *
 * Request for a notice to a set of recipients.
 *
 * Parameters:
 *
 *    type       - Code of a registered type.
 *    recipients - Recipients (may be empty).
 *    actorId    - Whoever triggers the notice, or {@code null}; does not receive their own notice.
 *    courseId   - Course it belongs to, or {@code null}; enables the per-course preference.
 *    params     - At most 5 texts of up to 200 characters, positional ({@code {0}}, {@code {1}}…) in the type's texts.
 *    link       - Internal path ({@code /...}) or {@code null}.
 *
 * Throws:
 *
 *    IllegalArgumentException if the type or recipients are missing, if there are too many parameters or any is null or long, or if the
 *    link is not a valid internal path.
 */
public record NotificationRequest(String type, Collection<UUID> recipients, UUID actorId, UUID courseId, List<String> params, String link) {

    static final int MAX_PARAMS = 5;
    /**
     * Constant: MAX_PARAM_LENGTH
     *
     * Maximum length, in characters, of each parameter.
     */
    public static final int MAX_PARAM_LENGTH = 200;
    static final int MAX_LINK_LENGTH = 512;

    public NotificationRequest {
        if (type == null || type.isBlank()) throw new IllegalArgumentException("El tipo de aviso es obligatorio");
        if (recipients == null) throw new IllegalArgumentException("Los destinatarios son obligatorios");
        if (params == null) params = List.of();
        if (params.size() > MAX_PARAMS) throw new IllegalArgumentException("Un aviso admite como máximo " + MAX_PARAMS + " parámetros");
        for (String param : params) {
            if (param == null || param.length() > MAX_PARAM_LENGTH) {
                throw new IllegalArgumentException("Cada parámetro debe existir y tener como máximo " + MAX_PARAM_LENGTH + " caracteres");
            }
        }
        params = List.copyOf(params);
        if (link != null) requireInternalPath(link);
    }

    /**
     * Function: clampParam
     *
     * Adjusts a text of external origin (e.g. a name) to use it as a parameter: {@code null} becomes empty and it is
     * trimmed to {@value #MAX_PARAM_LENGTH} characters without splitting a surrogate pair in half.
     */
    public static String clampParam(String value) {
        if (value == null) return "";
        if (value.length() <= MAX_PARAM_LENGTH) return value;
        int end = MAX_PARAM_LENGTH;
        if (Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end);
    }

    /**
     * Function: requireInternalPath
     *
     * Internal path: starts with a single {@code /} (never a scheme or {@code //}), without {@code \} (some browsers treat
     * {@code /\} as {@code //}) or control characters, and at most {@value #MAX_LINK_LENGTH} characters.
     */
    private static void requireInternalPath(String link) {
        boolean valid = link.length() <= MAX_LINK_LENGTH && link.startsWith("/") && !link.startsWith("//")
                && link.chars().noneMatch(c -> c == '\\' || Character.isISOControl(c));
        if (!valid) throw new IllegalArgumentException("El enlace debe ser una ruta interna válida que empiece por /");
    }
}
