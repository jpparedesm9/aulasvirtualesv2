package cloud.aulasvirtuales.lms.media.internal;

/** Fallo hablando con Bunny. {@code status} = código HTTP, o 0 si no hubo respuesta. El mensaje nunca lleva claves ni cuerpos. */
public class BunnyException extends RuntimeException {
    private final int status;

    public BunnyException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() { return status; }
}
