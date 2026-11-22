package cloud.aulasvirtuales.lms.access;

import java.util.UUID;

/**
 * Class: RoleView
 *
 * Vista pública de un rol de la institución. Los arquetipos de curso son EDITING_TEACHER, TEACHER (sin edición) y STUDENT; son los roles que
 * se pueden asignar al matricular.
 *
 * Parameters:
 *
 *    id        - Identificador del rol.
 *    code      - Código estable (p. ej. {@code admin}, {@code student}).
 *    name      - Nombre visible.
 *    archetype - Arquetipo del que parte el rol; fija sus permisos por defecto.
 */
public record RoleView(UUID id, String code, String name, String archetype) {
    /**
     * Function: isCourseRole
     *
     * Returns:
     *
     *    true si el arquetipo es EDITING_TEACHER, TEACHER o STUDENT, es decir, si el rol puede asignarse al matricular.
     */
    public boolean isCourseRole() {
        return "EDITING_TEACHER".equals(archetype) || "TEACHER".equals(archetype) || "STUDENT".equals(archetype);
    }
}
