package cloud.aulasvirtuales.lms.calendar;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Interface: LiveAttendance
 *
 * Attendance at a course's live sessions, for the certificate criterion (spec track C §4.2): «joined at least once» the
 * platform meetings that actually started. It does not require an authenticated user (other modules and a job call it) but it does require the
 * {@code TenantContext}.
 */
public interface LiveAttendance {

    /**
     * Class: Attendance
     *
     * {@code held}: sessions held for its audience; {@code attended}: of those, how many it joined.
     */
    record Attendance(int held, int attended) {

        /**
         * Function: percent
         *
         * Truncated integer attendance percentage.
         *
         * Returns:
         *
         *    {@code null} if {@code held} is 0.
         */
        public Integer percent() {
            return held == 0 ? null : attended * 100 / held;
        }

        /**
         * Function: reaches
         *
         * Does it meet the certificate's minimum attendance? With no minimum or no sessions held it returns {@code true}; otherwise,
         * {@code attended * 100 >= minPercent * held}.
         */
        public boolean reaches(Integer minPercent) {
            if (minPercent == null || held == 0) return true;
            return attended * 100L >= (long) minPercent * held;
        }
    }

    /**
     * Function: attendance
     *
     * For each user: course sessions held (meeting_held_at not null) whose audience includes them, and of those, how many they joined.
     * Without a session: under the TenantContext. Every requested user appears in the map. The audience here is by membership, without looking at the enrollment
     * state or whether the course is hidden: targeted at a cohort, its members; at a group, its members; for the whole course,
     * all those requested (the caller passes only the eligible ones, also with a finished or suspended enrollment).
     *
     * Parameters:
     *
     *    courseId - Course whose sessions are counted.
     *    userIds  - Users to query; all of them appear in the returned map.
     */
    Map<UUID, Attendance> attendance(UUID courseId, Collection<UUID> userIds);
}
