package cloud.aulasvirtuales.lms.designer.internal;

import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.SectionRef;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: DesignAccess
 *
 * The single access rule of the draft routes (spec §5.7), checked in this order: designer off for the institution (404, before any
 * permission), unknown unit or one from another institution (404), no {@code course:update} on its course (403) and, to write, a
 * read-only course (409 {@code COURSE_READ_ONLY}).
 */
@Component
public class DesignAccess {

    private final DesignerAccessStore switches;
    private final Materials materials;
    private final Courses courses;

    public DesignAccess(DesignerAccessStore switches, Materials materials, Courses courses) {
        this.switches = switches;
        this.materials = materials;
        this.courses = courses;
    }

    /**
     * Function: require
     *
     * Checks that the current user may read (or write) the draft of the unit.
     *
     * Parameters:
     *
     *    sectionId - The unit.
     *    write     - Whether the caller is going to write; it adds the read-only course check.
     *
     * Returns:
     *
     *    The unit's course.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} (switch off, unknown unit), {@code FORBIDDEN} (no {@code course:update}) or
     *    {@code COURSE_READ_ONLY} (writing to a read-only course).
     */
    public CourseView require(UUID sectionId, boolean write) {
        if (!switches.isEnabled()) throw new DomainException(ErrorCode.NOT_FOUND);
        SectionRef section = materials.section(sectionId, Instant.now()).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!materials.canEdit(section.courseId())) throw new DomainException(ErrorCode.FORBIDDEN);
        CourseView course = courses.require(section.courseId());
        if (write) course.requireWritable();
        return course;
    }
}
