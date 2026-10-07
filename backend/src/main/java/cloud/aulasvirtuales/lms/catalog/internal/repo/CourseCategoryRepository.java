package cloud.aulasvirtuales.lms.catalog.internal.repo;

import cloud.aulasvirtuales.lms.catalog.internal.domain.CourseCategory;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CourseCategoryRepository extends JpaRepository<CourseCategory, UUID> {
    List<CourseCategory> findAllByOrderBySortOrderAscNameAsc();
    boolean existsByParentId(UUID parentId);
    boolean existsByIdNumber(String idNumber);
}
