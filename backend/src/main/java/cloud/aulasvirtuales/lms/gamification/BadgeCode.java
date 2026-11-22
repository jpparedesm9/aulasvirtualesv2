package cloud.aulasvirtuales.lms.gamification;

/**
 * Enum: BadgeCode
 *
 * Fixed catalog of badges (spec §2 G3), in the order in which they are shown. Each one's name is translated with the key
 * {@code gamification.badge.<CODE>.name}; the code is the value stored in {@code badge_award.badge_code}.
 */
public enum BadgeCode {
    /** The student's first message in a forum activity. */
    FIRST_PARTICIPATION,
    /** First on-time message in 5 activities with a due date. */
    ON_TIME_5,
    /** First reply of theirs accepted by someone else. */
    ACCEPTED_ANSWER
}
