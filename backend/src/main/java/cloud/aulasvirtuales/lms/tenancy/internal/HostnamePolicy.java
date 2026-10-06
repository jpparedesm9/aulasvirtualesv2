package cloud.aulasvirtuales.lms.tenancy.internal;

import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Validación sintáctica RFC 1123 de un hostname ya normalizado (minúsculas, sin puerto ni punto final). */
@Component
public class HostnamePolicy {

    private static final Pattern LABEL = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$");
    private static final Pattern ALL_DIGITS = Pattern.compile("^[0-9]+$");

    public boolean isValid(String hostname) {
        if (hostname == null || hostname.isEmpty() || hostname.length() > 253) return false;
        String[] labels = hostname.split("\\.", -1);
        if (labels.length < 2) return false;
        for (String label : labels) {
            if (!LABEL.matcher(label).matches()) return false;
        }
        return !ALL_DIGITS.matcher(labels[labels.length - 1]).matches();
    }
}
