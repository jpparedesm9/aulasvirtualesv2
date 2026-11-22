package cloud.aulasvirtuales.lms.access;

import java.util.UUID;

/**
 * Class: RoleView
 *
 * Public view of an institution role. The course archetypes are EDITING_TEACHER, TEACHER (non-editing) and STUDENT; these are the roles
 * that can be assigned on enrollment.
 *
 * Parameters:
 *
 *    id        - Role identifier.
 *    code      - Stable code (e.g. {@code admin}, {@code student}).
 *    name      - Display name.
 *    archetype - Archetype the role is based on; sets its default permissions.
 */
public record RoleView(UUID id, String code, String name, String archetype) {
    /**
     * Function: isCourseRole
     *
     * Returns:
     *
     *    true if the archetype is EDITING_TEACHER, TEACHER or STUDENT, that is, if the role can be assigned on enrollment.
     */
    public boolean isCourseRole() {
        return "EDITING_TEACHER".equals(archetype) || "TEACHER".equals(archetype) || "STUDENT".equals(archetype);
    }
}
