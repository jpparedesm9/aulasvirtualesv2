package cloud.aulasvirtuales.lms.enrollment.internal.repo;

import cloud.aulasvirtuales.lms.enrollment.internal.domain.CohortMember;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CohortMemberRepository extends JpaRepository<CohortMember, UUID> {
    List<CohortMember> findByCohortId(UUID cohortId);
    Optional<CohortMember> findByCohortIdAndUserId(UUID cohortId, UUID userId);
    long countByCohortId(UUID cohortId);

    @Query("select m.userId from CohortMember m where m.cohortId = :cohortId")
    List<UUID> userIds(@Param("cohortId") UUID cohortId);
}
