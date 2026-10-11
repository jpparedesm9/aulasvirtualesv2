package cloud.aulasvirtuales.lms.mail.internal;

/** Fallo al enviar o verificar con un proveedor. {@code status} = HTTP del proveedor, 0 si no hubo respuesta o no aplica. */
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

    /** Merece reintento: sin respuesta, 429 o 5xx. Un 4xx (clave, remitente, destinatario) no se arregla reintentando. */
    public boolean transientFailure() {
        return status == 0 || status == 429 || status >= 500;
    }
}
