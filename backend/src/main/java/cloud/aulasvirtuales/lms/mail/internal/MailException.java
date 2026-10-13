package cloud.aulasvirtuales.lms.mail.internal;

import java.time.Duration;

/** Fallo de un proveedor de correo. {@code status} es el HTTP recibido, o 0 si no hubo respuesta (red, tiempo agotado, configuración). */
public class MailException extends RuntimeException {

    private final int status;
    private final Duration retryAfter;

    public MailException(int status, String message) {
        this(status, message, (Duration) null);
    }

    public MailException(int status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.retryAfter = null;
    }

    /** @param retryAfter espera que pidió el proveedor (cabecera {@code Retry-After}), o null */
    public MailException(int status, String message, Duration retryAfter) {
        super(message);
        this.status = status;
        this.retryAfter = retryAfter;
    }

    public int status() { return status; }

    /** Espera que pidió el proveedor antes de reintentar, o null si no la indicó. */
    public Duration retryAfter() { return retryAfter; }

    /** Puede resolverse solo reintentando más tarde: sin respuesta, 429 o error del servidor. Un 4xx no. */
    public boolean transientFailure() { return status == 0 || status == 429 || status >= 500; }

    /**
     * Se puede reintentar sin riesgo de duplicar el correo: el proveedor respondió que no lo aceptó (429) o falló (5xx). Sin
     * respuesta (estado 0) no se reintenta: un tiempo agotado no garantiza que el correo no saliera.
     */
    public boolean retryable() { return status == 429 || status >= 500; }
}
