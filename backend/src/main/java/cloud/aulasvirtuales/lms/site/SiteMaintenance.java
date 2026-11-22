package cloud.aulasvirtuales.lms.site;

import java.util.UUID;

/**
 * Interface: SiteMaintenance
 *
 * API del módulo site para consultar si una institución está en mantenimiento (caché de 5 s).
 */
public interface SiteMaintenance {

    /**
     * Function: current
     *
     * Estado de mantenimiento de la institución en este momento.
     */

    SiteMaintenanceState current(UUID tenantId);
}
