package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Metadatos de los archivos. Su contenido vive solo en S3 y se incluye en el paquete únicamente si se pide. Las entregas de
 * tareas (ASSIGNMENT_SUBMISSION) quedan fuera, filas y objetos, igual que sus tablas: son dato de actividad y privado del
 * estudiante. El resto de propósitos (incluido FORUM_ATTACHMENT) se respalda como hasta ahora.
 */
@Component
class StorageBackupContributor implements BackupContributor {
    /** Predicado del respaldo de {@code asset} (alias {@code t}); {@code BackupEngine} lo usa también para los objetos. */
    static final String ASSET_FILTER = "t.purpose <> 'ASSIGNMENT_SUBMISSION'";

    @Override public int getOrder() { return 30; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("asset", "t.created_at, t.id").withStorageKeyColumns("storage_key")
                .withRowFilter(ASSET_FILTER));
    }
}
