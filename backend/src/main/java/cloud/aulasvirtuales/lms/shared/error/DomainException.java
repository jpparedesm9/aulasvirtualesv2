package cloud.aulasvirtuales.lms.shared.error;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Class: DomainException
 *
 * Business exception with a stable {@link ErrorCode}. {@code ProblemAdvice} translates it to a problem+json response with the code's HTTP
 * status, the internationalized message (arguments included) and the properties added with {@link #withProperty(String, Object)}.
 * It is the normal way to reject an operation from any module.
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
     *    code - Error code; sets the HTTP status and the message key.
     *    args - Arguments of the internationalized message.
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
     * Structured data for the client (e.g. {@code availableBytes}); it travels as a property of the problem+json.
     *
     * Parameters:
     *
     *    name  - Property name.
     *    value - Value.
     *
     * Returns:
     *
     *    This same exception, for chaining.
     */
    public DomainException withProperty(String name, Object value) {
        properties.put(name, value);
        return this;
    }

    /**
     * Function: withMessageKey
     *
     * Own message (messages*.properties key, with the same arguments) for a specific case of a generic code, e.g.
     * the video quota versus the files one. The code and the HTTP status do not change.
     *
     * Parameters:
     *
     *    key - Key of the message that replaces the code's.
     *
     * Returns:
     *
     *    This same exception, for chaining.
     */
    public DomainException withMessageKey(String key) {
        this.messageKey = key;
        return this;
    }

    public String messageKey() { return messageKey != null ? messageKey : code.messageKey(); }

    public Map<String, Object> properties() { return Collections.unmodifiableMap(properties); }
}
