package cloud.aulasvirtuales.lms.quiz.internal.importing;

import cloud.aulasvirtuales.lms.quiz.internal.QuestionImages;
import cloud.aulasvirtuales.lms.shared.markdown.SafeUrlPolicy;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * El HTML de Moodle al Markdown restringido de la plataforma (el de {@code frontend/src/lib/site/markdown.tsx}): párrafos, saltos de
 * línea, {@code **negrita**}, {@code *cursiva*}, listas con {@code -} y enlaces {@code https} que el frontend admite. Cada {@code <img>} de
 * {@code @@PLUGINFILE@@} se recoge por su nombre para guardarla como imagen de la pregunta. El resto de etiquetas queda como su texto
 * (y la conversión se marca {@code simplified}); {@code script} y {@code style} se descartan con su contenido. Las entidades HTML se
 * decodifican. Analizador tolerante escrito a mano, lineal y sin dependencias: un {@code <} que no abre una etiqueta es texto.
 */
public final class HtmlToMarkdown {

    /** Markdown resultante, nombres de las imágenes {@code @@PLUGINFILE@@} en orden (sin repetir) y si algo se perdió. */
    public record Result(String markdown, List<String> images, boolean simplified) { }

    private static final String PLUGINFILE = "@@PLUGINFILE@@/";
    /** Imágenes que se recogen: una más que las que admite la pregunta basta para saber que sobran (y marcarla simplificada). */
    private static final int MAX_IMAGES = QuestionImages.MAX + 1;
    /** Una entidad con nombre o numérica cabe en esto (entre {@code &} y {@code ;}): la búsqueda del {@code ;} no pasa de aquí. */
    private static final int MAX_ENTITY = 32;
    /** Tope de marcadores abiertos a la vez: más allá se pierde el formato (y la conversión sigue siendo lineal). */
    private static final int MAX_OPEN = 64;

    /** Etiquetas que se convierten (o que no aportan formato) sin marcar la pregunta como simplificada. */
    private static final Set<String> KNOWN = Set.of("p", "br", "strong", "b", "em", "i", "ul", "ol", "li", "a", "img", "div", "span",
            "html", "body");
    private static final Set<String> BLOCKS = Set.of("p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "table",
            "thead", "tbody", "tfoot", "tr", "hr", "section", "article", "header", "footer", "figure", "figcaption", "address", "dl",
            "dt", "dd", "center", "fieldset", "form", "details", "summary", "caption", "main", "nav", "aside");
    private static final Set<String> CELLS = Set.of("td", "th");
    /** Su contenido no es texto: se descarta entero. */
    private static final Set<String> RAW = Set.of("script", "style", "head", "title", "textarea", "noscript", "template");

    private HtmlToMarkdown() { }

    /** Enunciado o retroalimentación en HTML a Markdown. */
    public static Result convert(String html) {
        return new Converter(false).run(html == null ? "" : html);
    }

    /** Texto plano de una opción (sin formato ni imágenes): perder formato o imágenes la marca {@code simplified}. */
    public static Result plain(String html) {
        return new Converter(true).run(html == null ? "" : html);
    }

    /**
     * Según el formato de origen de Moodle: {@code markdown} pasa al subconjunto de la plataforma ({@link MarkdownSource});
     * {@code plain_text}/{@code plain} es texto literal: se conservan sus líneas y párrafos, con los espacios juntados;
     * {@code moodle_auto_format}/{@code moodle} convierte antes los saltos de línea en {@code <br>}; el resto se trata como HTML.
     */
    public static Result fromFormat(String text, String format) {
        String raw = text == null ? "" : text;
        String f = format == null ? "" : format.strip().toLowerCase(Locale.ROOT);
        return switch (f) {
            case "markdown" -> MarkdownSource.convert(raw, false);
            case "plain_text", "plain" -> new Result(plainText(raw), List.of(), false);
            case "moodle_auto_format", "moodle" -> convert(raw.replace("\r\n", "\n").replace('\r', '\n').replace("\n", "<br>"));
            default -> convert(raw);
        };
    }

