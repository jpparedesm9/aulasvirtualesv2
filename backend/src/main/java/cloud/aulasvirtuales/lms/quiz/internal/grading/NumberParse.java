package cloud.aulasvirtuales.lms.quiz.internal.grading;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.regex.Pattern;

/** Número escrito por una persona: signo opcional y un solo separador decimal, coma o punto. Sin separadores de miles. */
final class NumberParse {

    private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d+([.,]\\d*)?|[.,]\\d+)");

    private NumberParse() {}

    static Optional<BigDecimal> parse(String text) {
        if (text == null) return Optional.empty();
        String s = text.strip();
        if (!NUMBER.matcher(s).matches()) return Optional.empty();
        s = s.replace(',', '.');
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        if (s.startsWith("+")) s = s.substring(1);
        return Optional.of(new BigDecimal(s));
    }
}
