package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Configuración del certificado de cada curso y vistos buenos (spec frente C §11), después de los cursos y las cuentas a los que
 * referencian. Un paquete anterior a V51 no las trae: se restauran vacías, con el aviso de tabla ausente.
 */
@Component
class CertificateBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 70; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("course_certificate", "t.course_id"),
                BackupTable.of("certificate_endorsement", "t.course_id, t.user_id"));
    }
}