    /**
     * Opción en el formato de origen: el texto plano, tal cual con los espacios juntados; el Markdown, sin su formato (perderlo la marca
     * {@code simplified}); el resto, {@link #plain}.
     */
    public static Result plainFromFormat(String text, String format) {
        String f = format == null ? "" : format.strip().toLowerCase(Locale.ROOT);
        if (f.equals("markdown")) return MarkdownSource.convert(text == null ? "" : text, true);
        if (f.equals("plain_text") || f.equals("plain")) return new Result(collapse(text == null ? "" : text).strip(), List.of(), false);
        return plain(text);
    }

    /** Texto plano: cada línea con los espacios juntados y recortada; las líneas en blanco separan párrafos (una sola entre ellos). */
    private static String plainText(String raw) {
        List<String> paragraphs = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        for (String line : raw.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
            String t = collapse(line).strip();
            if (!t.isEmpty()) {
                lines.add(t);
            } else if (!lines.isEmpty()) {
                paragraphs.add(String.join("\n", lines));
                lines.clear();
            }
        }
        if (!lines.isEmpty()) paragraphs.add(String.join("\n", lines));
        return String.join("\n\n", paragraphs);
    }

    /**
     * El Markdown de Moodle (Markdown Extra) al subconjunto de la plataforma: párrafos (las líneas seguidas se unen con un espacio;
     * dos espacios o {@code \\} al final son un salto), {@code **negrita**} y {@code __negrita__}, {@code *cursiva*} y
     * {@code _cursiva_}, listas ({@code *}, {@code +}, {@code -} y numeradas, que pasan a {@code -}) y enlaces {@code https} seguros.
     * Lo que la plataforma no tiene se convierte en texto y marca {@code simplified}: títulos (en negrita), citas, código, imágenes
     * (su texto alternativo), separadores, énfasis triple. Los escapes ({@code \\*}) dejan el carácter. Con {@code plain} (opciones)
     * se quita además todo el formato. Expresiones sin retroceso costoso: cada clase negada se detiene en su delimitador.
     */
    private static final class MarkdownSource {

        private static final Pattern ESCAPE = Pattern.compile("\\\\([\\\\`*_{}\\[\\]()#+\\-.!|>~])");
        private static final Pattern CODE = Pattern.compile("`([^`\\n]+)`");
        private static final Pattern IMAGE = Pattern.compile("!\\[([^\\[\\]\\n]*)]\\(([^()\\n]*)\\)");
        private static final Pattern LINK = Pattern.compile("\\[([^\\[\\]\\n]+)]\\(([^()\\s]+)(?:\\s+\"[^\"\\n]*\")?\\)");
        private static final Pattern TRIPLE = Pattern.compile("(?:\\*\\*\\*|___)(?!\\s)([^*_\\n]+?)(?:\\*\\*\\*|___)");
        private static final Pattern STRONG_UNDERSCORE = Pattern.compile("__(?!\\s)([^_\\n]+?)__");
        private static final Pattern EM_UNDERSCORE = Pattern.compile("(?<![\\p{L}\\p{N}_*])_(?![\\s_])([^_\\n]*?[^\\s_])?_(?![\\p{L}\\p{N}_])");
        private static final Pattern STRONG = Pattern.compile("\\*\\*([^*\\n]+)\\*\\*");
        private static final Pattern EM = Pattern.compile("\\*([^*\\n]+)\\*");
        private static final Pattern HEADING = Pattern.compile("#{1,6}\\s+(.*?)(?:\\s+#+)?");
        private static final Pattern BULLET = Pattern.compile("[*+-]\\s++(.*)", Pattern.DOTALL);   // posesivo y DOTALL: sin retroceso cuadrático ante \r, U+0085 o U+2028
        private static final Pattern NUMBERED = Pattern.compile("\\d{1,9}[.)]\\s++(.*)", Pattern.DOTALL);
        private static final Pattern RULE = Pattern.compile("(?:\\*\\s*){3,}|(?:-\\s*){3,}|(?:_\\s*){3,}");
        private static final Pattern SETEXT = Pattern.compile("=+|-+");
        /** Base de la zona de uso privado donde se aparcan los caracteres que no deben leerse como marcas (escapes, código, URLs). */
        private static final char PARK = '\uE000';
        private static final String PARKABLE = "\\`*_{}[]()#+-.!|>~";
        private static final Pattern PARKED = Pattern.compile("[\uE000-\uE011]");

