package cloud.aulasvirtuales.lms.quiz.internal.grading;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Class: QuestionDataValidator
 *
 * Valida el {@code data} de una pregunta contra los límites de la entrega; los campos de error se nombran {@code data.} seguido de la
 * ruta del campo.
 */
public final class QuestionDataValidator {

    /**
     * Tolerancia de la suma de fracciones positivas de MULTI_CHOICE: los repartos de Moodle redondeados a 7 decimales se desvían de 1
     * en varias unidades del último decimal (1/6 ×6 = 1.0000002; 1/7 ×7 = 0.9999997).
     */
    static final BigDecimal SUM_TOLERANCE = new BigDecimal("0.00001");
    private static final int FEEDBACK_MAX = 5000;
    private static final int TEXT_MAX = 1000;
    private static final int MAX_ANSWERS = 20;

    private QuestionDataValidator() {}

    public static List<FieldError> validate(QuestionType type, QuestionData data) {
        List<FieldError> errors = new ArrayList<>();
        boolean matches = switch (type) {
            case SINGLE_CHOICE, MULTI_CHOICE -> data instanceof QuestionData.Choice;
            case TRUE_FALSE -> data instanceof QuestionData.TrueFalse;
            case SHORT_ANSWER -> data instanceof QuestionData.ShortAnswer;
            case NUMERICAL -> data instanceof QuestionData.Numerical;
            case MATCHING -> data instanceof QuestionData.Matching;
            case ORDERING -> data instanceof QuestionData.Ordering;
            case ESSAY -> data instanceof QuestionData.Essay;
            case DESCRIPTION -> data instanceof QuestionData.Description;
        };
        if (!matches) {
            errors.add(new FieldError("data", "invalid"));
            return errors;
        }
        switch (data) {
            case QuestionData.Choice c -> choice(type, c, errors);
            case QuestionData.TrueFalse t -> {
                if (t.correct() == null) errors.add(new FieldError("data.correct", "required"));
                feedback("data.feedbackTrueMd", t.feedbackTrueMd(), errors);
                feedback("data.feedbackFalseMd", t.feedbackFalseMd(), errors);
            }
            case QuestionData.ShortAnswer s -> shortAnswer(s, errors);
            case QuestionData.Numerical n -> numerical(n, errors);
            case QuestionData.Matching m -> matching(m, errors);
            case QuestionData.Ordering o -> ordering(o, errors);
            case QuestionData.Essay e -> essay(e, errors);
            case QuestionData.Description d -> {}
        }
        return errors;
    }

    private static void choice(QuestionType type, QuestionData.Choice data, List<FieldError> errors) {
        List<QuestionData.Choice.Option> options = data.options();
        if (options == null || options.size() < 2 || options.size() > 20) {
            errors.add(new FieldError("data.options", "size"));
            return;
        }
        Set<String> ids = new HashSet<>();
        BigDecimal positives = BigDecimal.ZERO;
        boolean hasOne = false;
        for (int i = 0; i < options.size(); i++) {
            QuestionData.Choice.Option o = options.get(i);
            String base = "data.options[" + i + "]";
            if (o == null) {
                errors.add(new FieldError(base, "required"));
                continue;
            }
            id(base + ".id", o.id(), ids, errors);
            text(base + ".text", o.text(), errors);
            feedback(base + ".feedbackMd", o.feedbackMd(), errors);
            if (fraction(base + ".fraction", o.fraction(), errors) && o.fraction() != null) {
                if (o.fraction().compareTo(BigDecimal.ONE) == 0) hasOne = true;
                if (o.fraction().signum() > 0) positives = positives.add(o.fraction());
            }
        }
        if (!errors.isEmpty()) return;
        if (type == QuestionType.SINGLE_CHOICE && !hasOne) {
            errors.add(new FieldError("data.options", "needs-full-credit"));
        } else if (type == QuestionType.MULTI_CHOICE && positives.subtract(BigDecimal.ONE).abs().compareTo(SUM_TOLERANCE) > 0) {
            errors.add(new FieldError("data.options", "positive-sum"));
        }
    }

    private static void shortAnswer(QuestionData.ShortAnswer data, List<FieldError> errors) {
        List<QuestionData.ShortAnswer.Accepted> answers = data.answers();
        if (answers == null || answers.isEmpty() || answers.size() > MAX_ANSWERS) {
            errors.add(new FieldError("data.answers", "size"));
            return;
        }
        boolean hasOne = false;
        for (int i = 0; i < answers.size(); i++) {
            QuestionData.ShortAnswer.Accepted a = answers.get(i);
            String base = "data.answers[" + i + "]";
            if (a == null) {
                errors.add(new FieldError(base, "required"));
                continue;
            }
            text(base + ".text", a.text(), errors);
            feedback(base + ".feedbackMd", a.feedbackMd(), errors);
            if (fraction(base + ".fraction", a.fraction(), errors) && a.fraction() != null && a.fraction().compareTo(BigDecimal.ONE) == 0) hasOne = true;
        }
        if (errors.isEmpty() && !hasOne) errors.add(new FieldError("data.answers", "needs-full-credit"));
    }

