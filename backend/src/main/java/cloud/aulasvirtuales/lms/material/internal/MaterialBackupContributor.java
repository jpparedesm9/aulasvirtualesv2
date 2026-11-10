package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Secciones e ítems (después de curso, asset y media_video, a los que referencian) y el avance de cada estudiante sobre esos
 * ítems (después de course_item, su clave foránea). tenant_quota queda fuera: es de plataforma.
 */
@Component
class MaterialBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 70; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("course_section", "t.course_id, t.position, t.id"),
                BackupTable.of("course_item", "t.section_id, t.position, t.id"),
                BackupTable.of("item_progress", "t.course_id, t.user_id, t.item_id"));
    }
}
