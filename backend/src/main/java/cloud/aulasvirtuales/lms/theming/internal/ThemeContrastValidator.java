package cloud.aulasvirtuales.lms.theming.internal;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Class: ThemeContrastValidator
 *
 * WCAG contrast of the color tokens. Twin of {@code frontend/src/lib/theme/contrast.ts}: same pairs, same
 * order, same rounding to 2 decimals (the verdict compares the already-rounded ratio with the minimum).
 */
@Component
public class ThemeContrastValidator {

    public record Violation(String path, String against, double ratio, double min) {
        String key() { return path + "|" + against; }
    }

    private record Pair(String path, String against, double min, boolean mixWithPrimary) { }

    private static final Pattern HEX = Pattern.compile("^#[0-9a-fA-F]{6}$");
    private static final List<String> BG_TEXTO = List.of("app", "surface", "sunken", "elevated", "sidebar");
    private static final List<String> BG_BASE = List.of("app", "surface");
    private static final List<String> STATUS = List.of("success", "info", "warning", "danger", "xp");
    private static final double EPSILON = 0.005;

    private static final List<Pair> PAIRS = buildPairs();

    private static List<Pair> buildPairs() {
        List<Pair> out = new ArrayList<>();
        add(out, List.of("color.fg.primary", "color.fg.default", "color.fg.muted"), bg(BG_TEXTO), 4.5);
        add(out, List.of("color.fg.link", "color.fg.linkHover"), bg(BG_BASE), 4.5);
        add(out, List.of("color.fg.onBrand"), List.of("color.accent.default", "color.accent.hover"), 4.5);
        add(out, List.of("color.fg.onStrong"), List.of("color.fill.strong", "color.fill.strongHover"), 4.5);
        for (String s : STATUS) {
            for (String against : List.of("color.bg.surface", "color.status." + s + "Soft")) {
                out.add(new Pair("color.status." + s, against, 4.5, true));
            }
        }
        add(out, List.of("color.fg.subtle"), bg(BG_BASE), 3);
        add(out, List.of("color.border.focus", "color.accent.default"), bg(BG_BASE), 3);
        return List.copyOf(out);
    }

    private static List<String> bg(List<String> keys) {
        return keys.stream().map(k -> "color.bg." + k).toList();
    }

    private static void add(List<Pair> out, List<String> paths, List<String> against, double min) {
        for (String p : paths) for (String a : against) out.add(new Pair(p, a, min, false));
    }

    /**
     * Function: ratio
     *
     * WCAG contrast ratio between two {@code #RRGGBB} colors, rounded to 2 decimals.
     */
    static double ratio(String a, String b) {
        return Math.round(rawRatio(a, b) * 100) / 100.0;
    }

    /** Unrounded ratio: WCAG does not round, so the threshold is decided with it (rounding is only for display). */
    private static double rawRatio(String a, String b) {
        double la = luminance(a);
        double lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    static boolean meets(String a, String b, double min) {
        return rawRatio(a, b) >= min;
    }

    private static double luminance(String hex) {
        int[] c = channels(hex);
        return 0.2126 * linear(c[0]) + 0.7152 * linear(c[1]) + 0.0722 * linear(c[2]);
    }

    private static double linear(int c) {
        double s = c / 255.0;
        return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    private static int[] channels(String hex) {
        return new int[] {Integer.parseInt(hex.substring(1, 3), 16), Integer.parseInt(hex.substring(3, 5), 16),
                Integer.parseInt(hex.substring(5, 7), 16)};
    }

    /** Linear per-channel mix in sRGB, like {@code color-mix(in srgb, a weightA%, b)}. */
    private static String mix(String a, String b, int weightA) {
        double w = weightA / 100.0;
        int[] ca = channels(a);
        int[] cb = channels(b);
        StringBuilder sb = new StringBuilder("#");
        for (int i = 0; i < 3; i++) sb.append(String.format("%02x", (int) Math.round(ca[i] * w + cb[i] * (1 - w))));
        return sb.toString();
    }

    /** {@code #RRGGBB} value at the path, or {@code null} if it is missing or not a valid hex. */
    private static String read(Map<String, Object> tokens, String path) {
        Object cur = tokens;
        for (String part : path.split("\\.")) {
            if (!(cur instanceof Map<?, ?> m)) return null;
            cur = m.get(part);
        }
        return cur instanceof String s && HEX.matcher(s).matches() ? s : null;
    }

    /**
     * Function: check
     *
     * Pairs below their minimum (at most one per pair), sorted by {@code path} and then {@code against}. The state pairs are
     * evaluated by mixing the color with {@code color.fg.primary} at 55%, like {@code color-mix} in the frontend; tokens that are missing
     * or are not {@code #RRGGBB} are omitted.
     */
    public List<Violation> check(Map<String, Object> tokens) {
        String primary = read(tokens, "color.fg.primary");
        List<Violation> out = new ArrayList<>();
        for (Pair p : PAIRS) {
            String base = read(tokens, p.path());
            String fondo = read(tokens, p.against());
            if (base == null || fondo == null) continue;
            String color = base;
            if (p.mixWithPrimary()) {
                if (primary == null) continue;
                color = mix(base, primary, 55);
            }
            if (!meets(color, fondo, p.min())) out.add(new Violation(p.path(), p.against(), ratio(color, fondo), p.min()));
        }
        out.sort(Comparator.comparing(Violation::path).thenComparing(Violation::against));
        return out;
    }

    /**
     * Function: introduced
     *
     * The violations of {@code after} that were not in {@code before} (same path and background) or whose ratio dropped by more than 0.005.
     */
    public List<Violation> introduced(Map<String, Object> before, Map<String, Object> after) {
        Map<String, Violation> previas = new LinkedHashMap<>();
        check(before).forEach(v -> previas.put(v.key(), v));
        return check(after).stream().filter(v -> {
            Violation prev = previas.get(v.key());
            return prev == null || v.ratio() < prev.ratio() - EPSILON;
        }).toList();
    }

    /**
     * Function: toErrors
     *
     * One error entry per path, with its worst pair: {@code {field, message}}.
     */
    public static List<Map<String, String>> toErrors(List<Violation> violations) {
        Map<String, Violation> peor = new LinkedHashMap<>();
        for (Violation v : violations) peor.merge(v.path(), v, (a, b) -> b.ratio() < a.ratio() ? b : a);
        return peor.values().stream().map(v -> Map.of("field", v.path(), "message", message(v))).toList();
    }

    static String message(Violation v) {
        String ratio = BigDecimal.valueOf(v.ratio()).stripTrailingZeros().toPlainString().replace('.', ',');
        String min = String.format(Locale.ROOT, "%.1f", v.min()).replace('.', ',');
        return "contraste " + ratio + " a 1 sobre " + v.against().replaceFirst("^color\\.", "")
                + " (mínimo " + min + " a 1)";
    }
}
