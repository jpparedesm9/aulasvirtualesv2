package cloud.aulasvirtuales.lms.material.internal.repo;

import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseItem;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CourseItemRepository extends JpaRepository<CourseItem, UUID> {
    List<CourseItem> findByCourseIdOrderByPositionAsc(UUID courseId);
    List<CourseItem> findBySectionIdOrderByPositionAsc(UUID sectionId);
    long countBySectionId(UUID sectionId);
    boolean existsByAssetId(UUID assetId);
    List<CourseItem> findByStatusAndPublishAtLessThanEqual(PublicationStatus status, Instant now);
}
