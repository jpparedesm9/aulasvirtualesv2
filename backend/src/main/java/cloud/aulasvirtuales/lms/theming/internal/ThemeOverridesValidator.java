package cloud.aulasvirtuales.lms.theming.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class ThemeOverridesValidator {

    private static final Pattern HEX = Pattern.compile("^#[0-9a-fA-F]{6}$");
    // Lista blanca: sin punto y coma, llaves, <, >, barra, arroba, paréntesis ni saltos de línea, para que no salga de la declaración CSS
    private static final Pattern FONT_FAMILY = Pattern.compile("^[A-Za-z0-9 ,'\"._-]{1,200}$");
    private static final Set<String> COLOR_KEYS = Set.of("primary", "onPrimary", "background", "surface", "text", "muted", "accent", "danger", "success");
    private static final Set<String> NAV = Set.of("sidebar", "topbar");
    private static final Set<String> DENSITY = Set.of("comfortable", "compact");
    private static final Set<String> DARK = Set.of("auto", "light", "dark");

    public void validate(Map<String, Object> o) {
        if (o == null) return;
        for (Map.Entry<String, Object> e : o.entrySet()) {
            switch (e.getKey()) {
                case "colors" -> section(e.getValue(), "colors").forEach((k, v) -> {
                    if (!COLOR_KEYS.contains(k)) fail("colors." + k, "clave desconocida");
                    if (!(v instanceof String s) || !HEX.matcher(s).matches()) fail("colors." + k, "color hex #RRGGBB");
                });
                case "typography" -> section(e.getValue(), "typography").forEach((k, v) -> {
                    switch (k) {
                        case "fontFamily", "headingFontFamily" -> {
                            if (!(v instanceof String s) || s.isBlank() || !FONT_FAMILY.matcher(s).matches())
                                fail("typography." + k, "familia tipográfica inválida");
                        }
                        case "baseSizePx" -> range(v, 12, 20, "typography.baseSizePx");
                        default -> fail("typography." + k, "clave desconocida");
                    }
                });
                case "shape" -> section(e.getValue(), "shape").forEach((k, v) -> {
                    if (!k.equals("radiusPx")) fail("shape." + k, "clave desconocida");
                    range(v, 0, 32, "shape.radiusPx");
                });
                case "layout" -> section(e.getValue(), "layout").forEach((k, v) -> {
                    switch (k) {
                        case "navStyle" -> enumValue(v, NAV, "layout.navStyle");
                        case "density" -> enumValue(v, DENSITY, "layout.density");
                        default -> fail("layout." + k, "clave desconocida");
                    }
                });
                case "darkMode" -> enumValue(e.getValue(), DARK, "darkMode");
                default -> fail(e.getKey(), "clave desconocida");
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Object v, String path) {
        if (!(v instanceof Map<?, ?>)) fail(path, "debe ser un objeto");
        return (Map<String, Object>) v;
    }

    private static void range(Object v, int min, int max, String path) {
        // Comparación en double: intValue() envolvería (4294967296 -> 0) y truncaría fracciones (20.9 -> 20)
        if (!(v instanceof Number n)) { fail(path, "entre " + min + " y " + max); return; }
        double d = n.doubleValue();
        if (!Double.isFinite(d) || d != Math.rint(d) || d < min || d > max) fail(path, "entero entre " + min + " y " + max);
    }

    private static void enumValue(Object v, Set<String> allowed, String path) {
        if (!(v instanceof String s) || !allowed.contains(s)) fail(path, "uno de " + allowed);
    }

    private static void fail(String path, String why) {
        throw new DomainException(ErrorCode.THEME_INVALID, path + ": " + why);
    }
}