        private final boolean plain;
        private final List<String> blocks = new ArrayList<>();
        private final List<String> para = new ArrayList<>();
        private final List<String> items = new ArrayList<>();
        private boolean simplified;
        private boolean hardBreak;

        private MarkdownSource(boolean plain) { this.plain = plain; }

        static Result convert(String md, boolean plain) {
            MarkdownSource m = new MarkdownSource(plain);
            String out = m.run(md);
            return new Result(plain ? collapse(out.replace('\n', ' ')).strip() : out, List.of(), m.simplified);
        }

        private String run(String md) {
            for (String line : md.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
                String t = line.strip();
                if (t.startsWith("```") || t.startsWith("~~~")) {
                    simplified = true;            // el bloque de código queda como texto
                    continue;
                }
                if (t.isEmpty()) {
                    flushPara();
                    flushList();
                    continue;
                }
                if (!para.isEmpty() && SETEXT.matcher(t).matches()) {
                    heading(String.join(" ", para));
                    para.clear();
                    continue;
                }
                if (RULE.matcher(t).matches()) {
                    simplified = true;
                    flushPara();
                    flushList();
                    continue;
                }
                Matcher h = HEADING.matcher(collapse(t));   // un solo espacio entre palabras: sin retroceso en las rachas de espacios
                if (h.matches()) {
                    flushPara();
                    flushList();
                    heading(h.group(1));
                    continue;
                }
                if (t.startsWith(">")) {
                    simplified = true;
                    int k = 0;
                    while (k < t.length() && (t.charAt(k) == '>' || t.charAt(k) == ' ')) k++;
                    t = t.substring(k);
                    if (t.isEmpty()) continue;
                }
                Matcher b = BULLET.matcher(t);
                Matcher n = NUMBERED.matcher(t);
                if (b.matches() || n.matches()) {
                    if (n.matches() && !b.matches()) simplified = true;
                    flushPara();
                    items.add(b.matches() ? b.group(1) : n.group(1));
                } else if (!items.isEmpty() && !line.isEmpty() && Character.isWhitespace(line.charAt(0))) {
                    items.set(items.size() - 1, items.getLast() + " " + t);     // continuación del elemento
                } else {
                    flushList();
                    boolean hard = line.endsWith("  ") || t.endsWith("\\");
                    if (t.endsWith("\\") && !t.endsWith("\\\\")) t = t.substring(0, t.length() - 1).strip();
                    para.add(t + (hard ? "\n" : ""));
                }
            }
            flushPara();
            flushList();
            return String.join("\n\n", blocks);
        }

        private void heading(String text) {
            simplified = true;
            String inner = strip(inline(text));
            if (inner.isEmpty()) return;
            blocks.add(plain ? inner : "**" + inner + "**");
        }

        private void flushPara() {
            if (para.isEmpty()) return;
            StringBuilder joined = new StringBuilder();
            for (String p : para) {
                if (!joined.isEmpty() && joined.charAt(joined.length() - 1) != '\n') joined.append(' ');
                joined.append(p);
            }
            para.clear();
            List<String> lines = new ArrayList<>();
            for (String l : inline(joined.toString()).split("\n", -1)) {
                String c = collapse(l).strip();
                if (!c.isEmpty()) lines.add(c);
            }
            if (!lines.isEmpty()) blocks.add(String.join("\n", lines));
        }

        private void flushList() {
            if (items.isEmpty()) return;
            List<String> out = new ArrayList<>();
            for (String i : items) {
                String c = collapse(inline(i)).strip();
                if (!c.isEmpty()) out.add(c);
            }
            items.clear();
            if (!out.isEmpty()) blocks.add(plain ? String.join(" ", out) : "- " + String.join("\n- ", out));
        }

