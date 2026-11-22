package cloud.aulasvirtuales.lms.access.internal;

import static cloud.aulasvirtuales.lms.access.Capabilities.*;

import cloud.aulasvirtuales.lms.access.internal.domain.Role;
import java.util.List;

/**
 * Class: DefaultRoles
 *
 * Initial roles and permissions of each institution. Migration V9 applies these same values to the institutions that
 * already existed: any change here requires an equivalent migration.
 */
final class DefaultRoles {
    private DefaultRoles() { }

    /**
     * Class: Def
     *
     * Definition of a default role.
     *
     * Parameters:
     *
     *    code         - Stable role code.
     *    name         - Display name.
     *    archetype    - Archetype.
     *    sortOrder    - Display order.
     *    capabilities - Permissions it receives at the root node.
     */
    record Def(String code, String name, String archetype, int sortOrder, List<String> capabilities) { }

    /**
     * Function: capabilitiesOf
     *
     * Parameters:
     *
     *    archetype - Archetype.
     *
     * Returns:
     *
     *    Default permissions of the archetype (those of the default role that has it); empty if it is not one of the five.
     */
    static List<String> capabilitiesOf(String archetype) {
        return ALL.stream().filter(d -> d.archetype().equals(archetype)).findFirst().map(Def::capabilities).orElse(List.of());
    }

    static final List<Def> ALL = List.of(
            new Def("admin", "Administrador", Role.ARCHETYPE_MANAGER, 0, cloud.aulasvirtuales.lms.access.Capabilities.ALL),
            new Def("user", "Usuario", Role.ARCHETYPE_AUTHENTICATED, 10, List.of(COURSE_BROWSE, ENROL_SELF)),
            new Def("teacher", "Profesor", "EDITING_TEACHER", 20,
                    List.of(COURSE_VIEW, COURSE_VIEW_HIDDEN, COURSE_UPDATE, ENROL_VIEW, ENROL_MANAGE, COHORT_VIEW,
                            FORUM_VIEW, FORUM_POST, FORUM_ANNOUNCE, FORUM_MODERATE, ASSIGNMENT_GRADE, GROUP_MANAGE, CERTIFICATE_ISSUE)),
            new Def("assistant", "Profesor sin edición", "TEACHER", 30, List.of(COURSE_VIEW, COURSE_VIEW_HIDDEN, ENROL_VIEW,
                            FORUM_VIEW, FORUM_POST, FORUM_ANNOUNCE, FORUM_MODERATE, ASSIGNMENT_GRADE, CERTIFICATE_ISSUE)),
            new Def("student", "Estudiante", "STUDENT", 40, List.of(COURSE_VIEW, FORUM_VIEW, FORUM_POST)));
}
