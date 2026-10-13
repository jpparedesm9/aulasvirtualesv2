package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Configuración de las tareas, después de los ítems del material (orden 70) a los que referencia. Las entregas y sus archivos
 * quedan fuera: son dato de actividad, no de contenido (como el progreso).
 */
@Component
class AssignmentBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 75; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("assignment_activity", "t.item_id"));
    }
}
