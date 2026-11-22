package cloud.aulasvirtuales.lms.enrollment;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Interface: Cohorts
 *
 * Consultas de cohortes (equipos de la institución) para otros módulos. La RLS acota al tenant actual y no se comprueban permisos.
 */
public interface Cohorts {
    /**
     * Function: find
     *
     * La cohorte, si existe en la institución actual (una de otra institución no se ve).
     */
    Optional<CohortRef> find(UUID cohortId);
    /** Todas las cohortes de la institución, por nombre. */
    List<CohortRef> all();
    /** Cohortes con al menos uno de esos usuarios como miembro, por nombre. Sin usuarios devuelve vacío sin consultar. */
    List<CohortRef> withAnyMember(Collection<UUID> userIds);
    /** Ids de las cohortes de las que el usuario es miembro. */
    Set<UUID> cohortIdsOf(UUID userId);
    /**
     * Function: cohortIdsByUser
     *
     * Cohortes de cada uno de esos usuarios, en UNA consulta (quien no es de ninguna no aparece). Sin usuarios devuelve vacío sin consultar.
     *
     * Returns:
     *
     *    Mapa {@code userId -> ids de cohorte}.
     */
    Map<UUID, Set<UUID>> cohortIdsByUser(Collection<UUID> userIds);
    /** Ids de los miembros de la cohorte. */
    List<UUID> memberIds(UUID cohortId);
    /**
     * Function: names
     *
     * Nombre de cada cohorte pedida, en UNA consulta. Sin ids devuelve vacío sin consultar.
     */
    Map<UUID, String> names(Collection<UUID> cohortIds);
}
