package cloud.aulasvirtuales.lms.calendar.internal.realtimekit;

/**
 * Fallo hablando con RealtimeKit. {@code status} = código HTTP, o 0 si no hubo respuesta; {@code code} = motivo corto y fijo
 * (p. ej. {@code http}, {@code timeout}, {@code invalid-response}). El mensaje nunca lleva cuerpos de respuesta, tokens ni URLs; solo, si la API devolvió un error de validación, la lista corta {@code campo:código}.
 */
public class RealtimeKitException extends RuntimeException {
    private final int status;
    private final String code;

    public RealtimeKitException(int status, String code) { this(status, code, ""); }

    /** {@code detail}: lista corta de {@code campo:código} de validación (nunca mensajes ni valores); vacío si no hay. */
    public RealtimeKitException(int status, String code, String detail) {
        super("RealtimeKit: " + code + (status > 0 ? " (HTTP " + status + ")" : "") + (detail == null || detail.isEmpty() ? "" : " [" + detail + "]"));
        this.status = status;
        this.code = code;
    }

    public int status() { return status; }

    public String code() { return code; }

    /** Sin respuesta, límite de peticiones o fallo del servidor: tiene sentido reintentar más tarde. */
    public boolean isTransient() { return status == 0 || status == 429 || status >= 500; }
}
