package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Configuración de las tareas, después de los ítems del material (orden 70) a los que referencia, y las entregas con su nota
 * y sus archivos (después de la tarea, de los usuarios y de {@code asset}, orden 30). Sin las entregas, restaurar un respaldo
 * dejaba a la institución sin notas.
 */
@Component
class AssignmentBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 75; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("assignment_activity", "t.item_id"),
                BackupTable.of("assignment_submission", "t.item_id, t.user_id"),
                BackupTable.of("assignment_submission_file", "t.submission_id, t.position"));
    }
}
