package cloud.aulasvirtuales.lms.access.internal.repo;

import cloud.aulasvirtuales.lms.access.internal.domain.ScopeNode;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ScopeNodeRepository extends JpaRepository<ScopeNode, Long> {
    Optional<ScopeNode> findByLevel(short level);

    /** El nodo y todos sus ancestros (path del ancestro contiene al del nodo), del más profundo al raíz. */
    @Query(value = "SELECT n.* FROM scope_node n, scope_node t WHERE t.id = :nodeId AND n.path @> t.path ORDER BY nlevel(n.path) DESC",
           nativeQuery = true)
    List<ScopeNode> chainOf(@Param("nodeId") long nodeId);

    /** ¿{@code nodeId} está dentro del subárbol de {@code ancestorId} (o es el mismo)? */
    @Query(value = "SELECT EXISTS (SELECT 1 FROM scope_node n, scope_node a WHERE n.id = :nodeId AND a.id = :ancestorId AND n.path <@ a.path)",
           nativeQuery = true)
    boolean isWithin(@Param("nodeId") long nodeId, @Param("ancestorId") long ancestorId);

    /** Reescribe los paths del subárbol: {@code newPath} es el path completo del nodo raíz del subárbol tras moverlo. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE scope_node SET path = CASE WHEN nlevel(path) = nlevel(CAST(:oldPath AS ltree)) THEN CAST(:newPath AS ltree) "
            + "ELSE CAST(:newPath AS ltree) || subpath(path, nlevel(CAST(:oldPath AS ltree))) END "
            + "WHERE path <@ CAST(:oldPath AS ltree)", nativeQuery = true)
    int moveSubtree(@Param("oldPath") String oldPath, @Param("newPath") String newPath);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "DELETE FROM scope_node WHERE path <@ CAST(:path AS ltree)", nativeQuery = true)
    int deleteSubtree(@Param("path") String path);
}
