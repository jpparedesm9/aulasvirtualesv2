package cloud.aulasvirtuales.lms.site.internal.web;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Contacto de la declaración de accesibilidad (spec Frente A §7.2). El mismo correo sirve a todas las instituciones: lo fija el
 * operador de la plataforma. La lectura pública es anónima y sin límite de tasa, así que usa la instantánea en caché de los ajustes:
 * guardar o borrar la invalida, de modo que en la instancia que guarda el cambio se ve al instante (con varias instancias, tras el TTL de la caché).
 * La consola de plataforma sí relee la base de datos ({@link #fresh()}).
 */
@RestController
public class AccessibilityController {

    public record ContactView(@Nullable String contactEmail) { }

    public record ContactUpdate(@NotNull @Size(max = 254) String contactEmail) { }

    private final PlatformSettings settings;

    public AccessibilityController(PlatformSettings settings) {
        this.settings = settings;
    }

    @GetMapping("/api/public/accessibility")
    public ResponseEntity<ContactView> publicContact() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(current());
    }

    ContactView current() {
        return view(settings.snapshot());
    }

    /** Lectura que va a la base de datos: para la consola de plataforma, que debe mostrar lo guardado. */
    ContactView fresh() {
        return view(settings.fresh());
    }

    private static ContactView view(PlatformSettings.Snapshot snapshot) {
        String v = snapshot.values().get(SettingKeys.ACCESSIBILITY_CONTACT_EMAIL);
        return new ContactView(v == null || v.isBlank() ? null : v);
    }
}
