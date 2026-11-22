package cloud.aulasvirtuales.lms.material;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Interface: CourseCompletion
 *
 * What other modules (the certificate) need to know about progress in a course. It does not check permissions: the caller has already
 * validated them. Implements {@code CourseCompletionQueries}.
 */
public interface CourseCompletion {
    /**
     * Class: RequiredItem
     *
     * A required, live item of the course, with the position of its section and its own for ordering.
     */
    record RequiredItem(UUID itemId, UUID sectionId, ItemKind kind, String title, int sectionPosition, int position) { }

    /**
     * Function: requiredLiveItems
     *
     * Items live at {@code at} (both section and item live) that are not PAGE and are marked required, in course order (section
     * position, then item position). Sessionless: runs under the TenantContext.
     */
    List<RequiredItem> requiredLiveItems(UUID courseId, Instant at);

    /**
     * Function: completedItems
     *
     * For each requested user, the course items they have completed (empty set if none; every requested user appears).
     */
    Map<UUID, Set<UUID>> completedItems(UUID courseId, Collection<UUID> userIds);
}
