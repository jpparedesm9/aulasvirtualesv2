package cloud.aulasvirtuales.lms.grading;

import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.Closed;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Interface: ActivityGrades
 *
 * The grades of all gradable activities, joined: what the gradebook and the certificates read. Same contracts as
 * {@link ActivityGradeSource}; columns come out ordered by {@code (sectionPosition, position)} and {@code cells}/{@code cellsOf}
 * make one query per source. Implements {@code ActivityGradesFacade}.
 */
public interface ActivityGrades {

    /**
     * Function: columns
     *
     * Columns from all sources for the course, in course order.
     */
    List<ActivityColumn> columns(UUID courseId, Instant now);

    /**
     * Function: columns
     *
     * Columns of several courses ({@code courseId -> columns}), each list in course order.
     */
    Map<UUID, List<ActivityColumn>> columns(Collection<UUID> courseIds, Instant now);

    /**
     * Function: cells
     *
     * {@code userId -> itemId -> cell}; every requested user appears in the map.
     */
    Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now);

    /**
     * Function: cellsOf
     *
     * {@code courseId -> itemId -> cell} of one person.
     */
    Map<UUID, Map<UUID, ActivityCell>> cellsOf(UUID userId, Collection<UUID> courseIds, Instant now);

    /**
     * Function: closedBetween
     *
     * Closings from all sources in {@code (after, upTo]}.
     */
    List<Closed> closedBetween(Instant after, Instant upTo);
}
