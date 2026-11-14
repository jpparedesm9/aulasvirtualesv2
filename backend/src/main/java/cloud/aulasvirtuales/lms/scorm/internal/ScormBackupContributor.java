package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Actividades, paquetes, módulos, intentos y seguimiento SCORM, después de los ítems del material (orden 70), de los archivos (30, el
 * {@code .zip} es un asset) y de los usuarios (10), después de los cuestionarios (76) y antes del calificador (80). Los módulos van en
 * preorden ({@code position}): el padre se inserta antes que sus hijos. La versión descomprimida en R2 no viaja.
 */
@Component
class ScormBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 77; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("scorm_activity", "t.item_id"),
                BackupTable.of("scorm_package", "t.created_at, t.id"),
                BackupTable.of("scorm_sco", "t.package_id, t.position"),
                BackupTable.of("scorm_attempt", "t.id"),
                BackupTable.of("scorm_track", "t.id"));
    }
}
