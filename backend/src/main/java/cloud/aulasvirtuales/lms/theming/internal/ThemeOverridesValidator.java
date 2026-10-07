package cloud.aulasvirtuales.lms.theming.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Valida overrides del esquema de tokens v2 (ver docs/superpowers/specs/2026-10-06-frontend-base-diseno.md §4). */
@Component
public class ThemeOverridesValidator {

    private static final Pattern HEX = Pattern.compile("^#[0-9a-fA-F]{6}$");
    private static final Pattern RGBA = Pattern.compile("^rgba\\(\\d{1,3},\\d{1,3},\\d{1,3},(0|0?\\.\\d{1,3}|1)\\)$");

    static final Map<String, Set<String>> COLOR_GROUPS = Map.of(
            "bg", Set.of("app", "surface", "sunken", "elevated", "sidebar", "inverse"),
            "fg", Set.of("primary", "default", "muted", "subtle", "disabled", "onBrand", "onStrong", "link", "linkHover"),
            "border", Set.of("subtle", "default", "strong", "focus"),
            "fill", Set.of("subtle", "subtleHover", "strong", "strongHover"),
            "accent", Set.of("default", "hover", "soft", "softHover"),
            "status", Set.of("success", "successSoft", "info", "infoSoft", "warning", "warningSoft",
                    "danger", "dangerSoft", "xp", "xpSoft"));
    static final Set<String> FONT_KEYS = Set.of("sans", "display", "serif", "mono");
    static final Set<String> FONTS = Set.of("Geist", "Geist Mono", "Fraunces", "Inter", "Source Sans 3",
            "Merriweather", "IBM Plex Sans", "Nunito", "system-ui");
    static final Set<String> RADIUS_KEYS = Set.of("sm", "md", "lg", "xl", "2xl");
    private static final Set<String> NAV = Set.of("sidebar", "topbar");
    private static final Set<String> DENSITY = Set.of("comfortable", "compact");
    private static final Set<String> SCHEME = Set.of("light", "dark");

    public void validate(Map<String, Object> o) {
        if (o == null) return;
        for (Map.Entry<String, Object> e : o.entrySet()) {
            switch (e.getKey()) {
                case "color" -> section(e.getValue(), "color").forEach((group, v) -> {
                    Set<String> keys = COLOR_GROUPS.get(group);
                    if (keys == null) fail("color." + group, "clave desconocida");
                    section(v, "color." + group).forEach((k, c) -> {
                        String path = "color." + group + "." + k;
                        if (!keys.contains(k)) fail(path, "clave desconocida");
                        if (!(c instanceof String s) || !HEX.matcher(s).matches()) fail(path, "color hex #RRGGBB");
                    });
                });
                case "font" -> section(e.getValue(), "font").forEach((k, v) -> {
                    if (k.equals("baseSizePx")) range(v, 12, 20, "font.baseSizePx");
                    else if (FONT_KEYS.contains(k)) {
                        if (!(v instanceof String s) || !FONTS.contains(s)) fail("font." + k, "fuente fuera de la lista permitida " + FONTS);
                    } else fail("font." + k, "clave desconocida");
                });
                case "radius" -> section(e.getValue(), "radius").forEach((k, v) -> {
                    if (!RADIUS_KEYS.contains(k)) fail("radius." + k, "clave desconocida");
                    range(v, 0, 32, "radius." + k);
                });
                case "shadow" -> section(e.getValue(), "shadow").forEach((k, v) -> {
                    if (!k.equals("focusRing")) fail("shadow." + k, "clave desconocida");
                    if (!(v instanceof String s) || !RGBA.matcher(s).matches()) fail("shadow.focusRing", "rgba(r,g,b,a) sin espacios");
                });
                case "layout" -> section(e.getValue(), "layout").forEach((k, v) -> {
                    switch (k) {
                        case "navStyle" -> enumValue(v, NAV, "layout.navStyle");
                        case "density" -> enumValue(v, DENSITY, "layout.density");
                        case "sidebarWidthPx" -> range(v, 200, 320, "layout.sidebarWidthPx");
                        default -> fail("layout." + k, "clave desconocida");
                    }
                });
                case "colorScheme" -> enumValue(e.getValue(), SCHEME, "colorScheme");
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
        if (!(v instanceof Number n)) { fail(path, "entero entre " + min + " y " + max); return; }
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