        /** Las marcas en línea de un párrafo o elemento. */
        private String inline(String text) {
            text = PARKED.matcher(text).replaceAll("");   // los de la zona de aparcamiento que traiga el archivo se quitan: nunca se vuelven marcas
            String s = replace(ESCAPE, text, m -> park(m.group(1)), false);
            s = replace(CODE, s, m -> park(m.group(1)), true);
            s = replace(IMAGE, s, m -> m.group(1), true);
            s = replace(LINK, s, m -> {
                String href = plain ? null : safeHref(m.group(2));
                if (href == null) {
                    simplified = true;
                    return m.group(1);
                }
                return "[" + m.group(1) + "](" + park(href) + ")";
            }, false);
            s = replace(TRIPLE, s, m -> "**" + m.group(1) + "**", true);
            s = replace(STRONG_UNDERSCORE, s, m -> "**" + m.group(1) + "**", false);
            s = replace(EM_UNDERSCORE, s, m -> m.group(1) == null ? m.group() : "*" + m.group(1) + "*", false);
            if (plain) s = strip(s);
            return unpark(s);
        }

        /** Sin negrita ni cursiva (las marcas emparejadas se quitan; perderlas marca {@code simplified}). */
        private String strip(String s) {
            String out = replace(STRONG, s, m -> m.group(1), true);
            return replace(EM, out, m -> m.group(1), true);
        }

        private String replace(Pattern p, String s, java.util.function.Function<Matcher, String> f, boolean lossy) {
            Matcher m = p.matcher(s);
            StringBuilder out = new StringBuilder(s.length());
            boolean any = false;
            while (m.find()) {
                any = true;
                m.appendReplacement(out, Matcher.quoteReplacement(f.apply(m)));
            }
            if (!any) return s;
            if (lossy) simplified = true;
            m.appendTail(out);
            return out.toString();
        }

        /** Los caracteres que serían marcas, aparcados en la zona de uso privado hasta el final. */
        private static String park(String s) {
            StringBuilder out = new StringBuilder(s.length());
            for (int j = 0; j < s.length(); j++) {
                char c = s.charAt(j);
                int k = PARKABLE.indexOf(c);
                out.append(k >= 0 ? (char) (PARK + k) : c);
            }
            return out.toString();
        }

        private static String unpark(String s) {
            StringBuilder out = new StringBuilder(s.length());
            for (int j = 0; j < s.length(); j++) {
                char c = s.charAt(j);
                int k = c - PARK;
                out.append(k >= 0 && k < PARKABLE.length() ? PARKABLE.charAt(k) : c);
            }
            return out.toString();
        }
    }

    // ------------------------------------------------------------------ conversión

    private static final class Converter {

        /** Un marcador abierto ({@code **}, {@code *} o {@code [}) en el bloque {@code generation}, en la posición {@code pos}. */
        private record Open(String tag, String marker, int generation, int pos, String href) { }

        private final boolean plain;
        private final List<String> blocks = new ArrayList<>();
        private final List<String> items = new ArrayList<>();
        private final Set<String> images = new LinkedHashSet<>();
        private final Deque<Open> open = new ArrayDeque<>();
        private StringBuilder cur = new StringBuilder();
        private int generation;
        private int listDepth;
        private boolean simplified;
        /** El último énfasis cerrado y dónde acaba su marcador de cierre: uno igual que se abre justo ahí lo continúa. */
        private Open lastClosed;
        private int lastClosedEnd = -1;

        Converter(boolean plain) { this.plain = plain; }

        Result run(String html) {
            int i = 0;
            int n = html.length();
            while (i < n) {
                char c = html.charAt(i);
                if (c != '<') {
                    int next = html.indexOf('<', i);
                    if (next < 0) next = n;
                    text(html.substring(i, next));
                    i = next;
                    continue;
                }
                if (html.startsWith("<!--", i)) {
                    int end = html.indexOf("-->", i + 4);
                    i = end < 0 ? n : end + 3;
                    continue;
                }
                char d = i + 1 < n ? html.charAt(i + 1) : 0;
                if (d == '!' || d == '?') {
                    int end = html.indexOf('>', i);
                    i = end < 0 ? n : end + 1;
                    continue;
                }
                boolean closing = d == '/';
                int nameStart = closing ? i + 2 : i + 1;
                if (nameStart >= n || !Character.isLetter(html.charAt(nameStart))) {
                    text("<");
                    i++;
                    continue;
                }
                int end = tagEnd(html, nameStart);
                if (end < 0) {
                    text("<");
                    i++;
                    continue;
                }
                int nameEnd = nameStart;
                while (nameEnd < end && (Character.isLetterOrDigit(html.charAt(nameEnd)) || html.charAt(nameEnd) == '-'
                        || html.charAt(nameEnd) == ':')) nameEnd++;
                String name = html.substring(nameStart, nameEnd).toLowerCase(Locale.ROOT);
                String rest = html.substring(nameEnd, end);
                i = end + 1;
                if (closing) {
                    close(name);
                } else if (RAW.contains(name)) {
                    simplified = true;
                    int stop = indexOfIgnoreCase(html, "</" + name, i);
                    if (stop < 0) {
                        i = n;
                    } else {
                        int gt = html.indexOf('>', stop);
                        i = gt < 0 ? n : gt + 1;
                    }
                } else {
                    open(name, attributes(rest));
                }
            }
            flushItem();
            flushBlock();
            if (!items.isEmpty()) flushList();
            String out = plain ? collapse(String.join(" ", blocks)).strip() : String.join("\n\n", blocks);
            return new Result(out, List.copyOf(images), simplified);
        }

