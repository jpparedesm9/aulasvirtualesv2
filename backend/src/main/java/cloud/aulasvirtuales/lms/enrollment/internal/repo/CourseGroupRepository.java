package cloud.aulasvirtuales.lms.enrollment.internal.repo;

import cloud.aulasvirtuales.lms.enrollment.internal.domain.CourseGroup;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CourseGroupRepository extends JpaRepository<CourseGroup, UUID> {
    List<CourseGroup> findByCourseIdOrderBySortOrderAscNameAsc(UUID courseId);
    Optional<CourseGroup> findByIdAndCourseId(UUID id, UUID courseId);
    Optional<CourseGroup> findByCourseIdAndNameIgnoreCase(UUID courseId, String name);
    Optional<CourseGroup> findByCourseIdAndIdNumber(UUID courseId, String idNumber);
}
