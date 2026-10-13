package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import java.util.Locale;

public final class HostNormalizer {
    private HostNormalizer() { }

    public static String normalize(String rawHost) {
        if (rawHost == null) return "";
        String h = rawHost.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[")) {                       // IPv6 literal
            int end = h.indexOf(']');
            return end > 0 ? h.substring(1, end) : "";
        }
        int colon = h.indexOf(':');
        if (colon >= 0) h = h.substring(0, colon);
        // Un solo recorrido y un solo substring: copiar la cadena por cada punto final sería cuadrático con entrada no acotada.
        int end = h.length();
        while (end > 0 && h.charAt(end - 1) == '.') end--;
        return h.substring(0, end);
    }
}
