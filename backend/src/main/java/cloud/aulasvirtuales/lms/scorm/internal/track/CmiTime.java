package cloud.aulasvirtuales.lms.scorm.internal.track;

import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScormVersion;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Tiempos de CMI: 1.2 {@code HHHH:MM:SS(.SS)} y 2004 ISO 8601 {@code P[nD]T[nH][nM][n(.n)S]}. */
public final class CmiTime {

    private static final Pattern V12 = Pattern.compile("(\\d+):(\\d{1,2}):(\\d{1,2})(?:\\.\\d+)?");
    private static final Pattern V2004 = Pattern.compile("P(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)(?:\\.\\d+)?S)?)?");

    private CmiTime() { }

    /** Segundos (truncados); {@code -1} si el valor falta, es ilegible o tiene componentes negativos. */
    public static long parse(ScormVersion v, String value) {
        if (value == null || value.isBlank()) return -1;
        String s = value.trim();
        try {
            if (v == ScormVersion.V12) {
                Matcher m = V12.matcher(s);
                if (!m.matches()) return -1;
                return Math.addExact(Math.addExact(Math.multiplyExact(Long.parseLong(m.group(1)), 3600L),
                        Math.multiplyExact(Long.parseLong(m.group(2)), 60L)), Long.parseLong(m.group(3)));
            }
            Matcher m = V2004.matcher(s);
            if (!m.matches() || s.endsWith("T")) return -1;
            boolean any = false;
            long total = 0;
            long[] unit = {86400, 3600, 60, 1};
            for (int i = 0; i < 4; i++) {
                String g = m.group(i + 1);
                if (g != null) { any = true; total = Math.addExact(total, Math.multiplyExact(Long.parseLong(g), unit[i])); }
            }
            return any ? total : -1;
        } catch (NumberFormatException | ArithmeticException e) {
            return -1;
        }
    }

    /** 1.2 {@code HHHH:MM:SS}; 2004 {@code PT#H#M#S} (las horas se acumulan, sin días; cero es {@code PT0S}). */
    public static String format(ScormVersion v, long seconds) {
        long t = Math.max(0, seconds);
        long h = t / 3600, m = t % 3600 / 60, s = t % 60;
        if (v == ScormVersion.V12) return String.format(java.util.Locale.ROOT, "%04d:%02d:%02d", h, m, s);
        if (t == 0) return "PT0S";
        return "PT" + (h > 0 ? h + "H" : "") + (m > 0 ? m + "M" : "") + (s > 0 ? s + "S" : "");
    }
}
