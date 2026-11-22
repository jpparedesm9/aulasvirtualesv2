package cloud.aulasvirtuales.lms.membership;

import java.util.List;
import java.util.UUID;

/**
 * Interface: Memberships
 *
 * Quién es miembro vigente de una institución (spec B §4). Vigencia con tope duro por fechas aunque el repaso se retrase.
 */
public interface Memberships {
    /**
     * Function: isActiveMember
     *
     * Si el usuario tiene una membresía vigente en la institución.
     *
     * Parameters:
     *
     *    tenantId - Institución.
     *    userId   - Usuario consultado.
     */
    boolean isActiveMember(UUID tenantId, UUID userId);
    /**
     * Function: activeMemberIds
     *
     * Miembros vigentes de la institución (sin repetidos).
     */
    List<UUID> activeMemberIds(UUID tenantId);
}
