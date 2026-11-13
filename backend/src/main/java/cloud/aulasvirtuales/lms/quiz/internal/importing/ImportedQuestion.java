package cloud.aulasvirtuales.lms.quiz.internal.importing;

import cloud.aulasvirtuales.lms.quiz.internal.BankService;
import cloud.aulasvirtuales.lms.quiz.internal.QuestionImages;
import cloud.aulasvirtuales.lms.quiz.internal.grading.FieldError;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Una pregunta leída de un archivo (Moodle XML o GIFT), ya en la forma de la plataforma y ya revisada con las mismas reglas que una
 * pregunta escrita a mano ({@link BankService#contentErrors}). {@code index}: posición entre las preguntas del archivo, desde 1 (las
 * categorías no cuentan). {@code category}: nombre de la categoría del banco que le da el archivo, o nulo. {@code skipReason} nulo si se
 * importa; si no, {@code unsupportedType:<qtype>}, {@code invalid:<campo>} o {@code empty}. {@code simplified}: se importa perdiendo algo
 * (formato, imágenes, unidades, adjuntos…).
 */
public record ImportedQuestion(int index, String category, QuestionType type, String name, String textMd, BigDecimal defaultPoints,
                               String generalFeedbackMd, QuestionData data, List<Image> images, boolean simplified, String skipReason) {

    /** Imagen incrustada en el enunciado ({@code <file encoding="base64">}), aún sin guardar. */
    public record Image(String filename, String contentType, byte[] bytes) { }

    /** Tope de preguntas por archivo (global constraints: «≤ 2000 preguntas»). */
    public static final int MAX_PER_FILE = 2000;

    static final int MAX_CATEGORY = 100;
    private static final int NAME_FROM_TEXT = 100;
    private static final int FRACTION_SCALE = 7;
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    public boolean importable() { return skipReason == null; }

    /** La misma pregunta omitida por {@code reason}, salvo que ya estuviera vacía ({@code empty} gana). */
    ImportedQuestion skipped(String reason) {
        if ("empty".equals(skipReason)) return this;
        return new ImportedQuestion(index, category, type, name, textMd, defaultPoints, generalFeedbackMd, data, images, simplified, reason);
    }

    /** Un tipo de Moodle que la plataforma no tiene. */
    static ImportedQuestion unsupported(int index, String category, String name, String qtype) {
        String q = qtype == null || qtype.isBlank() ? "unknown" : qtype.strip();
        return new ImportedQuestion(index, category, null, clean(name), "", null, null, null, List.of(), false, "unsupportedType:" + q);
    }

    /**
     * La pregunta lista, o marcada para omitir. Sin nombre, el comienzo del enunciado; DESCRIPTION siempre vale 0 puntos y el resto,
     * sin puntaje en el archivo, 1 (redondeado a 2 decimales); más de {@link QuestionImages#MAX} imágenes se recortan
     * ({@code simplified}). El primer error de validación da el motivo {@code invalid:<campo>}.
     */
    static ImportedQuestion of(int index, String category, QuestionType type, String name, String textMd, BigDecimal points,
                               String feedbackMd, QuestionData data, List<Image> images, boolean simplified) {
        String text = textMd == null ? "" : textMd.strip();
        String n = clean(name);
        if (n.isEmpty()) n = nameFrom(text);
        String feedback = feedbackMd == null || feedbackMd.isBlank() ? null : feedbackMd.strip();
        BigDecimal p = type == QuestionType.DESCRIPTION ? BigDecimal.ZERO
                : points == null ? BankService.defaultPoints(type) : points.setScale(2, RoundingMode.HALF_UP);
        List<Image> imgs = images;
        boolean lossy = simplified;
        if (imgs.size() > QuestionImages.MAX) {
            imgs = imgs.subList(0, QuestionImages.MAX);
            lossy = true;
        }
        String reason = null;
        if (text.isEmpty()) {
            reason = "empty";
        } else {
            List<FieldError> errors = BankService.contentErrors(type, n, text, feedback, p, data);
            if (!errors.isEmpty()) reason = "invalid:" + errors.getFirst().field();
        }
        return new ImportedQuestion(index, category, type, n, text, p, feedback, data, List.copyOf(imgs), lossy, reason);
    }

    /**
     * Ruta de categoría de Moodle a nombre de categoría del banco: {@code $course$/top/Unidad 1/Fracciones} → {@code Unidad 1 /
     * Fracciones}. Se quitan el contexto ({@code $...$}) y {@code top}; {@code //} es una barra dentro de un nombre. Recortado a 100
     * caracteres; nulo si no queda nada.
     */
    static String categoryName(String path) {
        if (path == null) return null;
        List<String> segments = new ArrayList<>();
        StringBuilder seg = new StringBuilder();
        String p = path.strip();
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '/' && i + 1 < p.length() && p.charAt(i + 1) == '/') {
                seg.append('/');
                i++;
            } else if (c == '/') {
                segments.add(seg.toString());
                seg.setLength(0);
            } else {
                seg.append(c);
            }
        }
        segments.add(seg.toString());
        List<String> parts = new ArrayList<>();
        for (String s : segments) {
            String t = HtmlToMarkdown.collapse(s).strip();
            if (!t.isEmpty()) parts.add(t);
        }
        if (!parts.isEmpty() && parts.getFirst().length() > 1 && parts.getFirst().startsWith("$") && parts.getFirst().endsWith("$")) {
            parts.removeFirst();
        }
        if (!parts.isEmpty() && parts.getFirst().toLowerCase(Locale.ROOT).equals("top")) parts.removeFirst();
        String name = String.join(" / ", parts);
        if (name.length() > MAX_CATEGORY) name = name.substring(0, MAX_CATEGORY).strip();
        return name.isEmpty() ? null : name;
    }

    /** Porcentaje de Moodle ({@code 33.33333}) a fracción con hasta 7 decimales ({@code 0.3333333}); nulo si no es un número. */
    static BigDecimal fraction(String percent) {
        BigDecimal pct = number(percent);
        if (pct == null) return null;
        BigDecimal f = pct.divide(HUNDRED);
        if (f.scale() > FRACTION_SCALE) f = f.setScale(FRACTION_SCALE, RoundingMode.HALF_UP);
        return f.stripTrailingZeros().scale() < 0 ? f.setScale(0, RoundingMode.UNNECESSARY) : f.stripTrailingZeros();
    }

    /** Número decimal con punto (como lo escribe Moodle); nulo si no lo es o es desmesurado. */
    static BigDecimal number(String raw) {
        if (raw == null) return null;
        String s = raw.strip();
        if (s.isEmpty() || s.length() > 64) return null;
        try {
            BigDecimal v = new BigDecimal(s);
            return v.precision() > 40 || Math.abs((long) v.scale()) > 40 ? null : v;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** {@code n} ids cortos (8 hex), distintos entre sí, para opciones, pares y elementos. */
    static List<String> ids(int n) {
        Set<String> seen = new HashSet<>();
        List<String> out = new ArrayList<>(n);
        while (out.size() < n) {
            String id = UUID.randomUUID().toString().substring(0, 8);
            if (seen.add(id)) out.add(id);
        }
        return out;
    }

    /** Texto en blanco ⇒ nulo (retroalimentaciones opcionales). */
    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String clean(String name) {
        return name == null ? "" : HtmlToMarkdown.collapse(name).strip();
    }

    /** El comienzo del enunciado, sin marcas de Markdown, en una línea. */
    private static String nameFrom(String text) {
        String plain = HtmlToMarkdown.collapse(text.replace("**", "").replace("*", "")).strip();
        return plain.length() > NAME_FROM_TEXT ? plain.substring(0, NAME_FROM_TEXT).strip() : plain;
    }
}
