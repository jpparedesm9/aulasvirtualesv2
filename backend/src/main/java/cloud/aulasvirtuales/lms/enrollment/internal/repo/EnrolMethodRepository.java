package cloud.aulasvirtuales.lms.enrollment.internal.repo;

import cloud.aulasvirtuales.lms.enrollment.internal.domain.EnrolMethod;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EnrolMethodRepository extends JpaRepository<EnrolMethod, UUID> {
    List<EnrolMethod> findByCourseIdOrderBySortOrderAscCreatedAtAsc(UUID courseId);
    List<EnrolMethod> findByCourseIdAndType(UUID courseId, EnrolMethod.Type type);
    List<EnrolMethod> findByCohortId(UUID cohortId);
    List<EnrolMethod> findByType(EnrolMethod.Type type);
    Optional<EnrolMethod> findByIdAndCourseId(UUID id, UUID courseId);
}