        // ------------------------------------------------------------ eventos

        private void text(String raw) {
            String t = collapse(decodeEntities(raw));
            if (t.isEmpty()) return;
            if (t.charAt(0) == ' ' && (cur.isEmpty() || endsWithSpace(cur))) t = t.substring(1);
            cur.append(t);
        }

        private void open(String name, Map<String, String> attrs) {
            if (!KNOWN.contains(name)) simplified = true;
            switch (name) {
                case "br" -> {
                    if (plain) space();
                    else cur.append('\n');
                }
                case "strong", "b" -> marker(name, "**");
                case "em", "i" -> marker(name, "*");
                case "ul", "ol" -> {
                    if (listDepth == 0) flushBlock();
                    else {
                        flushItem();
                        simplified = true;   // listas anidadas: se aplanan
                    }
                    listDepth++;
                }
                case "li" -> {
                    if (listDepth == 0) {
                        flushBlock();
                        listDepth++;     // un <li> suelto abre su propia lista
                        simplified = true;
                    }
                    flushItem();
                }
                case "a" -> link(attrs.get("href"));
                case "img" -> image(attrs.get("src"));
                default -> {
                    if (BLOCKS.contains(name)) block();
                    else if (CELLS.contains(name)) space();
                }
            }
        }

        private void close(String name) {
            switch (name) {
                case "strong", "b", "em", "i", "a" -> closeMarker(name);
                case "li" -> flushItem();
                case "ul", "ol" -> {
                    if (listDepth == 0) return;
                    flushItem();
                    listDepth--;
                    if (listDepth == 0) flushList();
                }
                default -> {
                    if (BLOCKS.contains(name)) block();
                    else if (CELLS.contains(name)) space();
                }
            }
        }

        /** Dentro de una lista un bloque es un espacio (p. ej. {@code <li><p>x</p></li>}); fuera, cierra el párrafo. */
        private void block() {
            if (listDepth > 0) space();
            else flushBlock();
        }

        private void space() {
            if (!cur.isEmpty() && !endsWithSpace(cur)) cur.append(' ');
        }

        /**
         * Abre negrita o cursiva. El Markdown de la plataforma no lee énfasis anidados ({@code ***x***}) ni pegados a otro marcador
         * ({@code **a****b**}, {@code *a***b**}): uno dentro de otro se descarta (queda el de fuera); pegado al cierre de uno igual, lo
         * continúa ({@code **ab**}); pegado a otro asterisco, se descarta. Descartar marca {@code simplified}.
         */
        private void marker(String tag, String marker) {
            if (plain || open.size() >= MAX_OPEN) {
                simplified = true;
                return;
            }
            if (lastClosed != null && lastClosed.marker().equals(marker) && lastClosed.generation() == generation
                    && lastClosedEnd == cur.length() && cur.length() >= marker.length()
                    && cur.substring(cur.length() - marker.length()).equals(marker)) {
                cur.setLength(cur.length() - marker.length());
                open.push(new Open(tag, marker, generation, lastClosed.pos(), null));
                lastClosed = null;
                return;
            }
            boolean nested = open.stream().anyMatch(o -> o.marker().startsWith("*"));
            boolean glued = !cur.isEmpty() && cur.charAt(cur.length() - 1) == '*';
            if (nested || glued) {
                simplified = true;
                open.push(new Open(tag, "", generation, cur.length(), null));
                return;
            }
            open.push(new Open(tag, marker, generation, cur.length(), null));
            cur.append(marker);
        }

