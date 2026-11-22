package cloud.aulasvirtuales.lms.catalog;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Class: CourseView
 *
 * View of a course for other modules.
 *
 * About:
 *
 *    - {@code nodeId} - its node in the context tree (where roles are assigned).
 *    - {@code groupMode} - how the course treats its parallel groups (NONE, VISIBLE or SEPARATE).
 *    - {@code periodId} - its academic period (null if it has none).
 *    - {@code readOnly} - its period is closed; no write to the course is accepted until someone reopens it.
 *    - {@code hours} - duration of the course in hours (null if not set).
 */
public record CourseView(UUID id, UUID categoryId, long nodeId, String shortName, String fullName, String idNumber,
                         String summary, boolean visible, Instant startAt, Instant endAt,
                         String groupMode, UUID periodId, boolean readOnly, BigDecimal hours) {

    /**
     * Function: requireWritable
     *
     * Write gate: fails if the course is read-only. It goes after checking the permission (so whoever cannot write gets 403 and
     * not 409).
     *
     * Throws:
     *
     *    DomainException with {@code COURSE_READ_ONLY} (409).
     */
    public void requireWritable() {
        if (readOnly) throw new DomainException(ErrorCode.COURSE_READ_ONLY);
    }
}
