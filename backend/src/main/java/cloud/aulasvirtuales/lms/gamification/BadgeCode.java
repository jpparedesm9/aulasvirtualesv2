package cloud.aulasvirtuales.lms.gamification;

/**
 * Enum: BadgeCode
 *
 * Catálogo fijo de insignias (spec §2 G3), en el orden en que se muestran. El nombre de cada una se traduce con la clave
 * {@code gamification.badge.<CÓDIGO>.name}; el código es el valor que guarda {@code badge_award.badge_code}.
 */
public enum BadgeCode {
    /** Primer mensaje del estudiante en una actividad del foro. */
    FIRST_PARTICIPATION,
    /** Primer mensaje a tiempo en 5 actividades con fecha de entrega. */
    ON_TIME_5,
    /** Primera respuesta suya aceptada por otra persona. */
    ACCEPTED_ANSWER
}
