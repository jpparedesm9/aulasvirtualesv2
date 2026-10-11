package cloud.aulasvirtuales.lms.notification.internal.web;

import cloud.aulasvirtuales.lms.notification.internal.NotificationPreferences;
import cloud.aulasvirtuales.lms.notification.internal.web.PreferenceDtos.ModeRequest;
import cloud.aulasvirtuales.lms.notification.internal.web.PreferenceDtos.PreferencesView;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.UUID;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Preferencias de aviso del usuario autenticado; como {@link NotificationController}, las cuentas de plataforma reciben 403. */
@RestController
@RequestMapping("/api/tenant/notifications/preferences")
@PreAuthorize("hasRole('USER')")
public class NotificationPreferencesController {

    private final NotificationPreferences preferences;

    public NotificationPreferencesController(NotificationPreferences preferences) { this.preferences = preferences; }

    @GetMapping
    public PreferencesView get() { return preferences.get(userId(), LocaleContextHolder.getLocale()); }

    @PutMapping("/types/{code}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setType(@PathVariable String code, @RequestBody ModeRequest body) { preferences.setType(userId(), code, body.mode()); }

    @PutMapping("/courses/{courseId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setCourse(@PathVariable UUID courseId, @RequestBody ModeRequest body) { preferences.setCourse(userId(), courseId, body.mode()); }

    private static UUID userId() { return AuthenticatedPrincipal.current().userId(); }
}
