package cloud.aulasvirtuales.lms.enrollment.internal.repo;

import cloud.aulasvirtuales.lms.enrollment.internal.domain.Cohort;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CohortRepository extends JpaRepository<Cohort, UUID> {
    List<Cohort> findAllByOrderByNameAsc();
    boolean existsByIdNumber(String idNumber);
    Optional<Cohort> findByIdNumber(String idNumber);
    /** El nombre no es único: puede haber varias. */
    List<Cohort> findByName(String name);
}
