package cloud.aulasvirtuales.lms.access.internal;

import static cloud.aulasvirtuales.lms.access.Capabilities.*;

import cloud.aulasvirtuales.lms.access.internal.domain.Role;
import java.util.List;

/**
 * Class: DefaultRoles
 *
 * Roles y permisos iniciales de cada institución. La migración V9 aplica estos mismos valores a las instituciones que ya
 * existían: cualquier cambio aquí exige una migración equivalente.
 */
final class DefaultRoles {
    private DefaultRoles() { }

    /**
     * Class: Def
     *
     * Definición de un rol por defecto.
     *
     * Parameters:
     *
     *    code         - Código estable del rol.
     *    name         - Nombre visible.
     *    archetype    - Arquetipo.
     *    sortOrder    - Orden de presentación.
     *    capabilities - Permisos que recibe en el nodo raíz.
     */
    record Def(String code, String name, String archetype, int sortOrder, List<String> capabilities) { }

    /**
     * Function: capabilitiesOf
     *
     * Parameters:
     *
     *    archetype - Arquetipo.
     *
     * Returns:
     *
     *    Permisos por defecto del arquetipo (los del rol por defecto que lo tiene); vacío si no es uno de los cinco.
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
