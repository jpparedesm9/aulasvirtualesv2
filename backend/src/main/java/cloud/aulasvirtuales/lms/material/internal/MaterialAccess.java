package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: MaterialAccess
 *
 * Per-course authorization (spec §8): edit = {@code course:update} on the course node; view = edit, or {@code course:view} on the node
 * with the course not hidden for the user. A hidden course answers 404 to whoever cannot see it, like the catalog. The read rule
 * lives in a single verdict ({@code verdictOf}) that {@link #requireView} and {@link #canView} translate.
 */
@Component
public class MaterialAccess {

    private final Courses courses;
    private final Permissions permissions;

    public MaterialAccess(Courses courses, Permissions permissions) {
        this.courses = courses;
        this.permissions = permissions;
    }

    /**
     * Function: requireEdit
     *
     * Requires being able to edit the course: 404 if it does not exist and 403 if not allowed. It does not look at the period.
     */
    public CourseView requireEdit(UUID courseId) {
        CourseView c = courses.require(courseId);
        if (!canEdit(c)) throw new DomainException(ErrorCode.FORBIDDEN);
        return c;
    }

    /**
     * Function: requireWrite
     *
     * Material write gate: {@link #requireEdit} (404/403 as usual) and then 409 {@code COURSE_READ_ONLY} if the course's period
     * is closed. {@code requireEdit} and {@code canEdit} do not look at the period because they also decide reads (drafts).
     */
    public CourseView requireWrite(UUID courseId) {
        CourseView c = requireEdit(courseId);
        c.requireWritable();
        return c;
    }

    /**
     * Function: requireWritable
     *
     * Write gate without a user (system publications): 404 if it does not exist, 409 if read-only.
     */
    public void requireWritable(UUID courseId) {
        courses.require(courseId).requireWritable();
    }

    /** The read-only courses among {@code courseIds}: automatic tasks skip them. */
    public Set<UUID> readOnlyAmong(Collection<UUID> courseIds) {
        return courses.readOnlyAmong(courseIds);
    }

    /**
     * Function: requireView
     *
     * Requires being able to view the course: 404 if it does not exist or is hidden for the user, 403 if the user lacks {@code course:view}. Whoever edits always views.
     */
    public CourseView requireView(UUID courseId) {
        CourseView c = courses.require(courseId);
        return switch (verdictOf(c)) {
            case EDIT, VIEW -> c;
            case HIDDEN -> throw new DomainException(ErrorCode.NOT_FOUND);
            case DENIED -> throw new DomainException(ErrorCode.FORBIDDEN);
        };
    }

    public boolean canEdit(CourseView c) {
        return permissions.has(userId(), Capabilities.COURSE_UPDATE, c.nodeId());
    }

    public boolean canEdit(UUID courseId) {
        return courses.find(courseId).map(this::canEdit).orElse(false);
    }

    /**
     * Function: canView
     *
     * Tells whether the user can view the course. Without exceptions: this way a nonexistent course does not mark the caller's
     * transaction as rollback-only.
     */
    public boolean canView(UUID courseId) {
        return courses.find(courseId).map(c -> switch (verdictOf(c)) {
            case EDIT, VIEW -> true;
            case HIDDEN, DENIED -> false;
        }).orElse(false);
    }

    /** Read verdict for an existing course; single source of the rule that {@link #requireView} and {@link #canView} translate. */
    private enum Verdict { EDIT, VIEW, HIDDEN, DENIED }

    private Verdict verdictOf(CourseView c) {
        if (canEdit(c)) return Verdict.EDIT;
        UUID me = userId();
        if (courses.isHiddenFor(c.id(), me)) return Verdict.HIDDEN;
        return permissions.has(me, Capabilities.COURSE_VIEW, c.nodeId()) ? Verdict.VIEW : Verdict.DENIED;
    }

    private static UUID userId() { return AuthenticatedPrincipal.current().userId(); }
}
