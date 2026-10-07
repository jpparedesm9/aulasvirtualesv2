package cloud.aulasvirtuales.lms.access.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
class AccessBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 20; }

    @Override
    public List<BackupTable> tables() {
        return List.of(
                BackupTable.scopeNodes(),
                BackupTable.of("role", "t.sort_order, t.id"),
                BackupTable.of("role_capability", "t.id").withNodeColumns("node_id"),
                BackupTable.of("role_assignment", "t.created_at, t.id").withNodeColumns("node_id"));
    }
}
