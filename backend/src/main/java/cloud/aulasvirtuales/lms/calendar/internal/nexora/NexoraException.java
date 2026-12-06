package cloud.aulasvirtuales.lms.calendar.internal.nexora;

/**
 * Class: NexoraException
 * Failure talking to Nexora. {@code status} is the HTTP status, or 0 when there was no response. {@code code} is either Nexora's
 * UPPER_SNAKE error code (for example {@code TENANT_SUSPENDED}, {@code SERVICE_DISABLED}, {@code RATE_LIMITED}) or a short fixed reason
 * ({@code http}, {@code timeout}, {@code unreachable}, {@code invalid-response}, {@code bad-config}). The message never carries response
 * bodies, keys, tokens or URLs.
 */
public class NexoraException extends RuntimeException {
    private final int status;
    private final String code;

    /**
     * Function: NexoraException
     * Parameters:
     * status - HTTP status, or 0 when there was no response.
     * code - Short, fixed code (never free text from a response).
     */
    public NexoraException(int status, String code) {
        super("Nexora: " + code + (status > 0 ? " (HTTP " + status + ")" : ""));
        this.status = status;
        this.code = code;
    }

    public int status() { return status; }

    public String code() { return code; }

    /** No response, rate limit or server failure: it makes sense to retry later. */
    public boolean isTransient() { return status == 0 || status == 429 || status >= 500; }
}
