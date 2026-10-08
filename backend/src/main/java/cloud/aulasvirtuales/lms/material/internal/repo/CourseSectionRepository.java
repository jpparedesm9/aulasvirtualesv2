package cloud.aulasvirtuales.lms.material.internal.repo;

import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseSection;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CourseSectionRepository extends JpaRepository<CourseSection, UUID> {
    List<CourseSection> findByCourseIdOrderByPositionAsc(UUID courseId);
    /** Solo el curso de la sección, sin cargar la entidad (para bloquear el curso antes de leer posiciones). Filtra por tenant. */
    @Query("select s.courseId from CourseSection s where s.id = :id")
    Optional<UUID> findCourseId(@Param("id") UUID id);
    long countByCourseId(UUID courseId);
    List<CourseSection> findByStatusAndPublishAtLessThanEqual(PublicationStatus status, Instant now);
}
