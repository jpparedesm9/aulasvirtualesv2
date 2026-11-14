package cloud.aulasvirtuales.lms.scorm.internal.pkg;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.regex.Pattern;

/** Rutas de inicio de un paquete: {@code xml:base} + {@code href} dentro de la raíz, y {@code parameters} según IMS CP. */
public final class LaunchPaths {

    /** Un esquema ({@code http:}, {@code javascript:}, {@code C:}…). */
    private static final Pattern SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:");

    private LaunchPaths() { }

    /**
     * Une {@code href} con los {@code parameters} del ítem como pide IMS CP (buenas prácticas de {@code parameters}): se ignoran los
     * {@code ?} y {@code &} iniciales; uno que empieza por {@code #} se añade si {@code href} no trae ya fragmento (si lo trae, se
     * ignora); si no, va como consulta, con {@code &} si {@code href} ya tiene {@code ?}, y siempre antes del fragmento.
     */
    public static String join(String href, String parameters) {
        if (parameters == null) return href;
        String p = parameters.strip();
        int i = 0;
        while (i < p.length() && (p.charAt(i) == '?' || p.charAt(i) == '&')) i++;
        p = p.substring(i);
        if (p.isEmpty()) return href;
        int hash = href.indexOf('#');
        if (p.charAt(0) == '#') return hash >= 0 ? href : href + p;
        String base = hash >= 0 ? href.substring(0, hash) : href;
        String fragment = hash >= 0 ? href.substring(hash) : "";
        return base + (base.indexOf('?') >= 0 ? '&' : '?') + p + fragment;
    }

    /**
     * Une las bases ({@code xml:base} del manifiesto, de {@code <resources>} y del recurso) y el {@code href} (la última parte), con
     * {@code \} como {@code /}, y resuelve {@code .} y {@code ..}. Cada base cuenta como carpeta aunque no termine en {@code /}. La
     * {@code ?consulta} y el {@code #fragmento} de la última parte se conservan. Vacío si sale de la raíz o no queda ruta. Las partes
     * absolutas ({@link #isAbsolute}) se comprueban antes: aquí no se tratan.
     */
    public static Optional<String> resolve(String... parts) {
        Deque<String> segments = new ArrayDeque<>();
        String suffix = "";
        for (int k = 0; k < parts.length; k++) {
            String part = parts[k];
            if (part == null) continue;
            part = part.strip().replace('\\', '/');
            if (k == parts.length - 1) {
                int cut = firstOf(part, '?', '#');
                if (cut >= 0) {
                    suffix = part.substring(cut);
                    part = part.substring(0, cut);
                }
            }
            for (String s : part.split("/", -1)) {
                if (s.isEmpty() || s.equals(".")) continue;
                if (s.equals("..")) {
                    if (segments.isEmpty()) return Optional.empty();
                    segments.removeLast();
                } else {
                    segments.addLast(s);
                }
            }
        }
        if (segments.isEmpty()) return Optional.empty();
        return Optional.of(String.join("/", segments) + suffix);
    }

    /** La ruta sin {@code ?consulta} ni {@code #fragmento}: lo que tiene que existir en el {@code .zip}. */
    public static String pathOf(String href) {
        int cut = firstOf(href, '?', '#');
        return cut >= 0 ? href.substring(0, cut) : href;
    }

    /** Una referencia que no es relativa al paquete: con esquema ({@code http:}, {@code C:}…) o que empieza por {@code /}. */
    public static boolean isAbsolute(String ref) {
        String r = ref.strip().replace('\\', '/');
        return r.startsWith("/") || SCHEME.matcher(r).find();
    }

    private static int firstOf(String s, char a, char b) {
        int i = s.indexOf(a);
        int j = s.indexOf(b);
        if (i < 0) return j;
        if (j < 0) return i;
        return Math.min(i, j);
    }
}
