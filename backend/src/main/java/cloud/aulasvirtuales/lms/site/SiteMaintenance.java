package cloud.aulasvirtuales.lms.site;

import java.util.UUID;

/** API del módulo site para consultar si una institución está en mantenimiento (caché de 5 s). */
public interface SiteMaintenance {

    SiteMaintenanceState current(UUID tenantId);
}
