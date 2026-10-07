package cloud.aulasvirtuales.lms.theming.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
class ThemingBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 40; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("tenant_theme", "t.id"));
    }
}
