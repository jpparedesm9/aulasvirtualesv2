package cloud.aulasvirtuales.lms.notification.internal.web;

import cloud.aulasvirtuales.lms.notification.internal.NotificationInbox;
import cloud.aulasvirtuales.lms.notification.internal.web.NotificationDtos.NotificationPage;
import cloud.aulasvirtuales.lms.notification.internal.web.NotificationDtos.UnreadCount;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.UUID;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Avisos del usuario autenticado (spec §6): todo se filtra por el usuario de la sesión, sin parámetro de usuario.
 * Las cuentas de plataforma no tienen avisos: su token (sin el rol USER) recibe 403.
 */
@RestController
@RequestMapping("/api/tenant/notifications")
@PreAuthorize("hasRole('USER')")
public class NotificationController {

    private final NotificationInbox inbox;

    public NotificationController(NotificationInbox inbox) { this.inbox = inbox; }

    @GetMapping
    public NotificationPage list(@RequestParam(required = false) Integer limit, @RequestParam(required = false) String cursor,
                                 @RequestParam(defaultValue = "false") boolean unread) {
        return inbox.page(userId(), limit, cursor, unread, LocaleContextHolder.getLocale());
    }

    @GetMapping("/unread-count")
    public UnreadCount unreadCount() { return new UnreadCount(inbox.unreadCount(userId())); }

    @PostMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void read(@PathVariable UUID id) { inbox.markRead(userId(), id); }

    @PostMapping("/read-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void readAll() { inbox.markAllRead(userId()); }

    private static UUID userId() { return AuthenticatedPrincipal.current().userId(); }
}
