package cloud.aulasvirtuales.lms.notification.internal;

import cloud.aulasvirtuales.lms.notification.internal.web.NotificationDtos.NotificationItem;
import cloud.aulasvirtuales.lms.notification.internal.web.NotificationDtos.NotificationPage;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Lectura de los avisos del propio usuario: lista paginada por keyset, contador acotado y marcado como leído. */
@Service
public class NotificationInbox {

    private final NotificationStore store;
    private final NotificationRenderer renderer;
    private final NotificationProperties props;

    public NotificationInbox(NotificationStore store, NotificationRenderer renderer, NotificationProperties props) {
        this.store = store;
        this.renderer = renderer;
        this.props = props;
    }

    /**
     * @param limit  {@code null} usa el tamaño por defecto; cualquier otro valor se acota a {@code [1, max-page-size]}
     * @param cursor {@code nextCursor} de la página anterior, o {@code null} para la primera
     * @throws DomainException {@code VALIDATION} si el cursor no es uno emitido por este servicio
     */
    public NotificationPage page(UUID userId, Integer limit, String cursor, boolean unreadOnly, Locale locale) {
        int size = limit == null ? props.defaultPageSize() : Math.clamp(limit, 1, props.maxPageSize());
        Cursor after = cursor == null ? null : Cursor.decode(cursor);
        List<NotificationStore.Row> rows = store.list(userId, size + 1, after, unreadOnly);  // la fila extra solo indica que hay más
        List<NotificationStore.Row> page = rows.subList(0, Math.min(size, rows.size()));
        String next = rows.size() > size ? new Cursor(page.getLast().createdAt(), page.getLast().id()).encode() : null;
        return new NotificationPage(page.stream().map(r -> item(r, locale)).toList(), next);
    }

    public int unreadCount(UUID userId) { return store.unreadCount(userId, props.unreadCap()); }

    /** Idempotente; un aviso ajeno o inexistente es indistinguible: {@code NOT_FOUND}. */
    public void markRead(UUID userId, UUID id) {
        if (!store.markRead(userId, id)) throw new DomainException(ErrorCode.NOT_FOUND);
    }

    public void markAllRead(UUID userId) { store.markAllRead(userId); }

    private NotificationItem item(NotificationStore.Row r, Locale locale) {
        NotificationRenderer.Rendered text = renderer.render(r.type(), r.params(), locale);
        return new NotificationItem(r.id(), r.type(), text.title(), text.body(), r.link(), r.courseId(), r.createdAt(), r.readAt() != null);
    }
}
