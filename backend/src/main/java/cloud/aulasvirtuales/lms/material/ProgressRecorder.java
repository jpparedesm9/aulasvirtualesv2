package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/**
 * Interface: ProgressRecorder
 *
 * Student progress recording for other modules (the forum or the assignment report participation in an activity). Implements
 * {@code ProgressService}.
 */
public interface ProgressRecorder {

    /**
     * Function: activityParticipated
     *
     * Someone who does not moderate participated in the activity (posted a message in the forum or submitted the assignment): the item is
     * left completed (by {@code "AUTO"}). Runs in the caller's transaction; it is idempotent and only notifies ({@code ItemCompleted}) on
     * going from not completed to completed.
     *
     * Parameters:
     *
     *    userId   - Person who participated.
     *    courseId - Course of the activity.
     *    itemId   - Item of the activity.
     */
    void activityParticipated(UUID userId, UUID courseId, UUID itemId);
}
