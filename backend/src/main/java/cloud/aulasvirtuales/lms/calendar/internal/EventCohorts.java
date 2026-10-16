package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.enrollment.CohortRef;
import cloud.aulasvirtuales.lms.enrollment.Cohorts;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cohortes a las que se puede limitar un evento. En un curso, las que tienen al menos un miembro con matrícula vigente en él; en la
 * institución ({@code courseId} nulo), todas. La misma regla decide la lista ofrecida y la validación al crear o cambiar la cohorte.
 */
@Component
public class EventCohorts {
    private final Cohorts cohorts; private final Enrollments enrollments; private final EventAccess access;
    EventCohorts(Cohorts cohorts, Enrollments enrollments, EventAccess access) { this.cohorts = cohorts; this.enrollments = enrollments; this.access = access; }

    /** Las elegibles, por nombre. Con curso: los permisos de crear en él (404 si no lo ve, 403 si no lo edita); sin curso, {@code event:manage} (403). */
    @Transactional(readOnly = true)
    public List<CohortRef> eligible(UUID courseId) {
        if (courseId == null) access.requireCreateInInstitution(); else access.requireCreateInCourse(courseId);
        return candidates(courseId);
    }

    /**
     * La cohorte, si es elegible para un evento de ese curso (o de la institución); si no, 422 {@code EVENT_COHORT_INVALID}. Una de otra
     * institución no se ve (RLS), así que tampoco pasa. Nula pasa (sin cohorte). No mira permisos: los decide quien crea o edita.
     */
    public UUID requireValid(UUID courseId, UUID cohortId) {
        if (cohortId == null) return null;
        boolean ok = courseId == null ? cohorts.find(cohortId).isPresent()
                : candidates(courseId).stream().anyMatch(c -> c.id().equals(cohortId));
        if (!ok) throw new DomainException(ErrorCode.EVENT_COHORT_INVALID);
        return cohortId;
    }

    private List<CohortRef> candidates(UUID courseId) {
        return courseId == null ? cohorts.all() : cohorts.withAnyMember(enrollments.enrolledUserIds(courseId));
    }
}