        private void link(String rawHref) {
            String href = safeHref(rawHref);
            if (open.size() >= MAX_OPEN) {
                simplified = true;
                return;
            }
            if (href == null || plain) {
                simplified = true;
                open.push(new Open("a", "", generation, cur.length(), null));
                return;
            }
            open.push(new Open("a", "[", generation, cur.length(), href));
            cur.append('[');
        }

        /** Cierra el marcador abierto más reciente de esa etiqueta; los que quedaron abiertos dentro se descartan. */
        private void closeMarker(String tag) {
            if (open.stream().noneMatch(o -> o.tag().equals(tag))) return;
            while (!open.isEmpty()) {
                Open o = open.pop();
                boolean match = o.tag().equals(tag);
                if (!match) {
                    dropOpener(o);
                    continue;
                }
                if (o.generation() != generation || o.marker().isEmpty()) return;
                String inner = cur.substring(o.pos() + o.marker().length());
                if (inner.isBlank()) {
                    cur.delete(o.pos(), o.pos() + o.marker().length());
                    return;
                }
                if (o.href() != null) {
                    // un corchete del texto cerraría el enlace antes de tiempo (markdown.tsx salta los escapados)
                    String label = inner.replace("[", "\\[").replace("]", "\\]");
                    cur.setLength(o.pos() + 1);
                    cur.append(label).append("](").append(o.href()).append(')');
                } else {
                    cur.append(o.marker());
                    lastClosed = o;
                    lastClosedEnd = cur.length();
                }
                return;
            }
        }

        private void dropOpener(Open o) {
            if (o.generation() == generation && !o.marker().isEmpty()) {
                cur.delete(o.pos(), o.pos() + o.marker().length());
                simplified = true;
            }
        }

        private void image(String rawSrc) {
            String src = rawSrc == null ? "" : rawSrc.strip();
            if (plain || !src.startsWith(PLUGINFILE)) {
                simplified = true;
                return;
            }
            String file = src.substring(PLUGINFILE.length());
            int q = file.indexOf('?');
            if (q >= 0) file = file.substring(0, q);
            try {
                file = URLDecoder.decode(file.replace("+", "%2B"), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                simplified = true;
                return;
            }
            if (file.isBlank()) {
                simplified = true;
                return;
            }
            if (images.size() < MAX_IMAGES) images.add(file);
            else if (!images.contains(file)) simplified = true;
        }

        // ------------------------------------------------------------ bloques

        /** Cierra el párrafo en curso; los marcadores que quedaron abiertos en él se quitan. */
        private void flushBlock() {
            while (!open.isEmpty() && open.peek().generation() == generation) dropOpener(open.pop());
            String paragraph = tidy(cur.toString());
            if (!paragraph.isEmpty()) blocks.add(paragraph);
            cur = new StringBuilder();
            generation++;
        }

        private void flushItem() {
            if (listDepth == 0) return;
            while (!open.isEmpty() && open.peek().generation() == generation) dropOpener(open.pop());
            String item = collapse(cur.toString().replace('\n', ' ')).strip();
            if (!item.isEmpty()) items.add(item);
            cur = new StringBuilder();
            generation++;
        }

        private void flushList() {
            if (items.isEmpty()) return;
            if (plain) blocks.add(String.join(" ", items));
            else blocks.add("- " + String.join("\n- ", items));
            items.clear();
        }

        /** Cada línea recortada, sin líneas en blanco al principio ni al final. */
        private static String tidy(String paragraph) {
            List<String> lines = new ArrayList<>();
            for (String line : paragraph.split("\n", -1)) lines.add(line.strip());
            while (!lines.isEmpty() && lines.getFirst().isEmpty()) lines.removeFirst();
            while (!lines.isEmpty() && lines.getLast().isEmpty()) lines.removeLast();
            return String.join("\n", lines);
        }
    }

    // ------------------------------------------------------------------ utilidades

