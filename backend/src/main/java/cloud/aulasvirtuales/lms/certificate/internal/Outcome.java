package cloud.aulasvirtuales.lms.certificate.internal;

/**
 * Enum: Outcome
 *
 * Status of a participant with respect to a certificate type (spec front C §4).
 */
public enum Outcome {
    /** The course does not have that type enabled. */
    NOT_ENABLED,
    /**
     * Required items, attendance or a definitive official grade are missing; also a definitive grade with nothing that counts
     * («no grade», e.g. everything exempted): it is not taken as a 0 %.
     */
    IN_PROGRESS,
    /** Some assignment that counts toward the official grade has been submitted and not graded. */
    AWAITING_GRADING,
    /** Everything else is met; the instructor's approval is missing. */
    AWAITING_ENDORSEMENT,
    /** The official grade is definitive and does not reach the minimum. */
    NOT_REACHED,
    /** Qualified. */
    QUALIFIED
}
