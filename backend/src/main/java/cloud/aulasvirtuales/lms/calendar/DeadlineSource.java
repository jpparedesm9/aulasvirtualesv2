package cloud.aulasvirtuales.lms.calendar;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Interface: DeadlineSource
 *
 * Implemented by the modules with deadlines (assignments, forum activities), applying their visibility to the current user.
 */
public interface DeadlineSource {

    /**
     * Function: upcoming
     *
     * Course deadlines between {@code from} and {@code to} that the current user can see.
     */
    List<Deadline> upcoming(UUID courseId, Instant from, Instant to);
}
