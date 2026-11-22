package cloud.aulasvirtuales.lms.notification;

/**
 * Enum: NotificationMode
 *
 * How a notice is delivered to a recipient.
 */
public enum NotificationMode {
    /** Bell notice and immediate email. */
    ALL,
    /** Bell notice only. */
    IN_APP,
    /** No notice is created. */
    NONE
}
