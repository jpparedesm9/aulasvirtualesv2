package cloud.aulasvirtuales.lms.certificate.internal;

/**
 * Enum: Outcome
 *
 * Estado de un participante frente a un tipo de certificado (spec frente C §4).
 */
public enum Outcome {
    /** El curso no tiene activo ese tipo. */
    NOT_ENABLED,
    /**
     * Faltan ítems obligatorios, asistencia o que la nota oficial sea definitiva; también una nota definitiva sin nada que cuente
     * («sin nota», p. ej. todo exonerado): no se toma como un 0 %.
     */
    IN_PROGRESS,
    /** Alguna tarea que cuenta en la nota oficial está entregada y sin calificar. */
    AWAITING_GRADING,
    /** Cumple lo demás; falta el visto bueno del instructor. */
    AWAITING_ENDORSEMENT,
    /** La nota oficial es definitiva y no llega al mínimo. */
    NOT_REACHED,
    /** Cumple. */
    QUALIFIED
}
