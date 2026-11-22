package cloud.aulasvirtuales.lms.site;

import java.util.UUID;

/**
 * Interface: SiteMaintenance
 *
 * API of the site module to check whether an institution is under maintenance (5 s cache).
 */
public interface SiteMaintenance {

    /**
     * Function: current
     *
     * The institution's maintenance state at this moment.
     */

    SiteMaintenanceState current(UUID tenantId);
}
