package cloud.aulasvirtuales.lms.notification;

/**
 * Interface: Notifications
 *
 * Entry point for other modules to notify users. The notice's type must have been registered beforehand with
 * {@link NotificationTypes}.
 */
public interface Notifications {

    /**
     * Function: publish
     *
     * Publishes the notice inside the caller's transaction (or in its own if there is none): the rows are rolled back with it and the
     * immediate emails go out only after the commit. It removes the actor, nulls, duplicates and non-active accounts (
     * SUSPENDED ones only if the type declares it with {@code deliverToSuspended}); it inserts one row per recipient whose mode is not
     * {@code NONE} and requests email for those with mode {@code ALL} up to the per-publication email cap.
     *
     * Parameters:
     *
     *    request - Type, recipients, parameters and link of the notice.
     *
     * Throws:
     *
     *    IllegalArgumentException if the type is not registered.
     */
    void publish(NotificationRequest request);
}
