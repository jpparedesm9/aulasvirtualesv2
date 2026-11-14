package cloud.aulasvirtuales.lms.scorm.internal;

import java.time.Instant;

/** Reglas puras de la actividad SCORM: la ventana de apertura y si queda otro intento. Sin estado ni dependencias. */
public final class ScormRules {

    /** Antes de la apertura, abierta, o desde el cierre (incluido). */
    public enum Window { NOT_OPEN, OPEN, CLOSED }

    private ScormRules() { }

    /** Fechas nulas = sin fecha. Cerrada desde {@code closeAt} (incluido); antes de {@code openAt}, sin abrir. */
    public static Window window(Instant openAt, Instant closeAt, Instant now) {
        if (closeAt != null && !now.isBefore(closeAt)) return Window.CLOSED;
        if (openAt != null && now.isBefore(openAt)) return Window.NOT_OPEN;
        return Window.OPEN;
    }

    /** ¿Puede empezar otro intento quien ya usó {@code used}? {@code maxAttempts} nulo = ilimitados. */
    public static boolean canStartAnother(Integer maxAttempts, int used) {
        return maxAttempts == null || used < maxAttempts;
    }
}
