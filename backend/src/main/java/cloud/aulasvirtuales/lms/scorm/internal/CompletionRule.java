package cloud.aulasvirtuales.lms.scorm.internal;

/** Cuándo cuenta como hecho el ítem SCORM para el progreso del curso (CHECK de {@code scorm_activity.completion}). */
public enum CompletionRule {
    /** Al terminar el primer intento: todos los módulos con seguimiento completados o aprobados. Por defecto. */
    ALL_SCOS,
    /** Al empezar el primer módulo. */
    FIRST_LAUNCH
}
