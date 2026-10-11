package cloud.aulasvirtuales.lms.notification.internal.web;

import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Aviso de prueba (spec §6): el administrador se envía {@code system.test} para comprobar la campana y el correo. */
@RestController
@RequestMapping("/api/tenant/notifications/test")
public class NotificationTestController {

    private static final String LINK = "/profile/notifications";

    private final Notifications notifications;
    private final UserAccounts accounts;

    public NotificationTestController(Notifications notifications, UserAccounts accounts) {
        this.notifications = notifications;
        this.accounts = accounts;
    }

    /** El método reemplaza el guard de clase, así que repite {@code hasRole('USER')}: las cuentas de plataforma no tienen avisos. */
    @PostMapping
    @PreAuthorize("hasRole('USER') and @perm.has('tenant:settings:manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void send() {
        UUID userId = AuthenticatedPrincipal.current().userId();
        String name = NotificationRequest.clampParam(accounts.findById(userId).orElseThrow().displayName());
        notifications.publish(new NotificationRequest("system.test", List.of(userId), null, null, List.of(name), LINK));
    }
}
