package cloud.aulasvirtuales.lms.shared.error;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public class DomainException extends RuntimeException {
    private final ErrorCode code;
    private final transient Object[] args;
    private final transient Map<String, Object> properties = new LinkedHashMap<>();
    private String messageKey;

    public DomainException(ErrorCode code, Object... args) {
        super(code.name());
        this.code = code;
        this.args = args;
    }

    public ErrorCode code() { return code; }
    public Object[] args() { return args; }

    /** Dato estructurado para el cliente (p. ej. {@code availableBytes}); viaja como propiedad del problem+json. */
    public DomainException withProperty(String name, Object value) {
        properties.put(name, value);
        return this;
    }

    /**
     * Mensaje propio (clave de messages*.properties, con los mismos argumentos) para un caso concreto de un código genérico, p. ej.
     * la cuota de vídeo frente a la de archivos. El código y el estado HTTP no cambian.
     */
    public DomainException withMessageKey(String key) {
        this.messageKey = key;
        return this;
    }

    public String messageKey() { return messageKey != null ? messageKey : code.messageKey(); }

    public Map<String, Object> properties() { return Collections.unmodifiableMap(properties); }
}