    private static void numerical(QuestionData.Numerical data, List<FieldError> errors) {
        List<QuestionData.Numerical.NumAnswer> answers = data.answers();
        if (answers == null || answers.isEmpty() || answers.size() > MAX_ANSWERS) {
            errors.add(new FieldError("data.answers", "size"));
            return;
        }
        boolean hasOne = false;
        for (int i = 0; i < answers.size(); i++) {
            QuestionData.Numerical.NumAnswer a = answers.get(i);
            String base = "data.answers[" + i + "]";
            if (a == null) {
                errors.add(new FieldError(base, "required"));
                continue;
            }
            if (a.value() == null) errors.add(new FieldError(base + ".value", "required"));
            else if (!NumberParse.withinBounds(a.value())) errors.add(new FieldError(base + ".value", "magnitude"));
            if (a.tolerance() != null && a.tolerance().signum() < 0) errors.add(new FieldError(base + ".tolerance", "negative"));
            else if (a.tolerance() != null && !NumberParse.withinBounds(a.tolerance())) errors.add(new FieldError(base + ".tolerance", "magnitude"));
            feedback(base + ".feedbackMd", a.feedbackMd(), errors);
            if (fraction(base + ".fraction", a.fraction(), errors) && a.fraction() != null && a.fraction().compareTo(BigDecimal.ONE) == 0) hasOne = true;
        }
        if (errors.isEmpty() && !hasOne) errors.add(new FieldError("data.answers", "needs-full-credit"));
    }

    private static void matching(QuestionData.Matching data, List<FieldError> errors) {
        List<QuestionData.Matching.Pair> pairs = data.pairs();
        if (pairs == null || pairs.size() < 2 || pairs.size() > 20) {
            errors.add(new FieldError("data.pairs", "size"));
        } else {
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < pairs.size(); i++) {
                String base = "data.pairs[" + i + "]";
                QuestionData.Matching.Pair p = pairs.get(i);
                if (p == null) {
                    errors.add(new FieldError(base, "required"));
                    continue;
                }
                id(base + ".id", p.id(), ids, errors);
                text(base + ".prompt", p.prompt(), errors);
                text(base + ".answer", p.answer(), errors);
            }
        }
        List<String> distractors = data.distractors();
        if (distractors == null) return;
        if (distractors.size() > 10) errors.add(new FieldError("data.distractors", "size"));
        for (int i = 0; i < distractors.size(); i++) text("data.distractors[" + i + "]", distractors.get(i), errors);
    }

    private static void ordering(QuestionData.Ordering data, List<FieldError> errors) {
        List<QuestionData.Ordering.OrderItem> items = data.items();
        if (items == null || items.size() < 2 || items.size() > 20) {
            errors.add(new FieldError("data.items", "size"));
            return;
        }
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < items.size(); i++) {
            QuestionData.Ordering.OrderItem item = items.get(i);
            if (item == null) {
                errors.add(new FieldError("data.items[" + i + "]", "required"));
                continue;
            }
            id("data.items[" + i + "].id", item.id(), ids, errors);
            text("data.items[" + i + "].text", item.text(), errors);
        }
    }

    private static void essay(QuestionData.Essay data, List<FieldError> errors) {
        Integer min = data.minWords();
        Integer max = data.maxWords();
        if (min != null && (min < 1 || min > 10_000)) errors.add(new FieldError("data.minWords", "range"));
        if (max != null && (max < 1 || max > 10_000)) errors.add(new FieldError("data.maxWords", "range"));
        if (errors.isEmpty() && min != null && max != null && min > max) errors.add(new FieldError("data.minWords", "above-max"));
        feedback("data.graderInfoMd", data.graderInfoMd(), errors);
    }

    private static void id(String field, String id, Set<String> seen, List<FieldError> errors) {
        if (id == null || id.isBlank()) errors.add(new FieldError(field, "required"));
        else if (!seen.add(id)) errors.add(new FieldError(field, "duplicate"));
    }

    private static void text(String field, String text, List<FieldError> errors) {
        if (text == null || text.isBlank() || text.length() > TEXT_MAX) errors.add(new FieldError(field, "length"));
    }

    private static void feedback(String field, String md, List<FieldError> errors) {
        if (md != null && md.length() > FEEDBACK_MAX) errors.add(new FieldError(field, "length"));
    }

    /** De -1 a 1 con hasta 7 decimales. Devuelve si el valor es válido. */
    private static boolean fraction(String field, BigDecimal fraction, List<FieldError> errors) {
        if (fraction == null) {
            errors.add(new FieldError(field, "required"));
            return false;
        }
        boolean inRange = fraction.compareTo(BigDecimal.ONE.negate()) >= 0 && fraction.compareTo(BigDecimal.ONE) <= 0;
        if (!inRange || fraction.stripTrailingZeros().scale() > Graders.SCALE) {
            errors.add(new FieldError(field, "range"));
            return false;
        }
        return true;
    }
}
