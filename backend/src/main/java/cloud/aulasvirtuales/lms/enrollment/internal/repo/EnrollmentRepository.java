package cloud.aulasvirtuales.lms.enrollment.internal.repo;

import cloud.aulasvirtuales.lms.enrollment.internal.domain.Enrollment;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EnrollmentRepository extends JpaRepository<Enrollment, UUID> {
    List<Enrollment> findByCourseId(UUID courseId);
    List<Enrollment> findByMethodId(UUID methodId);
    List<Enrollment> findByUserIdAndEffectiveTrue(UUID userId);
    @Query("select distinct e.userId from Enrollment e where e.courseId = :courseId and e.effective = true")
    List<UUID> findEffectiveUserIdsByCourseId(@Param("courseId") UUID courseId);
    @Query("select distinct e.userId from Enrollment e where e.courseId = :courseId and e.effective = true and e.roleCode in :roleCodes")
    List<UUID> findEffectiveUserIdsByCourseIdAndRoleCodeIn(@Param("courseId") UUID courseId, @Param("roleCodes") Collection<String> roleCodes);
    @Query("select distinct e.userId from Enrollment e where e.courseId = :courseId and e.roleCode in :roleCodes")
    List<UUID> findUserIdsByCourseIdAndRoleCodeIn(@Param("courseId") UUID courseId, @Param("roleCodes") Collection<String> roleCodes);
    @Query("select distinct e.courseId from Enrollment e where e.userId = :userId and e.roleCode in :roleCodes")
    List<UUID> findCourseIdsByUserIdAndRoleCodeIn(@Param("userId") UUID userId, @Param("roleCodes") Collection<String> roleCodes);
    Optional<Enrollment> findByMethodIdAndUserId(UUID methodId, UUID userId);
    Optional<Enrollment> findByIdAndCourseId(UUID id, UUID courseId);
    boolean existsByCourseIdAndUserIdAndEffectiveTrue(UUID courseId, UUID userId);
    boolean existsByCourseIdAndUserIdAndRoleCodeIn(UUID courseId, UUID userId, Collection<String> roleCodes);
    boolean existsByCourseIdAndUserIdAndEffectiveTrueAndRoleCodeIn(UUID courseId, UUID userId, Collection<String> roleCodes);
    long countByMethodId(UUID methodId);
    List<Enrollment> findByCourseIdAndUserId(UUID courseId, UUID userId);
    List<Enrollment> findByCourseIdAndUserIdIn(UUID courseId, Collection<UUID> userIds);
    List<Enrollment> findByCourseIdAndRoleCodeIn(UUID courseId, Collection<String> roleCodes);
    List<Enrollment> findByMethodIdAndUserIdIn(UUID methodId, Collection<UUID> userIds);

    /*
     * Las dos consultas del repaso saltan los cursos de solo lectura (periodo cerrado) EN SQL, no en Java: se leen por tandas con LIMIT
     * y, filtradas después de leer, una tanda llena de filas de cursos cerrados dejaría sin procesar las de los abiertos. Es la única
     * lectura de academic_period fuera del catálogo; la regla («cerrado» = status CLOSED) es la de Courses.isReadOnly.
     */

    /** Matrículas cuyo estado efectivo (activa, dentro de ventana, método habilitado) difiere del reflejado en los roles, fuera de cursos de solo lectura. */
    @Query(value = """
            SELECT e.id FROM enrollment e JOIN enrol_method m ON m.id = e.method_id
            WHERE e.effective <> (e.status = 'ACTIVE' AND m.status = 'ENABLED'
                                  AND (e.starts_at IS NULL OR e.starts_at <= now()) AND (e.ends_at IS NULL OR e.ends_at > now()))
              AND NOT EXISTS (SELECT 1 FROM course c JOIN academic_period p ON p.id = c.period_id WHERE c.id = e.course_id AND p.status = 'CLOSED')
            ORDER BY e.id LIMIT :limit""", nativeQuery = true)
    List<UUID> findOutOfSync(@Param("limit") int limit);

    /** Matrículas vencidas de métodos configurados para desmatricular al vencer, fuera de cursos de solo lectura. */
    @Query(value = """
            SELECT e.id FROM enrollment e JOIN enrol_method m ON m.id = e.method_id
            WHERE m.expiry_action = 'UNENROL' AND e.ends_at IS NOT NULL AND e.ends_at <= now()
              AND NOT EXISTS (SELECT 1 FROM course c JOIN academic_period p ON p.id = c.period_id WHERE c.id = e.course_id AND p.status = 'CLOSED')
            ORDER BY e.id LIMIT :limit""", nativeQuery = true)
    List<UUID> findExpiredToUnenrol(@Param("limit") int limit);
}
