package cloud.aulasvirtuales.lms.site.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/** Solo la portada (borrador y publicada) entra en el respaldo; el historial y el mantenimiento no se restauran. */
@Component
class SiteBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 50; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("site_home", "t.tenant_id"));
    }
}
