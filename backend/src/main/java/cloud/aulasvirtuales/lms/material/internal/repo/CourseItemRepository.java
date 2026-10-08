package cloud.aulasvirtuales.lms.material.internal.repo;

import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseItem;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CourseItemRepository extends JpaRepository<CourseItem, UUID> {
    List<CourseItem> findByCourseIdOrderByPositionAsc(UUID courseId);
    List<CourseItem> findBySectionIdOrderByPositionAsc(UUID sectionId);
    /** Solo el curso del ítem, sin cargar la entidad (para bloquear el curso antes de leer posiciones). Filtra por tenant. */
    @Query("select i.courseId from CourseItem i where i.id = :id")
    Optional<UUID> findCourseId(@Param("id") UUID id);
    long countBySectionId(UUID sectionId);
    boolean existsByAssetId(UUID assetId);
    List<CourseItem> findByVideoId(UUID videoId);
    /** Cursos que usan el vídeo, ordenados (para bloquearlos siempre en el mismo orden) y sin cargar entidades. Filtra por tenant. */
    @Query("select distinct i.courseId from CourseItem i where i.videoId = :videoId order by i.courseId")
    List<UUID> findCourseIdsByVideoId(@Param("videoId") UUID videoId);
    /** Igual que {@link #findCourseIdsByVideoId} para varios vídeos a la vez (limpieza de subidas abandonadas). */
    @Query("select distinct i.courseId from CourseItem i where i.videoId in :videoIds order by i.courseId")
    List<UUID> findCourseIdsByVideoIdIn(@Param("videoIds") Collection<UUID> videoIds);
    List<CourseItem> findByStatusAndPublishAtLessThanEqual(PublicationStatus status, Instant now);
}
