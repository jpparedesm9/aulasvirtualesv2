package cloud.aulasvirtuales.lms.scorm.internal.pkg;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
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

    /**
     * <b>Contrato único de {@code %XX} (R15)</b>, el mismo que aplica el Worker de contenido a la ruta pedida antes de armar la clave
     * de R2: un {@code href} tiene inicio solo si el resultado está entre los archivos del paquete ({@link ZipItem#path}).
     *
     * <ol>
     *   <li>Entrada: la ruta relativa a la raíz del paquete, sin {@code ?consulta} ni {@code #fragmento} ({@link #pathOf}).</li>
     *   <li>Se parte por {@code /} y cada segmento se decodifica <b>una sola vez</b>: {@code %XX} (dos dígitos hexadecimales ASCII,
     *       {@code [0-9A-Fa-f]}) es un byte; {@code +} es un {@code +}, no un espacio; un {@code %} sin dos dígitos detrás invalida
     *       la ruta. Los demás caracteres valen sus bytes UTF-8.</li>
     *   <li>Los bytes de cada segmento tienen que ser UTF-8 válido (estricto); si no, la ruta no vale.</li>
     *   <li>Ya decodificado, un segmento vacío, {@code .}, {@code ..}, o con {@code /} o {@code \} (de {@code %2F}/{@code %5C}) o con
     *       un carácter de control (U+0000–U+001F, U+007F–U+009F) invalida la ruta.</li>
     *   <li>El resultado se normaliza a Unicode NFC, como las rutas del {@code .zip}.</li>
     * </ol>
     * Una ruta sin {@code %} se decodifica a sí misma (con las mismas comprobaciones y NFC). Un archivo que se llama literalmente
     * {@code a%20b.html} se pide como {@code a%2520b.html}.
     *
     * @return la ruta decodificada, o vacío si no vale
     */
    public static Optional<String> decodeStrict(String path) {
        if (path == null || path.isEmpty()) return Optional.empty();
        StringBuilder out = new StringBuilder(path.length());
        for (String segment : path.split("/", -1)) {
            String decoded = decodeSegment(segment);
            if (decoded == null || decoded.isEmpty() || decoded.equals(".") || decoded.equals("..")) return Optional.empty();
            for (int i = 0; i < decoded.length(); i++) {
                char c = decoded.charAt(i);
                if (c == '/' || c == '\\' || c < 0x20 || (c >= 0x7f && c <= 0x9f)) return Optional.empty();
            }
            if (!out.isEmpty()) out.append('/');
            out.append(decoded);
        }
        return Optional.of(Normalizer.normalize(out, Normalizer.Form.NFC));
    }

    private static String decodeSegment(String segment) {
        if (segment.indexOf('%') < 0) return segment;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(segment.length());
        for (int i = 0; i < segment.length(); ) {
            int cp = segment.codePointAt(i);
            if (cp == '%') {
                if (i + 2 >= segment.length()) return null;
                int hi = hex(segment.charAt(i + 1));
                int lo = hex(segment.charAt(i + 2));
                if (hi < 0 || lo < 0) return null;
                bytes.write(hi * 16 + lo);
                i += 3;
            } else {
                bytes.writeBytes(Character.toString(cp).getBytes(StandardCharsets.UTF_8));
                i += Character.charCount(cp);
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /** El valor de un dígito hexadecimal ASCII ({@code [0-9A-Fa-f]}), o -1: {@code Character.digit} aceptaría dígitos Unicode (R15). */
    private static int hex(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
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
