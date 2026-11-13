package cloud.aulasvirtuales.lms.quiz.internal.importing;

import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Formato GIFT de Moodle, analizado a mano (Moodle {@code qformat_gift}). Archivo UTF-8 (con o sin BOM); preguntas separadas por
 * líneas en blanco; las líneas que empiezan con {@code //} son comentarios; {@code $CATEGORY: ruta} fija la categoría de las siguientes.
 * Una pregunta: {@code ::título::}, {@code [html|moodle|plain|markdown]} opcional, enunciado y un bloque de respuestas entre llaves:
 * <ul>
 *   <li>{@code {}} ensayo; sin llaves, descripción;</li>
 *   <li>{@code {T}}, {@code {FALSE#mal#bien}} verdadero o falso;</li>
 *   <li>{@code {=a ~b}} opción única; {@code {~%50%a ~%50%b ~%-100%c}} (sin {@code =}) opción múltiple;</li>
 *   <li>{@code {=a =b}} respuesta corta; {@code {=x -> y}} emparejar ({@code = -> y} es un distractor);</li>
 *   <li>{@code {#3.14:0.01}}, {@code {#1..5}} o {@code {#=3.14:0.01 =%50%3.1:0.1}} numérica.</li>
 * </ul>
 * {@code %n%} es el porcentaje de la respuesta, {@code #} su retroalimentación y {@code ####} la retroalimentación general. Texto
 * después de las llaves: la pregunta es «palabra que falta» y las llaves se ven como {@code _____}. Escapes: {@code \= \~ \# \{ \} \:},
 * {@code \\} y {@code \n} (salto de línea).
 */
public final class GiftParser {

    /** Marcadores privados que sustituyen a los caracteres escapados mientras se analiza (U+E000…). */
    private static final char[] ESCAPABLE = {'\\', ':', '#', '=', '{', '}', '~'};
    private static final char NEWLINE_MARK = '';
    private static final Pattern FORMAT = Pattern.compile("^\\[(html|moodle|plain|markdown)]", Pattern.CASE_INSENSITIVE);
    private static final Pattern WEIGHT = Pattern.compile("^%(-?\\d+(?:\\.\\d+)?)%");
    private static final String MISSING_WORD = "_____";
    static final int MAX_ITEMS = 32;

    private GiftParser() { }

    public static List<ImportedQuestion> parse(byte[] content) {
        String text = protect(decode(content));
        List<ImportedQuestion> out = new ArrayList<>();
        String category = null;
        List<String> chunk = new ArrayList<>();
        int index = 0;
        String[] lines = text.split("\n", -1);
        for (int l = 0; l <= lines.length; l++) {
            String line = l < lines.length ? lines[l] : "";
            if (line.strip().startsWith("//")) continue;
            if (!line.isBlank()) {
                chunk.add(line);
                continue;
            }
            if (chunk.isEmpty()) continue;
            if (chunk.getFirst().strip().startsWith("$CATEGORY:")) {
                category = ImportedQuestion.categoryName(restore(chunk.getFirst().strip().substring("$CATEGORY:".length())));
                chunk.removeFirst();
            }
            if (!chunk.isEmpty()) {
                if (++index > ImportedQuestion.MAX_PER_FILE) throw ImportReport.fileInvalid("too-many-questions");
                out.add(question(index, category, String.join("\n", chunk)));
            }
            chunk.clear();
        }
        if (out.isEmpty()) throw ImportReport.fileInvalid("no-questions");
        return out;
    }

    // ------------------------------------------------------------------ lectura y escapes

    /** UTF-8 estricto sin BOM, con saltos de línea {@code \n}. */
    private static String decode(byte[] content) {
        try {
            String s = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(content)).toString();
            if (s.startsWith("﻿")) s = s.substring(1);
            return s.replace("\r\n", "\n").replace('\r', '\n');
        } catch (CharacterCodingException e) {
            throw ImportReport.fileInvalid("quiz-not-utf8");
        }
    }

    /** Cambia cada escape por su marcador privado (los marcadores que ya traía el archivo se quitan). */
    private static String protect(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '' && c <= NEWLINE_MARK) continue;
            if (c == '\\' && i + 1 < s.length()) {
                char next = s.charAt(i + 1);
                int k = new String(ESCAPABLE).indexOf(next);
                if (k >= 0) {
                    out.append((char) ('' + k));
                    i++;
                    continue;
                }
                if (next == 'n') {
                    out.append(NEWLINE_MARK);
                    i++;
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    /** Los marcadores vuelven a ser el carácter que escapaban. */
    private static String restore(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == NEWLINE_MARK) out.append('\n');
            else if (c >= '' && c < NEWLINE_MARK) out.append(ESCAPABLE[c - '']);
            else out.append(c);
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ una pregunta

    private static ImportedQuestion question(int index, String category, String raw) {
        String s = raw.strip();
        String name = null;
        if (s.startsWith("::")) {
            int end = s.indexOf("::", 2);
            if (end > 0) {
                name = restore(s.substring(2, end));
                s = s.substring(end + 2).strip();
            }
        }
        String format = "moodle";
        Matcher fm = FORMAT.matcher(s);
        if (fm.find()) {
            format = fm.group(1).toLowerCase(Locale.ROOT);
            s = s.substring(fm.end());
        }
        int open = s.indexOf('{');
        if (open < 0) return build(index, category, name, s, format, QuestionType.DESCRIPTION, new QuestionData.Description(), null, false);
        int close = s.indexOf('}', open + 1);
        if (close < 0) {
            Text text = text(s.substring(0, open), format);
            return ImportedQuestion.of(index, category, QuestionType.DESCRIPTION, name, text.md(), null, null, null, List.of(), false)
                    .skipped("invalid:data");
        }
        String before = s.substring(0, open).strip();
        String after = s.substring(close + 1).strip();
        String questionText = after.isEmpty() ? before : before + " " + MISSING_WORD + " " + after;
        String answers = s.substring(open + 1, close).strip();
        String general = null;
        int sharp4 = answers.indexOf("####");
        if (sharp4 >= 0) {
            general = answers.substring(sharp4 + 4);
            answers = answers.substring(0, sharp4).strip();
        }
        Answers parsed = answers(answers, format);
        return build(index, category, name, questionText, format, parsed.type(), parsed.data(), general, parsed.simplified());
    }

    private static ImportedQuestion build(int index, String category, String name, String rawText, String format, QuestionType type,
                                          QuestionData data, String rawGeneral, boolean lossy) {
        Text text = text(rawText, format);
        Text general = rawGeneral == null ? null : text(rawGeneral, format);
        boolean simplified = lossy || text.lossy() || (general != null && general.lossy());
        if (type == null) {
            return ImportedQuestion.of(index, category, QuestionType.DESCRIPTION, name, text.md(), null, null, null, List.of(), false)
                    .skipped("invalid:data");
        }
        return ImportedQuestion.of(index, category, type, name, text.md(), null, general == null ? null : general.md(), data, List.of(),
                simplified);
    }

    /** El tipo y los datos según el bloque de respuestas; {@code type} nulo si no se reconoce. */
    private record Answers(QuestionType type, QuestionData data, boolean simplified) { }

    private static Answers answers(String a, String format) {
        if (a.isEmpty()) return new Answers(QuestionType.ESSAY, new QuestionData.Essay(null, null, null), false);
        if (a.startsWith("#")) return numerical(a.substring(1).strip(), format);
        String head = a.split("#", 2)[0].strip().toUpperCase(Locale.ROOT);
        if (head.equals("T") || head.equals("TRUE") || head.equals("F") || head.equals("FALSE")) return trueFalse(a, head, format);
        if (a.indexOf('~') >= 0) return choice(a, format);
        if (a.startsWith("=") && a.contains("->")) return matching(a, format);
        if (a.startsWith("=")) return shortAnswer(a, format);
        return new Answers(null, null, false);
    }

    private static Answers trueFalse(String a, String head, String format) {
        String[] parts = a.split("#", 3);
        Text wrong = parts.length > 1 ? text(parts[1], format) : null;
        Text right = parts.length > 2 ? text(parts[2], format) : null;
        boolean correct = head.startsWith("T");
        String rightMd = right == null ? null : ImportedQuestion.blankToNull(right.md());
        String wrongMd = wrong == null ? null : ImportedQuestion.blankToNull(wrong.md());
        boolean lossy = (wrong != null && wrong.lossy()) || (right != null && right.lossy());
        QuestionData data = correct ? new QuestionData.TrueFalse(true, rightMd, wrongMd) : new QuestionData.TrueFalse(false, wrongMd, rightMd);
        return new Answers(QuestionType.TRUE_FALSE, data, lossy);
    }

    /** Una respuesta del bloque: si empieza con {@code =}, su porcentaje, su texto y su retroalimentación. */
    private record Item(boolean correct, BigDecimal fraction, String text, String feedback) { }

    /**
     * Separa en respuestas que empiezan con {@code =} o {@code ~}; el texto antes de la primera se ignora. Solo las primeras
     * {@value #MAX_ITEMS} (el validador admite 20: con más, la pregunta se omite igual sin construir miles de opciones).
     */
    private static List<Item> items(String a) {
        List<Item> out = new ArrayList<>();
        int i = 0;
        while (i < a.length() && a.charAt(i) != '=' && a.charAt(i) != '~') i++;
        while (i < a.length() && out.size() < MAX_ITEMS) {
            boolean correct = a.charAt(i) == '=';
            int j = i + 1;
            while (j < a.length() && a.charAt(j) != '=' && a.charAt(j) != '~') j++;
            String body = a.substring(i + 1, j).strip();
            BigDecimal fraction = correct ? BigDecimal.ONE : BigDecimal.ZERO;
            Matcher w = WEIGHT.matcher(body);
            if (w.find()) {
                fraction = ImportedQuestion.fraction(w.group(1));
                body = body.substring(w.end()).strip();
            }
            String[] tf = body.split("#", 2);
            out.add(new Item(correct, fraction, tf[0].strip(), tf.length > 1 ? tf[1] : null));
            i = j;
        }
        return out;
    }

    private static Answers choice(String a, String format) {
        List<Item> items = items(a);
        boolean single = a.indexOf('=') >= 0;
        List<String> ids = ImportedQuestion.ids(items.size());
        List<QuestionData.Choice.Option> options = new ArrayList<>();
        boolean lossy = false;
        for (int k = 0; k < items.size(); k++) {
            Item it = items.get(k);
            Text option = option(it.text(), format);
            Text fb = it.feedback() == null ? null : text(it.feedback(), format);
            lossy |= option.lossy() || (fb != null && fb.lossy());
            options.add(new QuestionData.Choice.Option(ids.get(k), option.md(), it.fraction(),
                    fb == null ? null : ImportedQuestion.blankToNull(fb.md())));
        }
        return new Answers(single ? QuestionType.SINGLE_CHOICE : QuestionType.MULTI_CHOICE, new QuestionData.Choice(options, true), lossy);
    }

    private static Answers shortAnswer(String a, String format) {
        List<QuestionData.ShortAnswer.Accepted> accepted = new ArrayList<>();
        boolean lossy = false;
        for (Item it : items(a)) {
            Text option = option(it.text(), format);
            Text fb = it.feedback() == null ? null : text(it.feedback(), format);
            lossy |= option.lossy() || (fb != null && fb.lossy());
            accepted.add(new QuestionData.ShortAnswer.Accepted(option.md(), it.fraction(),
                    fb == null ? null : ImportedQuestion.blankToNull(fb.md())));
        }
        return new Answers(QuestionType.SHORT_ANSWER, new QuestionData.ShortAnswer(accepted, false, false), lossy);
    }

    private static Answers matching(String a, String format) {
        List<Item> items = items(a);
        List<String> ids = ImportedQuestion.ids(items.size());
        List<QuestionData.Matching.Pair> pairs = new ArrayList<>();
        List<String> distractors = new ArrayList<>();
        boolean lossy = false;
        for (int k = 0; k < items.size(); k++) {
            String body = items.get(k).text();
            int arrow = body.indexOf("->");
            if (arrow < 0) return new Answers(null, null, false);
            Text prompt = option(body.substring(0, arrow), format);
            Text answer = option(body.substring(arrow + 2), format);
            lossy |= prompt.lossy() || answer.lossy();
            if (prompt.md().isEmpty()) distractors.add(answer.md());
            else pairs.add(new QuestionData.Matching.Pair(ids.get(k), prompt.md(), answer.md()));
        }
        return new Answers(QuestionType.MATCHING, new QuestionData.Matching(pairs, distractors), lossy);
    }

    /** {@code valor:tolerancia}, {@code mín..máx}, o varias respuestas con {@code =}; cada una con su {@code #retro}. */
    private static Answers numerical(String a, String format) {
        List<QuestionData.Numerical.NumAnswer> answers = new ArrayList<>();
        boolean lossy = false;
        List<Item> items = a.startsWith("=") ? items(a) : List.of(single(a));
        for (Item it : items) {
            Text fb = it.feedback() == null ? null : text(it.feedback(), format);
            lossy |= fb != null && fb.lossy();
            String feedback = fb == null ? null : ImportedQuestion.blankToNull(fb.md());
            String v = restore(it.text()).strip();
            BigDecimal value;
            BigDecimal tolerance;
            int range = v.indexOf("..");
            if (range >= 0) {
                BigDecimal min = ImportedQuestion.number(v.substring(0, range));
                BigDecimal max = ImportedQuestion.number(v.substring(range + 2));
                value = min == null || max == null ? null : min.add(max).divide(BigDecimal.valueOf(2));
                tolerance = min == null || max == null ? null : max.subtract(min).abs().divide(BigDecimal.valueOf(2));
            } else {
                int colon = v.indexOf(':');
                value = ImportedQuestion.number(colon < 0 ? v : v.substring(0, colon));
                tolerance = colon < 0 ? BigDecimal.ZERO : ImportedQuestion.number(v.substring(colon + 1));
            }
            answers.add(new QuestionData.Numerical.NumAnswer(value, tolerance, it.fraction(), feedback));
        }
        return new Answers(QuestionType.NUMERICAL, new QuestionData.Numerical(answers), lossy);
    }

    private static Item single(String a) {
        String[] parts = a.split("#", 2);
        return new Item(true, BigDecimal.ONE, parts[0].strip(), parts.length > 1 ? parts[1] : null);
    }

    // ------------------------------------------------------------------ textos

    private record Text(String md, boolean lossy) { }

    /** Enunciado o retroalimentación: los escapes restaurados y convertido según el formato (GIFT no trae imágenes). */
    private static Text text(String raw, String format) {
        HtmlToMarkdown.Result r = HtmlToMarkdown.fromFormat(restore(raw), format);
        return new Text(r.markdown(), r.simplified() || !r.images().isEmpty());
    }

    private static Text option(String raw, String format) {
        HtmlToMarkdown.Result r = HtmlToMarkdown.plainFromFormat(restore(raw), format);
        return new Text(r.markdown(), r.simplified());
    }
}
