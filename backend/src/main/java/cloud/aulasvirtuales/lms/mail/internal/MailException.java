package cloud.aulasvirtuales.lms.mail.internal;

/** Fallo de un proveedor de correo. {@code status} es el HTTP recibido, o 0 si no hubo respuesta (red, tiempo agotado, configuración). */
public class MailException extends RuntimeException {

    private final int status;

    public MailException(int status, String message) {
        super(message);
        this.status = status;
    }

    public MailException(int status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public int status() { return status; }

    /** Puede resolverse solo reintentando más tarde: sin respuesta, 429 o error del servidor. Un 4xx no. */
    public boolean transientFailure() { return status == 0 || status == 429 || status >= 500; }
}
