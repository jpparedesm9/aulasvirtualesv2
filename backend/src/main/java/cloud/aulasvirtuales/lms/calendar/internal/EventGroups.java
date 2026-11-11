package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.GroupRef;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * El paralelo al que se puede dirigir un evento. Lo mismo que {@link EventCohorts} para la cohorte: la validación al crear o cambiar la
 * audiencia. Todo fallo es el mismo 422 {@code EVENT_GROUP_INVALID}, también cuando el editor no ve el paralelo (no se revela si existe).
 */
@Component
class EventGroups {
    private final CourseGroups groups; private final EventAccess access;
    EventGroups(CourseGroups groups, EventAccess access) { this.groups = groups; this.access = access; }

    /**
     * El paralelo, si el usuario ACTUAL puede dirigirle un evento de ese curso; si no, 422 {@code EVENT_GROUP_INVALID}: el evento no es de
     * un curso, el paralelo no es de ese curso, el evento ya lleva cohorte (a lo sumo una audiencia limitada) o el editor no ve el paralelo
     * (un docente restringido no dirige eventos a paralelos ajenos). Nulo pasa (sin paralelo). No mira permisos de edición: los decide quien
     * crea o edita.
     */
    UUID requireValid(UUID courseId, UUID cohortId, UUID groupId) {
        if (groupId == null) return null;
        boolean ok = courseId != null && cohortId == null
                && groups.of(courseId).stream().map(GroupRef::id).anyMatch(groupId::equals)
                && groups.seesGroup(access.currentUser(), courseId, groupId);
        if (!ok) throw new DomainException(ErrorCode.EVENT_GROUP_INVALID);
        return groupId;
    }
}
