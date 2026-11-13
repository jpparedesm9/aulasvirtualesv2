package cloud.aulasvirtuales.lms.quiz.internal.grading;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.math.BigDecimal;
import java.util.List;

/**
 * Forma del {@code jsonb data} de una pregunta; el discriminador {@code type} elige el record. Los {@code id} son estables entre
 * ediciones (uuid corto): recalificar compara por {@code id}.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = QuestionData.Choice.class, name = "choice"),
    @JsonSubTypes.Type(value = QuestionData.TrueFalse.class, name = "trueFalse"),
    @JsonSubTypes.Type(value = QuestionData.ShortAnswer.class, name = "shortAnswer"),
    @JsonSubTypes.Type(value = QuestionData.Numerical.class, name = "numerical"),
    @JsonSubTypes.Type(value = QuestionData.Matching.class, name = "matching"),
    @JsonSubTypes.Type(value = QuestionData.Ordering.class, name = "ordering"),
    @JsonSubTypes.Type(value = QuestionData.Essay.class, name = "essay"),
    @JsonSubTypes.Type(value = QuestionData.Description.class, name = "description")
})
public sealed interface QuestionData {

    /** {@code SINGLE_CHOICE} y {@code MULTI_CHOICE}. */
    record Choice(List<Option> options, boolean shuffle) implements QuestionData {
        public record Option(String id, String text, BigDecimal fraction, String feedbackMd) {}
    }

    record TrueFalse(boolean correct, String feedbackTrueMd, String feedbackFalseMd) implements QuestionData {}

    record ShortAnswer(List<Accepted> answers, boolean caseSensitive, boolean ignoreAccents) implements QuestionData {
        public record Accepted(String text, BigDecimal fraction, String feedbackMd) {}
    }

    record Numerical(List<NumAnswer> answers) implements QuestionData {
        public record NumAnswer(BigDecimal value, BigDecimal tolerance, BigDecimal fraction, String feedbackMd) {}
    }

    record Matching(List<Pair> pairs, List<String> distractors) implements QuestionData {
        public record Pair(String id, String prompt, String answer) {}
    }

    /** Los elementos van en el orden correcto. */
    record Ordering(List<OrderItem> items) implements QuestionData {
        public record OrderItem(String id, String text) {}
    }

    record Essay(Integer minWords, Integer maxWords, String graderInfoMd) implements QuestionData {}

    record Description() implements QuestionData {}
}
