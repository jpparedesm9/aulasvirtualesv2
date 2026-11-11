package cloud.aulasvirtuales.lms.catalog.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
class CatalogBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 50; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("course_category", "t.created_at, t.id").withNodeColumns("node_id"),
                BackupTable.of("academic_period", "t.created_at, t.id"),
                BackupTable.of("course", "t.created_at, t.id").withNodeColumns("node_id"));
    }
}
