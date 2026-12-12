package cloud.aulasvirtuales.lms.designer.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Class: DesignerBackupContributor
 *
 * Backs up the class designer drafts and their sources. It runs after the course material (order 70), whose units
 * ({@code course_section}) the drafts reference, and before the activity modules (75+). The sources follow their draft, so the parent row
 * is always inserted first.
 *
 * {@code designer_access} is left out on purpose: the switch is set by the platform, and restoring a backup must not change it.
 */
@Component
class DesignerBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 72; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("unit_design", "t.section_id"),
                BackupTable.of("unit_design_source", "t.section_id, t.created_at, t.id"));
    }
}
