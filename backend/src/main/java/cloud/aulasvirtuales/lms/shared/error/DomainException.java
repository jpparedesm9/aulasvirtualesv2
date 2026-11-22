package cloud.aulasvirtuales.lms.shared.error;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Class: DomainException
 *
 * Excepción de negocio con un {@link ErrorCode} estable. {@code ProblemAdvice} la traduce a una respuesta problem+json con el estado HTTP
 * del código, el mensaje internacionalizado (argumentos incluidos) y las propiedades añadidas con {@link #withProperty(String, Object)}.
 * Es la forma normal de rechazar una operación desde cualquier módulo.
 */
public class DomainException extends RuntimeException {
    private final ErrorCode code;
    private final transient Object[] args;
    private final transient Map<String, Object> properties = new LinkedHashMap<>();
    private String messageKey;

    /**
     * Function: DomainException
     *
     * Parameters:
     *
     *    code - Código de error; fija el estado HTTP y la clave del mensaje.
     *    args - Argumentos del mensaje internacionalizado.
     */
    public DomainException(ErrorCode code, Object... args) {
        super(code.name());
        this.code = code;
        this.args = args;
    }

    public ErrorCode code() { return code; }
    public Object[] args() { return args; }

    /**
     * Function: withProperty
     *
     * Dato estructurado para el cliente (p. ej. {@code availableBytes}); viaja como propiedad del problem+json.
     *
     * Parameters:
     *
     *    name  - Nombre de la propiedad.
     *    value - Valor.
     *
     * Returns:
     *
     *    Esta misma excepción, para encadenar.
     */
    public DomainException withProperty(String name, Object value) {
        properties.put(name, value);
        return this;
    }

    /**
     * Function: withMessageKey
     *
     * Mensaje propio (clave de messages*.properties, con los mismos argumentos) para un caso concreto de un código genérico, p. ej.
     * la cuota de vídeo frente a la de archivos. El código y el estado HTTP no cambian.
     *
     * Parameters:
     *
     *    key - Clave del mensaje que sustituye a la del código.
     *
     * Returns:
     *
     *    Esta misma excepción, para encadenar.
     */
    public DomainException withMessageKey(String key) {
        this.messageKey = key;
        return this;
    }

    public String messageKey() { return messageKey != null ? messageKey : code.messageKey(); }

    public Map<String, Object> properties() { return Collections.unmodifiableMap(properties); }
}
