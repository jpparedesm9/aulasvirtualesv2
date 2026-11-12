package cloud.aulasvirtuales.lms.auth.internal.sso;

import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInConfig.Signup;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Reglas de los dominios de correo con los que una institución deja crear cuenta al entrar con Google o Microsoft. */
public final class SignInDomains {

    public static final int MAX_DOMAINS = 20;

    /** Correo público: cualquiera puede tener una cuenta, así que no identifica a una institución. */
    private static final Set<String> PUBLIC_MAIL = Set.of("gmail.com", "googlemail.com", "outlook.com", "hotmail.com", "live.com",
            "msn.com", "yahoo.com", "icloud.com", "proton.me", "protonmail.com");

    private static final Pattern LABEL = Pattern.compile("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?");

    private SignInDomains() { }

    /** Minúsculas, sin espacios, sin vacíos ni duplicados (conserva el orden). */
    public static List<String> normalize(List<String> domains) {
        if (domains == null) return List.of();
        Set<String> out = new LinkedHashSet<>();
        for (String d : domains) {
            if (d == null) continue;
            String n = d.strip().toLowerCase(Locale.ROOT);
            if (!n.isEmpty()) out.add(n);
        }
        return List.copyOf(out);
    }

    /**
     * Valida los dominios ya normalizados; lanza {@code VALIDATION} con la propiedad {@code errors} (dominio y motivo por cada uno:
     * {@code wildcard}, {@code public_mail}, {@code invalid}; o {@code too_many} y {@code required} sin dominio).
     */
    public static void validate(Signup signup, List<String> domains) {
        List<String> list = domains == null ? List.of() : domains;
        List<Map<String, String>> errors = new ArrayList<>();
        if (list.size() > MAX_DOMAINS) errors.add(error(null, "too_many"));
        if (signup == Signup.DOMAINS && list.isEmpty()) errors.add(error(null, "required"));
        for (String d : list) {
            String reason = reason(d);
            if (reason != null) errors.add(error(d, reason));
        }
        if (!errors.isEmpty()) throw new DomainException(ErrorCode.VALIDATION).withProperty("errors", errors);
    }

    /** Lo que sigue a la última arroba, en minúsculas; vacío si no hay arroba. */
    public static String domainOf(String email) {
        if (email == null) return "";
        int at = email.lastIndexOf('@');
        return at < 0 ? "" : email.substring(at + 1).strip().toLowerCase(Locale.ROOT);
    }

    private static String reason(String d) {
        if (d.contains("*")) return "wildcard";
        if (PUBLIC_MAIL.contains(d)) return "public_mail";
        if (d.length() > 253 || !d.contains(".")) return "invalid";
        for (String label : d.split("\\.", -1)) {
            if (!LABEL.matcher(label).matches()) return "invalid";
        }
        return null;
    }

    private static Map<String, String> error(String domain, String reason) {
        Map<String, String> e = new LinkedHashMap<>();
        e.put("field", "domains");
        if (domain != null) e.put("domain", domain);
        e.put("reason", reason);
        return e;
    }
}
