package cloud.aulasvirtuales.lms.backup.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Avisos de respaldos a quienes los gestionan: campana y correo por defecto. No es obligatorio: se repite en cada respaldo programado
 * mientras los archivos no quepan, así que cada destinatario puede bajarlo a solo campana.
 */
@Component
class BackupNotificationTypes implements NotificationTypes {

    /** Un respaldo programado se guardó sin archivos porque superaban el tope. Parámetros: {0} tamaño de los archivos, {1} tope. */
    static final String FILES_SKIPPED = "backup.files-skipped";

    @Override
    public List<NotificationType> types() {
        return List.of(new NotificationType(FILES_SKIPPED, NotificationMode.ALL, false));
    }
}
