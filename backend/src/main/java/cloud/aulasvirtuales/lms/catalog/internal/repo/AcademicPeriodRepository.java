package cloud.aulasvirtuales.lms.catalog.internal.repo;

import cloud.aulasvirtuales.lms.catalog.internal.domain.AcademicPeriod;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AcademicPeriodRepository extends JpaRepository<AcademicPeriod, UUID> {
    boolean existsByNameIgnoreCase(String name);

    @Query("select p.id from AcademicPeriod p where p.status = :status")
    Set<UUID> findIdsByStatus(@Param("status") AcademicPeriod.Status status);
}
