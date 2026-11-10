package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Metadatos de los archivos, de todos los propósitos (también los de las entregas de tareas, cuyas tablas se respaldan). Su
 * contenido vive solo en S3 y se incluye en el paquete únicamente si se pide.
 */
@Component
class StorageBackupContributor implements BackupContributor {

    @Override public int getOrder() { return 30; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("asset", "t.created_at, t.id").withStorageKeyColumns("storage_key"));
    }
}
