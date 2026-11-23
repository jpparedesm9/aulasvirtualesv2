package cloud.aulasvirtuales.lms.catalog.internal.repo;

import cloud.aulasvirtuales.lms.catalog.internal.domain.Course;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CourseRepository extends JpaRepository<Course, UUID> {
    boolean existsByCategoryId(UUID categoryId);
    long countByPeriodId(UUID periodId);

    @Query("select c.id from Course c where c.periodId = :periodId order by c.fullName, c.id")
    List<UUID> findIdsByPeriodId(@Param("periodId") UUID periodId);
    boolean existsByShortNameIgnoreCase(String shortName);
    boolean existsByIdNumber(String idNumber);
    List<Course> findByVisibleTrueOrderByFullNameAsc();
    Optional<Course> findByIdNumber(String idNumber);

    /** Con {@code lower} a los dos lados, como el índice único {@code course_short_name_idx}. */
    @Query("select c from Course c where lower(c.shortName) = lower(:shortName)")
    Optional<Course> findByShortNameIgnoringCase(@Param("shortName") String shortName);

    @Query("""
            select c from Course c
            where (lower(c.fullName) like :pattern escape '\\' or lower(c.shortName) like :pattern escape '\\')
              and (:filterCategories = false or c.categoryId in :categoryIds)
              and (:onlyVisible = false or (c.visible = true and (c.categoryId is null or c.categoryId not in :hiddenCategoryIds)))
              and (:filterIds = false or c.id in :ids)
              and (:filterPeriods = false or (:withoutPeriod = true and c.periodId is null) or c.periodId in :periodIds)
              and (:hiddenOnly = false or c.visible = false)
              and (:visibleOnly = false or c.visible = true)
              and (:onlyClosed = false or c.periodId in :closedIds)""")
    Page<Course> search(@Param("pattern") String pattern,
                        @Param("filterCategories") boolean filterCategories, @Param("categoryIds") Collection<UUID> categoryIds,
                        @Param("onlyVisible") boolean onlyVisible, @Param("hiddenCategoryIds") Collection<UUID> hiddenCategoryIds,
                        @Param("filterIds") boolean filterIds, @Param("ids") Collection<UUID> ids,
                        @Param("filterPeriods") boolean filterPeriods, @Param("withoutPeriod") boolean withoutPeriod,
                        @Param("periodIds") Collection<UUID> periodIds,
                        @Param("hiddenOnly") boolean hiddenOnly, @Param("visibleOnly") boolean visibleOnly,
                        @Param("onlyClosed") boolean onlyClosed, @Param("closedIds") Collection<UUID> closedIds, Pageable pageable);
}
