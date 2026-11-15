package cloud.aulasvirtuales.lms.access.internal.repo;

import cloud.aulasvirtuales.lms.access.internal.domain.RoleAssignment;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RoleAssignmentRepository extends JpaRepository<RoleAssignment, UUID> {
    @Query("select ra from RoleAssignment ra join fetch ra.role where ra.userId = :userId and ra.node.id in :nodeIds")
    List<RoleAssignment> findByUserInNodes(@Param("userId") UUID userId, @Param("nodeIds") Collection<Long> nodeIds);

    @Query("select ra from RoleAssignment ra join fetch ra.role where ra.userId = :userId")
    List<RoleAssignment> findByUser(@Param("userId") UUID userId);

    List<RoleAssignment> findByUserIdAndNodeIdAndSourceType(UUID userId, Long nodeId, String sourceType);

    @Query("select distinct ra.userId from RoleAssignment ra where ra.role.code = :code")
    List<UUID> findUserIdsByRoleCode(@Param("code") String code);

    /** Candidatos: usuarios asignados en el nodo con un rol que menciona la capability en ese nodo (el permiso final lo decide {@code has}). */
    @Query("select distinct ra.userId from RoleAssignment ra, RoleCapability rc where rc.role = ra.role and ra.node.id = :nodeId "
            + "and rc.node.id = :nodeId and rc.capabilityCode = :cap")
    List<UUID> findUserIdsWithCapabilityAt(@Param("nodeId") long nodeId, @Param("cap") String capability);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from RoleAssignment ra where ra.userId = :userId and ra.node.id = :nodeId and ra.sourceType = :sourceType and ra.sourceId = :sourceId")
    int deleteBySource(@Param("userId") UUID userId, @Param("nodeId") long nodeId,
                       @Param("sourceType") String sourceType, @Param("sourceId") String sourceId);
}
