package cloud.aulasvirtuales.lms.site.internal.content;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Política de URLs de la portada y de los textos con enlaces (también para el mensaje de mantenimiento): solo {@code https://host...}
 * o una ruta relativa interna que empiece por una única {@code /}.
 *
 * <p>El esquema {@code https} se acepta sin distinguir mayúsculas (RFC 3986: los esquemas no distinguen caso); cualquier otro
 * esquema ({@code http}, {@code javascript}, {@code data}...) se rechaza en cualquier capitalización porque no cumple el prefijo.
 */
public final class SiteUrlPolicy {

    private static final String HTTPS = "https://";
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?(?::\\d{1,5})?");
    /** {@code [texto](url "título")} e imágenes {@code ![alt](url)}; admite {@code <url>} y espacios alrededor. */
    private static final Pattern INLINE_LINK = Pattern.compile("!?\\[[^\\]]*\\]\\(\\s*(<[^>]*>|[^)\\s]*)[^)]*\\)");
    /** Definición de referencia {@code [id]: url}. */
    private static final Pattern REFERENCE = Pattern.compile("(?m)^[ ]{0,3}\\[[^\\]]+\\]:[ \\t]*(<[^>]*>|\\S*)");
    /** Autoenlace {@code <esquema:...>}. */
    private static final Pattern AUTOLINK = Pattern.compile("<([A-Za-z][A-Za-z0-9+.-]*:[^>\\s]*)>");

    private SiteUrlPolicy() {}

    public static boolean isSafeUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c <= 0x20 || (c >= 0x7f && c <= 0x9f) || c == '\\' || Character.isWhitespace(c) || Character.isSpaceChar(c)
                    || Character.getType(c) == Character.CONTROL || Character.getType(c) == Character.FORMAT) {
                return false;
            }
        }
        if (url.charAt(0) == '/') return url.length() == 1 || url.charAt(1) != '/';
        if (url.length() <= HTTPS.length() || !url.regionMatches(true, 0, HTTPS, 0, HTTPS.length())) return false;
        String rest = url.substring(HTTPS.length());
        int end = rest.length();
        for (char sep : new char[] {'/', '?', '#'}) {
            int idx = rest.indexOf(sep);
            if (idx >= 0 && idx < end) end = idx;
        }
        return HOST.matcher(rest.substring(0, end)).matches();
    }

    /** URLs de los enlaces Markdown ({@code [t](u)}, imágenes, referencias y autoenlaces) que no son seguras. */
    public static List<String> unsafeMarkdownLinks(String markdown) {
        List<String> bad = new ArrayList<>();
        if (markdown == null || markdown.isEmpty()) return bad;
        collect(INLINE_LINK.matcher(markdown), bad, true);
        collect(REFERENCE.matcher(markdown), bad, true);
        // los autoenlaces con esquema solo se informan si no son seguros; un <https://ok> es válido
        Matcher auto = AUTOLINK.matcher(markdown);
        while (auto.find()) {
            if (!isSafeUrl(auto.group(1)) && !bad.contains(auto.group(1))) bad.add(auto.group(1));
        }
        return bad;
    }

    private static void collect(Matcher m, List<String> bad, boolean unwrap) {
        while (m.find()) {
            String url = m.group(1);
            if (unwrap && url.length() >= 2 && url.startsWith("<") && url.endsWith(">")) url = url.substring(1, url.length() - 1);
            if (!isSafeUrl(url)) bad.add(url);
        }
    }
}
