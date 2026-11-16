package cloud.aulasvirtuales.lms.access.internal.repo;

import cloud.aulasvirtuales.lms.access.internal.domain.RoleCapability;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RoleCapabilityRepository extends JpaRepository<RoleCapability, UUID> {
    /** Lo que esos roles dicen de esas capacidades en esos nodos: una sola consulta para todas las capacidades que se pregunten. */
    @Query("select rc from RoleCapability rc join fetch rc.node where rc.role.id in :roleIds and rc.capabilityCode in :caps and rc.node.id in :nodeIds")
    List<RoleCapability> findFor(@Param("roleIds") Collection<UUID> roleIds, @Param("caps") Collection<String> caps,
                                 @Param("nodeIds") Collection<Long> nodeIds);
}
