package cloud.aulasvirtuales.lms.identity.internal.web;

import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.time.ZoneId;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Autoservicio de idioma y zona horaria: cualquier usuario cambia los suyos sin {@code users:manage} (el nombre y el estado siguen
 * siendo del administrador, en {@code PATCH /api/tenant/users/{id}}). Campo omitido ⇒ sin cambio; zona en blanco ⇒ UTC; zona que no
 * sea IANA o idioma fuera de {@code es|en} ⇒ 422.
 */
@RestController
@RequestMapping("/api/tenant/me/preferences")
public class MyPreferencesController {

    public record PatchPreferences(@Pattern(regexp = "es|en") String locale, String timezone) { }
    public record Preferences(String locale, String timezone) { }

    private final UserAccounts accounts;

    public MyPreferencesController(UserAccounts accounts) { this.accounts = accounts; }

    @PatchMapping
    public Preferences patch(@Valid @RequestBody PatchPreferences body) {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.USER) throw new DomainException(ErrorCode.FORBIDDEN);
        UserAccount u = accounts.update(p.userId(), null, body.locale(), body.timezone(), null, null);
        return new Preferences(u.locale(), zoneOrUtc(u.timezone()));
    }

    /** Igual que {@code /api/auth/me}: una zona guardada que no sea IANA (datos antiguos) se lee como UTC. */
    private static String zoneOrUtc(String tz) {
        return tz != null && ZoneId.getAvailableZoneIds().contains(tz) ? tz : "UTC";
    }
}
