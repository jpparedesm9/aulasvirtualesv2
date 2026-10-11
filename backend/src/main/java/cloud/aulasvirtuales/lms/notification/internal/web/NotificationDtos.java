package cloud.aulasvirtuales.lms.notification.internal.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class NotificationDtos {

    private NotificationDtos() { }

    /** Aviso con título y cuerpo ya compuestos en el idioma de la petición. */
    public record NotificationItem(UUID id, String type, String title, String body, String link, UUID courseId, Instant createdAt, boolean read) { }

    /** {@code nextCursor} es {@code null} en la última página. */
    public record NotificationPage(List<NotificationItem> items, String nextCursor) { }

    public record UnreadCount(int count) { }
}
