package cloud.aulasvirtuales.lms.scorm.internal;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * El origen del aula que va firmado en el token del contenido: de él salen, en el Worker, el {@code frame-ancestors} y la comprobación de
 * {@code postMessage}. Sale del host real de la petición ({@code TrustedProxyResolver.host}), que debe ser {@code host[:puerto]} con
 * {@code [A-Za-z0-9.-]}; cualquier otra cosa es 422 {@code VALIDATION} ({@code field=origin}). Esquema {@code http} solo para
 * {@code localhost}, {@code 127.0.0.1} y {@code *.localhost}; el resto, {@code https}. En minúsculas y sin el puerto por defecto del
 * esquema, como el {@code origin} que informa el navegador.
 */
public final class AulaOrigin {

    private static final Pattern HOST = Pattern.compile("([A-Za-z0-9.-]+)(?::(\\d{1,5}))?");

    private AulaOrigin() { }

    public static String of(String host) {
        Matcher m = host == null ? null : HOST.matcher(host);
        if (m == null || !m.matches()) throw invalid();
        String name = m.group(1).toLowerCase(Locale.ROOT);
        Integer port = m.group(2) == null ? null : Integer.valueOf(m.group(2));
        if (port != null && (port < 1 || port > 65_535)) throw invalid();
        boolean local = name.equals("localhost") || name.equals("127.0.0.1") || name.endsWith(".localhost");
        String scheme = local ? "http" : "https";
        boolean defaultPort = port != null && port == (local ? 80 : 443);
        return scheme + "://" + name + (port == null || defaultPort ? "" : ":" + port);
    }

    private static RuntimeException invalid() {
        return ScormInput.invalid(List.of(new ScormInput.FieldError("origin", "invalid")));
    }
}
