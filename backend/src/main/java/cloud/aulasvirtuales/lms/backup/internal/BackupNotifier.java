package cloud.aulasvirtuales.lms.backup.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Avisa a quienes tienen {@code backup:manage} en la institución actual (sea cual sea su rol). Enlace: {@code /admin/backups}. Un aviso
 * nunca rompe un respaldo: cualquier fallo se registra (solo la clase) y se descarta.
 */
@Component
class BackupNotifier {

    private static final Logger log = LoggerFactory.getLogger(BackupNotifier.class);
    static final String LINK = "/admin/backups";

    private final Notifications notifications;
    private final Permissions permissions;

    BackupNotifier(Notifications notifications, Permissions permissions) {
        this.notifications = notifications;
        this.permissions = permissions;
    }

    /** El respaldo programado se guardó solo con los datos: los archivos ({@code totalBytes}) no caben en el tope ({@code limitBytes}). */
    void filesSkipped(long totalBytes, long limitBytes) {
        try {
            List<UUID> managers = permissions.usersWithCapability(Capabilities.BACKUP_MANAGE);
            if (managers.isEmpty()) return;
            notifications.publish(new NotificationRequest(BackupNotificationTypes.FILES_SKIPPED, managers, null, null,
                    List.of(bytes(totalBytes), bytes(limitBytes)), LINK));
        } catch (RuntimeException e) {
            log.warn("Aviso {} no enviado ({})", BackupNotificationTypes.FILES_SKIPPED, e.getClass().getSimpleName());
        }
    }

    /** Mismo formato que {@code formatBytes} del frontend (base 1024): «11 B», «1.5 MB», «2.00 GB». */
    static String bytes(long n) {
        if (n < 1024) return n + " B";
        if (n < 1024L * 1024) return String.format(Locale.ROOT, "%.1f KB", n / 1024.0);
        if (n < 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f MB", n / (1024.0 * 1024));
        return String.format(Locale.ROOT, "%.2f GB", n / (1024.0 * 1024 * 1024));
    }
}
