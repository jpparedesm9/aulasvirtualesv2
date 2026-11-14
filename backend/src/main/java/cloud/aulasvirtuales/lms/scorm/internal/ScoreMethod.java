package cloud.aulasvirtuales.lms.scorm.internal;

/**
 * Nota de un intento a partir de los puntajes de sus módulos, cada uno de 0 a 1 (CHECK de {@code scorm_activity.score_method}).
 * {@link #AVERAGE} es el valor por defecto.
 */
public enum ScoreMethod {
    /** Media de los módulos que informaron puntaje. */
    AVERAGE,
    /** El mayor de esos puntajes. */
    HIGHEST,
    /** Suma de los puntajes entre el número de módulos con seguimiento. */
    SUM,
    /** Módulos completados (o aprobados) entre el número de módulos con seguimiento; no necesita puntajes. */
    COMPLETED_SCOS
}
