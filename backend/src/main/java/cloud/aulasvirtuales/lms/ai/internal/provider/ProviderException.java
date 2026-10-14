package cloud.aulasvirtuales.lms.ai.internal.provider;

/** Fallo del proveedor. status 0 = red o timeout. transientFailure = merece reintento/respaldo (429, 5xx, red). */
public class ProviderException extends RuntimeException {
    private final int status;
    private final boolean transientFailure;
    private final Integer retryAfterSeconds;

    public ProviderException(int status, boolean transientFailure, String message) {
        this(status, transientFailure, message, null);
    }

    /** retryAfterSeconds: espera sugerida por el proveedor (cabecera Retry-After); null si no la indicó. */
    public ProviderException(int status, boolean transientFailure, String message, Integer retryAfterSeconds) {
        super(message);
        this.status = status;
        this.transientFailure = transientFailure;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public int status() { return status; }
    public boolean transientFailure() { return transientFailure; }
    public boolean rateLimited() { return status == 429; }
    public boolean timeout() { return status == 0; }
    public Integer retryAfterSeconds() { return retryAfterSeconds; }
}
