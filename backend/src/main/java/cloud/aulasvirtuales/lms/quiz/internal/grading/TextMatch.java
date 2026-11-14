package cloud.aulasvirtuales.lms.quiz.internal.grading;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Comparación de la respuesta corta: espacios normalizados, mayúsculas y tildes opcionales, comodín {@code *} ({@code \*} es literal). */
final class TextMatch {

    private TextMatch() {}

    /** Cualquier espacio: los de ASCII ({@code \s}) y los de Unicode ({@code \p{Z}}: el no separable U+00A0, el fino U+202F…). */
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");

    /**
     * Recorta los extremos, colapsa los espacios internos (también los de Unicode, como el no separable que pegan los procesadores de
     * texto) y aplica las opciones de mayúsculas y tildes. Igual para la respuesta esperada y la dada.
     */
    static String normalize(String text, boolean caseSensitive, boolean ignoreAccents) {
        String s = text == null ? "" : SPACES.matcher(text).replaceAll(" ").strip();
        if (ignoreAccents) {
            s = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        } else {
            s = Normalizer.normalize(s, Normalizer.Form.NFC);
        }
        return caseSensitive ? s : s.toLowerCase(Locale.ROOT);
    }

    static boolean matches(String pattern, String response, boolean caseSensitive, boolean ignoreAccents) {
        String normalizedResponse = normalize(response, caseSensitive, ignoreAccents);
        if (normalizedResponse.isEmpty()) return false;
        String normalizedPattern = normalize(pattern, caseSensitive, ignoreAccents);
        return glob(literals(normalizedPattern), normalizedResponse);
    }

    /** Coincidencia lineal: primer tramo como prefijo, último como sufijo y los de en medio en orden con {@code indexOf}. */
    private static boolean glob(List<String> literals, String text) {
        if (literals.size() == 1) return literals.get(0).equals(text);
        String first = literals.get(0);
        String last = literals.get(literals.size() - 1);
        if (text.length() < first.length() + last.length() || !text.startsWith(first) || !text.endsWith(last)) return false;
        int end = text.length() - last.length();
        int pos = first.length();
        for (int i = 1; i < literals.size() - 1; i++) {
            String lit = literals.get(i);
            if (lit.isEmpty()) continue;
            int at = text.indexOf(lit, pos);
            if (at < 0 || at + lit.length() > end) return false;
            pos = at + lit.length();
        }
        return true;
    }

    /** Parte el patrón en tramos literales separados por comodines (un tramo más que comodines); varios {@code *} seguidos son uno solo. */
    private static List<String> literals(String pattern) {
        List<String> literals = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '\\' && i + 1 < pattern.length() && pattern.charAt(i + 1) == '*') {
                current.append('*');
                i++;
            } else if (c == '*') {
                literals.add(current.toString());
                current.setLength(0);
                while (i + 1 < pattern.length() && pattern.charAt(i + 1) == '*') i++;
            } else {
                current.append(c);
            }
        }
        literals.add(current.toString());
        return literals;
    }
}
