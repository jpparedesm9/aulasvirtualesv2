package cloud.aulasvirtuales.lms.access.internal.repo;

import cloud.aulasvirtuales.lms.access.internal.domain.RoleCapability;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RoleCapabilityRepository extends JpaRepository<RoleCapability, UUID> {
    @Query("select rc from RoleCapability rc join fetch rc.node where rc.role.id in :roleIds and rc.capabilityCode = :cap and rc.node.id in :nodeIds")
    List<RoleCapability> findFor(@Param("roleIds") Collection<UUID> roleIds, @Param("cap") String cap, @Param("nodeIds") Collection<Long> nodeIds);
}
