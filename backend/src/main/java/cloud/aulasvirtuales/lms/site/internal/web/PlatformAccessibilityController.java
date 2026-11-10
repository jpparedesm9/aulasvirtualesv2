package cloud.aulasvirtuales.lms.site.internal.web;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Pantalla «Accesibilidad» del portal superadmin: fija o borra (en blanco) el correo de contacto de la declaración. */
@RestController
@RequestMapping("/api/platform/settings/accessibility")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformAccessibilityController {

    private final PlatformSettings settings;
    private final AccessibilityController contact;

    public PlatformAccessibilityController(PlatformSettings settings, AccessibilityController contact) {
        this.settings = settings;
        this.contact = contact;
    }

    @GetMapping
    public AccessibilityController.ContactView get() {
        return contact.current();
    }

    @PutMapping
    public AccessibilityController.ContactView update(@Valid @RequestBody AccessibilityController.ContactUpdate body) {
        Map<String, String> values = Map.of(SettingKeys.ACCESSIBILITY_CONTACT_EMAIL, body.contactEmail());
        values.forEach(settings::validate);
        settings.update(AuthenticatedPrincipal.current().userId(), values);   // en blanco borra la clave; la auditoría la escribe el servicio
        return contact.current();
    }
}
