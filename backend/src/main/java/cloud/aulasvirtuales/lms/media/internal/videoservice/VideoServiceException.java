package cloud.aulasvirtuales.lms.media.internal.videoservice;

/**
 * Fallo hablando con el servicio de vídeo. {@code status} = código HTTP, o 0 si no hubo respuesta; {@code code} = {@code error.code}
 * del cuerpo (o ""). El mensaje nunca lleva claves, URLs ni cuerpos.
 */
public class VideoServiceException extends RuntimeException {
    private final int status;
    private final String code;

    public VideoServiceException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code == null ? "" : code;
    }

    public int status() { return status; }

    public String code() { return code; }
}
