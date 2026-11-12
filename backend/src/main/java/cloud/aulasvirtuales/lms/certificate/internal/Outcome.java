package cloud.aulasvirtuales.lms.certificate.internal;

/** Estado de un participante frente a un tipo de certificado (spec frente C §4). */
public enum Outcome {
    /** El curso no tiene activo ese tipo. */
    NOT_ENABLED,
    /** Faltan ítems obligatorios, asistencia, entregas o tareas obligatorias que calificar (sin ninguna, la nota no existe). */
    IN_PROGRESS,
    /** Alguna tarea obligatoria está entregada y sin calificar. */
    AWAITING_GRADING,
    /** Cumple lo demás; falta el visto bueno del instructor. */
    AWAITING_ENDORSEMENT,
    /** Todas las tareas resueltas y la nota no llega al mínimo. */
    NOT_REACHED,
    /** Cumple. */
    QUALIFIED
}