    /**
     * Posición del {@code >} que cierra la etiqueta (respetando comillas en los atributos), o -1 si antes aparece otro {@code <} (también
     * dentro de comillas): así cada carácter se recorre un número acotado de veces y el análisis sigue siendo lineal.
     */
    private static int tagEnd(String html, int from) {
        char quote = 0;
        for (int j = from; j < html.length(); j++) {
            char c = html.charAt(j);
            if (c == '<') return -1;
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return j;
            }
        }
        return -1;
    }

    /** Atributos de una etiqueta ({@code nombre="valor"}, {@code 'valor'} o sin comillas), en minúsculas y con entidades decodificadas. */
    private static Map<String, String> attributes(String raw) {
        Map<String, String> attrs = new LinkedHashMap<>();
        int i = 0;
        int n = raw.length();
        while (i < n) {
            while (i < n && (Character.isWhitespace(raw.charAt(i)) || raw.charAt(i) == '/')) i++;
            int start = i;
            while (i < n && !Character.isWhitespace(raw.charAt(i)) && raw.charAt(i) != '=' && raw.charAt(i) != '/') i++;
            if (start == i) {
                i++;
                continue;
            }
            String name = raw.substring(start, i).toLowerCase(Locale.ROOT);
            while (i < n && Character.isWhitespace(raw.charAt(i))) i++;
            String value = "";
            if (i < n && raw.charAt(i) == '=') {
                i++;
                while (i < n && Character.isWhitespace(raw.charAt(i))) i++;
                if (i < n && (raw.charAt(i) == '"' || raw.charAt(i) == '\'')) {
                    char q = raw.charAt(i++);
                    int close = raw.indexOf(q, i);
                    if (close < 0) close = n;
                    value = raw.substring(i, close);
                    i = Math.min(n, close + 1);
                } else {
                    int s = i;
                    while (i < n && !Character.isWhitespace(raw.charAt(i))) i++;
                    value = raw.substring(s, i);
                }
            }
            attrs.putIfAbsent(name, decodeEntities(value));
        }
        return attrs;
    }

    /**
     * El destino de un enlace si el frontend lo mostrará como enlace: la regla de {@code safeMarkdownHref} ({@code safe-url.ts}),
     * es decir {@link SafeUrlPolicy#isSafeUrl} sin {@code &} ni {@code \}, y además absoluto ({@code https://}: una ruta interna de
     * Moodle no lleva a nada aquí). Los espacios y paréntesis se codifican antes (el Markdown usa {@code (...)}). Si no, nulo: queda
     * el texto.
     */
    private static String safeHref(String raw) {
        if (raw == null) return null;
        String href = raw.strip().replace(" ", "%20").replace("(", "%28").replace(")", "%29");
        if (!href.regionMatches(true, 0, "https://", 0, 8) || href.indexOf('&') >= 0 || href.indexOf('\\') >= 0) return null;
        return SafeUrlPolicy.isSafeUrl(href) ? href : null;
    }

    private static int indexOfIgnoreCase(String s, String needle, int from) {
        int n = needle.length();
        for (int j = from; j + n <= s.length(); j++) if (s.regionMatches(true, j, needle, 0, n)) return j;
        return -1;
    }

    private static boolean endsWithSpace(StringBuilder sb) {
        char last = sb.charAt(sb.length() - 1);
        return last == ' ' || last == '\n';
    }

    /** Espacios en blanco (incluido el de no separación) juntados en uno, como los muestra HTML. */
    static String collapse(String s) {
        StringBuilder out = new StringBuilder(s.length());
        boolean space = false;
        for (int j = 0; j < s.length(); j++) {
            char c = s.charAt(j);
            if (Character.isWhitespace(c) || c == ' ' || c == ' ' || c == ' ') {
                space = true;
            } else {
                if (space) out.append(' ');
                space = false;
                out.append(c);
            }
        }
        if (space) out.append(' ');
        return out.toString();
    }

    // ------------------------------------------------------------------ entidades

