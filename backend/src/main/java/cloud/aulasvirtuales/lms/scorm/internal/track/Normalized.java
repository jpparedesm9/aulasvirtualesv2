package cloud.aulasvirtuales.lms.scorm.internal.track;

import java.math.BigDecimal;

/**
 * El estado de un módulo, igual para 1.2 y 2004.
 *
 * @param score          puntaje de 0 a 1 con 7 decimales, o {@code null} si el módulo no informó uno utilizable
 * @param sessionSeconds segundos de la sesión; {@code -1} si el tiempo falta o es ilegible
 * @param exit           valor crudo de {@code exit}, o {@code null}
 */
public record Normalized(ScoCompletion completion, ScoSuccess success, BigDecimal raw, BigDecimal min, BigDecimal max,
                         BigDecimal scaled, BigDecimal score, long sessionSeconds, String exit) {

    /** Hecho: completado o aprobado. */
    public boolean done() { return completion == ScoCompletion.COMPLETED || success == ScoSuccess.PASSED; }
}
