package cloud.aulasvirtuales.lms.access;

import java.util.UUID;

/** Arquetipos de curso: EDITING_TEACHER, TEACHER (sin edición) y STUDENT; son los roles que se pueden asignar al matricular. */
public record RoleView(UUID id, String code, String name, String archetype) {
    public boolean isCourseRole() {
        return "EDITING_TEACHER".equals(archetype) || "TEACHER".equals(archetype) || "STUDENT".equals(archetype);
    }
}
