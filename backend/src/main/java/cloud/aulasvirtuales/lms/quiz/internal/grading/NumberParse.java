package cloud.aulasvirtuales.lms.quiz.internal.grading;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.regex.Pattern;

/** Número escrito por una persona: signo opcional y un solo separador decimal, coma o punto. Sin separadores de miles. */
final class NumberParse {

    private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d+([.,]\\d*)?|[.,]\\d+)");

    static final int MAX_PRECISION = 30;
    static final int MAX_SCALE = 20;
    private static final int MAX_LENGTH = 64;

    private NumberParse() {}

    /** Magnitud acotada (hasta 30 cifras, escala de -20 a 20) para que la aritmética de corrección sea barata. */
    static boolean withinBounds(BigDecimal value) {
        return value.precision() <= MAX_PRECISION && Math.abs((long) value.scale()) <= MAX_SCALE;
    }

    static Optional<BigDecimal> parse(String text) {
        if (text == null) return Optional.empty();
        String s = text.strip();
        if (s.length() > MAX_LENGTH || !NUMBER.matcher(s).matches()) return Optional.empty();
        s = s.replace(',', '.');
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        if (s.startsWith("+")) s = s.substring(1);
        BigDecimal value = new BigDecimal(s);
        return withinBounds(value) ? Optional.of(value) : Optional.empty();
    }
}
