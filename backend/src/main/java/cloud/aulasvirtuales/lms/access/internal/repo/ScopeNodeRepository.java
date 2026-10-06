package cloud.aulasvirtuales.lms.access.internal.repo;

import cloud.aulasvirtuales.lms.access.internal.domain.ScopeNode;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ScopeNodeRepository extends JpaRepository<ScopeNode, Long> {
    Optional<ScopeNode> findByLevel(short level);

    /** El nodo y todos sus ancestros (path del ancestro contiene al del nodo), del más profundo al raíz. */
    @Query(value = "SELECT n.* FROM scope_node n, scope_node t WHERE t.id = :nodeId AND n.path @> t.path ORDER BY nlevel(n.path) DESC",
           nativeQuery = true)
    List<ScopeNode> chainOf(@Param("nodeId") long nodeId);
}
