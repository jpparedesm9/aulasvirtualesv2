package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Plantillas, configuración del certificado de cada curso, vistos buenos y certificados emitidos (spec frente C §11), después de los
 * cursos, las cuentas y los archivos (asset, orden 30) a los que referencian; las plantillas van antes de course_certificate
 * (template_id). Un paquete anterior a V51/V52 no las trae: se restauran vacías, con el aviso de tabla ausente. La cola
 * (certificate_check, certificate_order, certificate_sweep) es estado de trabajo y no se respalda.
 */
@Component
class CertificateBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 70; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("certificate_template", "t.created_at, t.id"),
                BackupTable.of("course_certificate", "t.course_id"),
                BackupTable.of("certificate_endorsement", "t.course_id, t.user_id"),
                BackupTable.of("certificate", "t.issued_at, t.id"));
    }
}
