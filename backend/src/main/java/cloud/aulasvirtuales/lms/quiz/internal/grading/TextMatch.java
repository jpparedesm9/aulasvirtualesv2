package cloud.aulasvirtuales.lms.quiz.internal.grading;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Comparación de la respuesta corta: espacios normalizados, mayúsculas y tildes opcionales, comodín {@code *} ({@code \*} es literal). */
final class TextMatch {

    private TextMatch() {}

    /** Recorta los extremos, colapsa los espacios internos y aplica las opciones de mayúsculas y tildes. */
    static String normalize(String text, boolean caseSensitive, boolean ignoreAccents) {
        String s = text == null ? "" : text.strip().replaceAll("\\s+", " ");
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
        return toRegex(normalizedPattern).matcher(normalizedResponse).matches();
    }

    /** Parte el patrón en tramos literales separados por comodines; varios {@code *} seguidos son uno solo. */
    private static Pattern toRegex(String pattern) {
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
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < literals.size(); i++) {
            if (i > 0) regex.append(".*");
            if (!literals.get(i).isEmpty()) regex.append(Pattern.quote(literals.get(i)));
        }
        return Pattern.compile(regex.toString(), Pattern.DOTALL);
    }
}
