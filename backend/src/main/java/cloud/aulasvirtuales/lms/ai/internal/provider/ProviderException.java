package cloud.aulasvirtuales.lms.ai.internal.provider;

/** Fallo del proveedor. status 0 = red o timeout. transientFailure = merece reintento/respaldo (429, 5xx, red). */
public class ProviderException extends RuntimeException {
    private final int status;
    private final boolean transientFailure;

    public ProviderException(int status, boolean transientFailure, String message) {
        super(message);
        this.status = status;
        this.transientFailure = transientFailure;
    }

    public int status() { return status; }
    public boolean transientFailure() { return transientFailure; }
    public boolean rateLimited() { return status == 429; }
    public boolean timeout() { return status == 0; }
}
