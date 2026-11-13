package cloud.aulasvirtuales.lms.quiz.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.quiz.internal.QuizGrades.AttemptGrade;
import cloud.aulasvirtuales.lms.quiz.internal.QuizGrades.GradeMethod;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** La nota de un intento y la del cuestionario con cada método, sobre {@code max_points}. */
class QuizGradesTest {

    private static final BigDecimal TEN = new BigDecimal("10.00");

    private static AttemptGrade a(int number, String points, String max) {
        return new AttemptGrade(number, new BigDecimal(points), new BigDecimal(max));
    }

    private static final List<AttemptGrade> THREE = List.of(a(2, "3", "4"), a(1, "1", "4"), a(3, "2", "4"));

    @Test
    void anAttemptIsItsPointsOverItsMaxScaledToTheQuiz() {
        assertThat(QuizGrades.attemptGrade(new BigDecimal("2"), new BigDecimal("3"), TEN)).isEqualByComparingTo("6.6666667");
        assertThat(QuizGrades.attemptGrade(new BigDecimal("2"), new BigDecimal("3"), new BigDecimal("20"))).isEqualByComparingTo("13.3333333");
        assertThat(QuizGrades.attemptGrade(BigDecimal.ZERO, BigDecimal.ZERO, TEN)).isEqualByComparingTo("0");
    }

    @Test
    void eachMethod() {
        assertThat(QuizGrades.grade(GradeMethod.HIGHEST, THREE, TEN)).hasValueSatisfying(g -> assertThat(g).isEqualByComparingTo("7.5"));
        assertThat(QuizGrades.grade(GradeMethod.AVERAGE, THREE, TEN)).hasValueSatisfying(g -> assertThat(g).isEqualByComparingTo("5"));
        assertThat(QuizGrades.grade(GradeMethod.FIRST, THREE, TEN)).hasValueSatisfying(g -> assertThat(g).isEqualByComparingTo("2.5"));
        assertThat(QuizGrades.grade(GradeMethod.LAST, THREE, TEN)).hasValueSatisfying(g -> assertThat(g).isEqualByComparingTo("5"));
    }

    @Test
    void changingMaxPointsRescalesEveryMethod() {
        BigDecimal twenty = new BigDecimal("20.00");
        for (GradeMethod m : GradeMethod.values()) {
            BigDecimal onTen = QuizGrades.grade(m, THREE, TEN).orElseThrow();
            assertThat(QuizGrades.grade(m, THREE, twenty)).as(m.name())
                    .hasValueSatisfying(g -> assertThat(g).isEqualByComparingTo(onTen.multiply(BigDecimal.TWO)));
        }
        // 1 de 3 sobre 7,5 puntos, con los decimales exactos (solo se redondea al mostrar)
        assertThat(QuizGrades.grade(GradeMethod.LAST, List.of(a(1, "1", "3")), new BigDecimal("7.50")))
                .hasValueSatisfying(g -> assertThat(g).isEqualByComparingTo("2.5"));
    }

    @Test
    void withoutGradedAttemptsThereIsNoGrade() {
        for (GradeMethod m : GradeMethod.values()) assertThat(QuizGrades.grade(m, List.of(), TEN)).isEmpty();
    }
}
