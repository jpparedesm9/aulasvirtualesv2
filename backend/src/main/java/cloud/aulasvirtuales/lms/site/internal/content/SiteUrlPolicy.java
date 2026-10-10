package cloud.aulasvirtuales.lms.site.internal.content;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Política de URLs de la portada y de los textos con enlaces (también para el mensaje de mantenimiento): solo {@code https://host...}
 * o una ruta relativa interna que empiece por una única {@code /}, de hasta {@value #MAX_URL_LENGTH} caracteres.
 *
 * <p>El esquema {@code https} se acepta sin distinguir mayúsculas (RFC 3986: los esquemas no distinguen caso); cualquier otro
 * esquema ({@code http}, {@code javascript}, {@code data}...) se rechaza en cualquier capitalización porque no cumple el prefijo.
 *
 * <p>El escáner de Markdown es lineal y no usa expresiones regulares sobre el texto del usuario (evita el backtracking catastrófico):
 * cada candidato se examina hasta {@value #MAX_URL_LENGTH} caracteres como máximo. Es deliberadamente conservador: un destino con
 * {@code &} o {@code \} (entidades o escapes que un renderizador puede decodificar a otra cosa, p. ej. {@code /&#47;evil.example})
 * se considera inseguro, como uno sin terminar o demasiado largo.
 */
public final class SiteUrlPolicy {

    public static final int MAX_URL_LENGTH = 2048;
    private static final String HTTPS = "https://";

    public static final String UNSUPPORTED_REFERENCE_DEFINITION = "]: (reference definitions are not supported)";
    public static final String UNSUPPORTED_REFERENCE_LINK = "][ (reference-style links are not supported)";
    public static final String UNSUPPORTED_RAW_HTML = "< (raw HTML is not supported)";

    private SiteUrlPolicy() {}

    public static boolean isSafeUrl(String url) {
        if (url == null || url.isEmpty() || url.length() > MAX_URL_LENGTH) return false;
        for (int i = 0; i < url.length(); i++) {
            if (isControlOrSpace(url.charAt(i)) || url.charAt(i) == '\\') return false;
        }
        if (url.charAt(0) == '/') return url.length() == 1 || url.charAt(1) != '/';
        if (url.length() <= HTTPS.length() || !startsWithHttps(url)) return false;
        String rest = url.substring(HTTPS.length());
        int end = rest.length();
        for (char sep : new char[] {'/', '?', '#'}) {
            int idx = rest.indexOf(sep);
            if (idx >= 0 && idx < end) end = idx;
        }
        return validAuthority(rest.substring(0, end));
    }

    /** Compara el esquema en minúsculas ASCII (sin plegado Unicode: «\u017f» o «\u0130» no equivalen a «s» o «i»). */
    private static boolean startsWithHttps(String url) {
        for (int i = 0; i < HTTPS.length(); i++) {
            char c = url.charAt(i);
            if (c >= 'A' && c <= 'Z') c += 'a' - 'A';
            if (c != HTTPS.charAt(i)) return false;
        }
        return true;
    }

    /** {@code host[:puerto]}: etiquetas alfanuméricas con guiones internos separadas por puntos (sin vacías) y puerto 1-65535. */
    private static boolean validAuthority(String authority) {
        String host = authority;
        int colon = authority.indexOf(':');
        if (colon >= 0) {
            host = authority.substring(0, colon);
            String port = authority.substring(colon + 1);
            if (port.isEmpty() || port.length() > 5) return false;
            int n = 0;
            for (int i = 0; i < port.length(); i++) {
                char c = port.charAt(i);
                if (c < '0' || c > '9') return false;
                n = n * 10 + (c - '0');
            }
            if (n < 1 || n > 65535) return false;
        }
        if (host.isEmpty() || host.length() > 253) return false;
        int labelStart = 0;
        for (int i = 0; i <= host.length(); i++) {
            if (i == host.length() || host.charAt(i) == '.') {
                int len = i - labelStart;
                if (len == 0 || len > 63 || host.charAt(labelStart) == '-' || host.charAt(i - 1) == '-') return false;
                labelStart = i + 1;
            } else {
                char c = host.charAt(i);
                boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-';
                if (!ok) return false;
            }
        }
        return true;
    }

    private static boolean isControlOrSpace(char c) {
        return c <= 0x20 || (c >= 0x7f && c <= 0x9f) || Character.isWhitespace(c) || Character.isSpaceChar(c)
                || Character.getType(c) == Character.CONTROL || Character.getType(c) == Character.FORMAT;
    }

    // ---- Markdown ----

    /**
     * Destinos de los enlaces Markdown que no son seguros: enlaces en línea {@code [t](u)} (también imágenes y anidados),
     * definiciones de referencia {@code [id]: u} (con cualquier prefijo de cita o lista) y autoenlaces {@code <esquema:...>}.
     * No lanza nunca; devuelve la lista sin repetidos y en orden de aparición por pasada.
     */
    public static List<String> unsafeMarkdownLinks(String markdown) {
        if (markdown == null || markdown.isEmpty()) return new ArrayList<>();
        Set<String> bad = new LinkedHashSet<>();
        scanUnsupported(markdown, bad);
        scanInline(markdown, bad);
        scanReferenceDefinitions(markdown, bad);
        scanAutolinks(markdown, bad);
        return new ArrayList<>(bad);
    }

    /**
     * Falla cerrado ante lo que el renderizador no admite (solo enlaces en línea, negrita, cursiva y listas): definiciones de
     * referencia ({@code ]:}, con la etiqueta en varias líneas o con cualquier prefijo), uso por referencia ({@code ][}) y HTML crudo
     * ({@code <} seguido de letra, {@code /}, {@code !} o {@code ?}). Un {@code <} suelto o seguido de espacio/dígito se tolera.
     */
    private static void scanUnsupported(String s, Set<String> bad) {
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (c == ']' && i + 1 < n) {
                char next = s.charAt(i + 1);
                if (next == ':') bad.add(UNSUPPORTED_REFERENCE_DEFINITION);
                else if (next == '[') bad.add(UNSUPPORTED_REFERENCE_LINK);
            } else if (c == '<' && i + 1 < n) {
                char next = s.charAt(i + 1);
                if (isAsciiLetter(next) || next == '/' || next == '!' || next == '?') bad.add(UNSUPPORTED_RAW_HTML);
            }
        }
    }

    private static boolean safeDestination(String dest) {
        if (dest.indexOf('&') >= 0 || dest.indexOf('\\') >= 0) return false;
        return isSafeUrl(dest);
    }

    private static void check(String dest, Set<String> bad) {
        if (!safeDestination(dest)) bad.add(dest.length() > 80 ? dest.substring(0, 80) : dest);
    }

    /** Cada {@code ](}: toma el contenido hasta el {@code )} que cierra (contando paréntesis) con tope de longitud. */
    private static void scanInline(String s, Set<String> bad) {
        int n = s.length();
        for (int i = 0; i + 1 < n; i++) {
            if (s.charAt(i) != ']' || s.charAt(i + 1) != '(') continue;
            int start = i + 2;
            int limit = Math.min(n, start + MAX_URL_LENGTH + 1);
            int depth = 1;
            int end = -1;
            for (int j = start; j < limit; j++) {
                char c = s.charAt(j);
                if (c == '\\') { j++; continue; }
                if (c == '(') depth++;
                else if (c == ')' && --depth == 0) { end = j; break; }
            }
            if (end < 0 || end - start > MAX_URL_LENGTH) {
                bad.add("unterminated or too long link destination");
                continue;
            }
            check(destinationOf(s, start, end), bad);
        }
    }

    /** Destino al inicio de {@code s[from, to)}: tras espacios, {@code <...>} o hasta el primer espacio (el título se ignora). */
    private static String destinationOf(String s, int from, int to) {
        int i = from;
        while (i < to && isLinkSpace(s.charAt(i))) i++;
        if (i < to && s.charAt(i) == '<') {
            int close = s.indexOf('>', i + 1);
            return close >= 0 && close < to ? s.substring(i + 1, close) : s.substring(i + 1, to);
        }
        int e = i;
        while (e < to && !isLinkSpace(s.charAt(e))) e++;
        return s.substring(i, e);
    }

    private static boolean isLinkSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    /** Líneas {@code [etiqueta]: destino} tras quitar prefijos de cita, lista y espacios de cualquier profundidad. */
    private static void scanReferenceDefinitions(String s, Set<String> bad) {
        int n = s.length();
        int lineStart = 0;
        while (lineStart <= n) {
            int lineEnd = lineStart;
            while (lineEnd < n && s.charAt(lineEnd) != '\n' && s.charAt(lineEnd) != '\r') lineEnd++;
            int p = skipBlockPrefixes(s, lineStart, lineEnd);
            if (p < lineEnd && s.charAt(p) == '[') referenceDefinition(s, p, lineEnd, bad);
            lineStart = lineEnd + 1;
        }
    }

    private static int skipBlockPrefixes(String s, int p, int end) {
        while (p < end) {
            char c = s.charAt(p);
            if (c == ' ' || c == '\t' || c == '>') { p++; continue; }
            if ((c == '-' || c == '*' || c == '+') && (p + 1 >= end || s.charAt(p + 1) == ' ' || s.charAt(p + 1) == '\t')) { p++; continue; }
            if (c >= '0' && c <= '9') {
                int q = p;
                while (q < end && s.charAt(q) >= '0' && s.charAt(q) <= '9' && q - p < 10) q++;
                if (q < end && (s.charAt(q) == '.' || s.charAt(q) == ')') && (q + 1 >= end || s.charAt(q + 1) == ' ' || s.charAt(q + 1) == '\t')) {
                    p = q + 1;
                    continue;
                }
            }
            break;
        }
        return p;
    }

    private static void referenceDefinition(String s, int open, int lineEnd, Set<String> bad) {
        int limit = Math.min(lineEnd, open + MAX_URL_LENGTH);
        int close = -1;
        for (int j = open + 1; j < limit; j++) {
            char c = s.charAt(j);
            if (c == '\\') { j++; continue; }
            if (c == ']') { close = j; break; }
        }
        if (close < 0 || close + 1 >= s.length() || s.charAt(close + 1) != ':') return;
        int start = close + 2;
        int n = s.length();
        int limitDest = Math.min(n, start + MAX_URL_LENGTH + 1);
        int i = start;
        while (i < limitDest && isLinkSpace(s.charAt(i))) i++; // el destino puede ir en la línea siguiente
        if (i >= limitDest) {
            if (i - start > MAX_URL_LENGTH) bad.add("unterminated or too long link destination");
            return; // definición vacía: no hay destino que renderizar
        }
        int e = i;
        if (s.charAt(i) == '<') {
            e = i + 1;
            while (e < limitDest && s.charAt(e) != '>' && s.charAt(e) != '\n') e++;
            check(s.substring(i + 1, Math.min(e, limitDest)), bad);
        } else {
            while (e < limitDest && !isLinkSpace(s.charAt(e))) e++;
            if (e - i > MAX_URL_LENGTH) bad.add("unterminated or too long link destination");
            else check(s.substring(i, e), bad);
        }
    }

    /** {@code <esquema:...>} sin espacios: autoenlace; si el esquema no es {@code https} (o el destino no es seguro) se informa. */
    private static void scanAutolinks(String s, Set<String> bad) {
        int n = s.length();
        for (int i = 0; i < n; i++) {
            if (s.charAt(i) != '<') continue;
            int j = i + 1;
            if (j >= n || !isAsciiLetter(s.charAt(j))) continue;
            int limit = Math.min(n, j + MAX_URL_LENGTH + 1);
            boolean scheme = true;
            boolean hasColon = false;
            while (j < limit) {
                char c = s.charAt(j);
                if (c == '>' || c == '<' || isLinkSpace(c) || c <= 0x20) break;
                if (c == ':') hasColon = true;
                else if (scheme && !hasColon && !(isAsciiLetter(c) || (c >= '0' && c <= '9') || c == '+' || c == '.' || c == '-')) scheme = false;
                j++;
            }
            if (j < limit && s.charAt(j) == '>' && hasColon && scheme) check(s.substring(i + 1, j), bad);
        }
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }
}
