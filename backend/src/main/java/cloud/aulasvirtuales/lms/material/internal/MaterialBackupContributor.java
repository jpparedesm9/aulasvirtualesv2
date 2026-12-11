package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Class: MaterialBackupContributor
 *
 * Sections and items (after course, asset and media_video, which they reference) and each student's progress on those items (after
 * course_item, its foreign key). tenant_quota stays out: it belongs to the platform.
 */
@Component
class MaterialBackupContributor implements BackupContributor {
    private final MaterialService material;

    MaterialBackupContributor(MaterialService material) { this.material = material; }

    @Override public int getOrder() { return 70; }

    /** A package from an earlier version may bring videos of a provider that no longer exists: their items are removed. */
    @Override
    public List<String> afterRestore() {
        int removed = material.removeRetiredVideos();
        return removed == 0 ? List.of()
                : List.of(removed + " videos from a provider that is no longer supported were removed together with their course items");
    }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("course_section", "t.course_id, t.position, t.id"),
                BackupTable.of("course_item", "t.section_id, t.position, t.id"),
                BackupTable.of("item_progress", "t.course_id, t.user_id, t.item_id"));
    }
}
