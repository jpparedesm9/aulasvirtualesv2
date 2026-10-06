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
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        return h;
    }
}
