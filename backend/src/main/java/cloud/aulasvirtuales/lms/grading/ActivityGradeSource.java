package cloud.aulasvirtuales.lms.grading;

import cloud.aulasvirtuales.lms.material.ItemKind;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Interface: ActivityGradeSource
 *
 * Port implemented by each gradable activity of an item type: its columns and each person's cells, in bulk and without copying them, and
 * its closures for the certificate sweep.
 *
 * It does not require an authenticated user (another module or a job calls it) but it does require the {@code TenantContext}; the caller
 * decides whom it may show. Nobody uses it directly: it is read through {@link ActivityGrades}.
 */
public interface ActivityGradeSource {

    /**
     * Enum: State
     *
     * State of a person's cell in an activity.
     */
    enum State { PENDING, SUBMITTED, GRADED, MISSED }

    /**
     * Class: ActivityColumn
     *
     * An activity of the course.
     *
     * Parameters:
     *
     *    live            - The item and its section are visible to students now (published, or scheduled with {@code publish_at} already
     *                      reached).
     *    marksVisible    - Students can already see the marks (always {@code true} for assignments).
     *    openUntil       - Non-null only if the activity is still open for someone after {@code now} (always {@code null} for assignments).
     *    sectionPosition - Order of the item's section in the course; together with {@code position} (order of the item in the section) it
     *                      sorts the columns.
     */
    record ActivityColumn(UUID itemId, ItemKind kind, String title, BigDecimal maxPoints, Instant dueAt, Instant cutoffAt, boolean live,
                          boolean marksVisible, Instant openUntil, int sectionPosition, int position) { }

    /**
     * Class: ActivityCell
     *
     * A person's cell in an activity. {@code points}, {@code feedback} and {@code gradedAt} only exist in {@link State#GRADED}.
     */
    record ActivityCell(State state, BigDecimal points, String feedback, Instant gradedAt) { }

    /**
     * Class: Closed
     *
     * A closure for the certificate sweep.
     *
     * Parameters:
     *
     *    userId   - Non-null: closure by exception for that person.
     *    everyone - Review all enrolled people, and not only those left in {@code PENDING}/{@code MISSED}.
     */
    record Closed(UUID courseId, UUID itemId, UUID userId, boolean everyone, Instant at) { }

    /**
     * Function: kind
     *
     * The item type whose activities this source provides.
     */
    ItemKind kind();

    /**
     * Function: columns
     *
     * The course's activities (live or not) in their order, with {@code live} decided at time {@code now}.
     */
    List<ActivityColumn> columns(UUID courseId, Instant now);

    /**
     * Function: columns
     *
     * The activities of several courses at time {@code now}, in one query.
     *
     * Returns:
     *
     *    {@code courseId -> columns}; only the courses that have any.
     */
    Map<UUID, List<ActivityColumn>> columns(Collection<UUID> courseIds, Instant now);

    /**
     * Function: cells
     *
     * Each person's cell in each activity of the course, in a single query.
     *
     * Returns:
     *
     *    {@code userId -> itemId -> cell}. Every requested user appears in the map.
     */
    Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now);

    /**
     * Function: cellsOf
     *
     * Cells of ONE person in the activities of several courses, in one query.
     *
     * Returns:
     *
     *    {@code courseId -> itemId -> cell}.
     */
    Map<UUID, Map<UUID, ActivityCell>> cellsOf(UUID userId, Collection<UUID> courseIds, Instant now);

    /**
     * Function: closedBetween
     *
     * Closures of the context's institution that fall in {@code (after, upTo]}, of live or non-live activities: the caller filters.
     */
    List<Closed> closedBetween(Instant after, Instant upTo);
}