    /** Decodifica entidades con nombre (las de Latin-1 y las tipográficas, griegas y matemáticas comunes) y numéricas. */
    static String decodeEntities(String s) {
        int amp = s.indexOf('&');
        if (amp < 0) return s;
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (amp >= 0) {
            out.append(s, i, amp);
            int semi = -1;
            for (int j = amp + 1, end = Math.min(s.length(), amp + 2 + MAX_ENTITY); j < end; j++) {
                char c = s.charAt(j);
                if (c == ';') {
                    semi = j;
                    break;
                }
                if (c == '&') break;
            }
            String decoded = semi > amp + 1 ? entity(s.substring(amp + 1, semi)) : null;
            if (decoded == null) {
                out.append('&');
                i = amp + 1;
            } else {
                out.append(decoded);
                i = semi + 1;
            }
            amp = s.indexOf('&', i);
        }
        out.append(s, i, s.length());
        return out.toString();
    }

    private static String entity(String name) {
        if (name.startsWith("#")) {
            try {
                int cp = name.length() > 1 && (name.charAt(1) == 'x' || name.charAt(1) == 'X')
                        ? Integer.parseInt(name.substring(2), 16) : Integer.parseInt(name.substring(1));
                if (cp <= 0 || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) return null;
                return new String(Character.toChars(cp));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        Integer cp = ENTITIES.get(name);
        return cp == null ? null : new String(Character.toChars(cp));
    }

    private static final Map<String, Integer> ENTITIES = new HashMap<>();

    static {
        String[] latin1 = ("nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 acute "
                + "micro para middot cedil sup1 ordm raquo frac14 frac12 frac34 iquest Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil "
                + "Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute "
                + "Ucirc Uuml Yacute THORN szlig agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute "
                + "icirc iuml eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml").split(" ");
        for (int k = 0; k < latin1.length; k++) ENTITIES.put(latin1[k], 160 + k);
        String[] greekUpper = "Alpha Beta Gamma Delta Epsilon Zeta Eta Theta Iota Kappa Lambda Mu Nu Xi Omicron Pi Rho".split(" ");
        for (int k = 0; k < greekUpper.length; k++) ENTITIES.put(greekUpper[k], 913 + k);
        String[] greekUpper2 = "Sigma Tau Upsilon Phi Chi Psi Omega".split(" ");
        for (int k = 0; k < greekUpper2.length; k++) ENTITIES.put(greekUpper2[k], 931 + k);
        String[] greekLower = ("alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi omicron pi rho sigmaf sigma tau "
                + "upsilon phi chi psi omega").split(" ");
        for (int k = 0; k < greekLower.length; k++) ENTITIES.put(greekLower[k], 945 + k);
        Object[] other = {"quot", 34, "amp", 38, "apos", 39, "lt", 60, "gt", 62, "OElig", 338, "oelig", 339, "Scaron", 352,
            "scaron", 353, "Yuml", 376, "fnof", 402, "circ", 710, "tilde", 732, "thetasym", 977, "piv", 982, "ensp", 8194,
            "emsp", 8195, "thinsp", 8201, "zwnj", 8204, "zwj", 8205, "lrm", 8206, "rlm", 8207, "ndash", 8211, "mdash", 8212,
            "lsquo", 8216, "rsquo", 8217, "sbquo", 8218, "ldquo", 8220, "rdquo", 8221, "bdquo", 8222, "dagger", 8224,
            "Dagger", 8225, "bull", 8226, "hellip", 8230, "permil", 8240, "prime", 8242, "Prime", 8243, "lsaquo", 8249,
            "rsaquo", 8250, "euro", 8364, "trade", 8482, "larr", 8592, "uarr", 8593, "rarr", 8594, "darr", 8595, "harr", 8596,
            "rArr", 8658, "hArr", 8660, "forall", 8704, "part", 8706, "exist", 8707, "empty", 8709, "nabla", 8711, "isin", 8712,
            "notin", 8713, "ni", 8715, "prod", 8719, "sum", 8721, "minus", 8722, "radic", 8730, "infin", 8734, "and", 8743,
            "or", 8744, "cap", 8745, "cup", 8746, "int", 8747, "there4", 8756, "sim", 8764, "asymp", 8776, "ne", 8800,
            "equiv", 8801, "le", 8804, "ge", 8805, "sub", 8834, "sup", 8835, "sube", 8838, "supe", 8839};
        for (int k = 0; k < other.length; k += 2) ENTITIES.put((String) other[k], (Integer) other[k + 1]);
    }
}
