package cloud.aulasvirtuales.lms.identity.internal;

import cloud.aulasvirtuales.lms.shared.security.PasswordPolicy;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class SecurityPolicies {

    public record LockoutRules(int threshold, Duration window, Duration duration) {
        public static final LockoutRules DEFAULT = new LockoutRules(5, Duration.ofMinutes(30), Duration.ofMinutes(30));
    }

    private static final List<String> PLATFORM_LOCALES = List.of("es", "en");

    private final TenantLookup tenants;

    public SecurityPolicies(TenantLookup tenants) {
        this.tenants = tenants;
    }

    public PasswordPolicy.PolicyRules passwordRules() {
        Map<String, Object> p = section("password");
        PasswordPolicy.PolicyRules d = PasswordPolicy.PolicyRules.DEFAULT;
        return new PasswordPolicy.PolicyRules(
                clamp(intOf(p, "minLength", d.minLength()), 1, 128),
                boolOf(p, "requireDigit", d.requireDigit()),
                boolOf(p, "requireUpper", d.requireUpper()),
                boolOf(p, "requireSymbol", d.requireSymbol()));
    }

    /** Idiomas que la institución tiene habilitados (sin institución en contexto, los de la plataforma). */
    public List<String> supportedLocales() {
        return tenants.current().map(TenantInfo::supportedLocales).filter(l -> !l.isEmpty()).orElse(PLATFORM_LOCALES);
    }

    public LockoutRules lockoutRules() {
        Map<String, Object> l = section("lockout");
        LockoutRules d = LockoutRules.DEFAULT;
        return new LockoutRules(
                clamp(intOf(l, "threshold", d.threshold()), 0, 100),
                Duration.ofMinutes(clamp(intOf(l, "windowMinutes", (int) d.window().toMinutes()), 1, 1440)),
                Duration.ofMinutes(clamp(intOf(l, "durationMinutes", (int) d.duration().toMinutes()), 1, 1440)));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> section(String name) {
        return tenants.current()
                .map(t -> t.settings().get(name))
                .filter(Map.class::isInstance)
                .map(o -> (Map<String, Object>) o)
                .orElse(Map.of());
    }

    private static int intOf(Map<String, Object> m, String k, int def) {
        return m.get(k) instanceof Number n ? n.intValue() : def;
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static boolean boolOf(Map<String, Object> m, String k, boolean def) {
        return m.get(k) instanceof Boolean b ? b : def;
    }
}
