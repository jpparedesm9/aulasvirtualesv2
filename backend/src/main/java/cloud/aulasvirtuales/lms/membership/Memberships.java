package cloud.aulasvirtuales.lms.membership;

import java.util.List;
import java.util.UUID;

/** Quién es miembro vigente de una institución (spec B §4). Vigencia con tope duro por fechas aunque el repaso se retrase. */
public interface Memberships {
    boolean isActiveMember(UUID tenantId, UUID userId);
    /** Miembros vigentes de la institución (sin repetidos). */
    List<UUID> activeMemberIds(UUID tenantId);
}
