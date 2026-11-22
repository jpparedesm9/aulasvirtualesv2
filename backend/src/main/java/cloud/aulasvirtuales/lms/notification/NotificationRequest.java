package cloud.aulasvirtuales.lms.notification;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Class: NotificationRequest
 *
 * Petición de aviso a un conjunto de destinatarios.
 *
 * Parameters:
 *
 *    type       - Código de un tipo registrado.
 *    recipients - Destinatarios (puede estar vacío).
 *    actorId    - Quien provoca el aviso, o {@code null}; no recibe su propio aviso.
 *    courseId   - Curso al que pertenece, o {@code null}; habilita la preferencia por curso.
 *    params     - A lo sumo 5 textos de hasta 200 caracteres, posicionales ({@code {0}}, {@code {1}}…) en los textos del tipo.
 *    link       - Ruta interna ({@code /...}) o {@code null}.
 *
 * Throws:
 *
 *    IllegalArgumentException si falta el tipo o los destinatarios, si hay demasiados parámetros o alguno es nulo o largo, o si el
 *    enlace no es una ruta interna válida.
 */
public record NotificationRequest(String type, Collection<UUID> recipients, UUID actorId, UUID courseId, List<String> params, String link) {

    static final int MAX_PARAMS = 5;
    /**
     * Constant: MAX_PARAM_LENGTH
     *
     * Longitud máxima, en caracteres, de cada parámetro.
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
     * Ajusta un texto de origen externo (p. ej. un nombre) para usarlo como parámetro: {@code null} pasa a vacío y se
     * recorta a {@value #MAX_PARAM_LENGTH} caracteres sin partir un par suplente por la mitad.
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
     * Ruta interna: empieza por una sola {@code /} (nunca un esquema ni {@code //}), sin {@code \} (algunos navegadores tratan
     * {@code /\} como {@code //}) ni caracteres de control, y como máximo {@value #MAX_LINK_LENGTH} caracteres.
     */
    private static void requireInternalPath(String link) {
        boolean valid = link.length() <= MAX_LINK_LENGTH && link.startsWith("/") && !link.startsWith("//")
                && link.chars().noneMatch(c -> c == '\\' || Character.isISOControl(c));
        if (!valid) throw new IllegalArgumentException("El enlace debe ser una ruta interna válida que empiece por /");
    }
}
