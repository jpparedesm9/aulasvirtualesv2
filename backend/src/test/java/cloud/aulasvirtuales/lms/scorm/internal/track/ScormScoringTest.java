package cloud.aulasvirtuales.lms.scorm.internal.track;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.grading.AttemptGrades;
import cloud.aulasvirtuales.lms.scorm.internal.ScoreMethod;
import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring.AttemptTracks;
import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring.ScoResult;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ScormScoringTest {

    private static ScoResult sco(boolean done, String score) { return new ScoResult(done, score == null ? null : new BigDecimal(score)); }

    private static final List<ScoResult> TWO_PLUS_ONE = List.of(sco(true, "0.5"), sco(true, "0.9"), sco(false, null));

    private static Optional<BigDecimal> f(ScoreMethod m, List<ScoResult> scos) { return ScormScoring.attemptFraction(m, scos); }

    @Test
    void averageOfScosThatReportedAScore() {
        assertThat(f(ScoreMethod.AVERAGE, TWO_PLUS_ONE)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("0.7"));
    }

    @Test
    void highestOfReportedScores() {
        assertThat(f(ScoreMethod.HIGHEST, TWO_PLUS_ONE)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("0.9"));
    }

    @Test
    void sumOverTrackedScos() {
        assertThat(f(ScoreMethod.SUM, TWO_PLUS_ONE)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("0.4666667"));
    }

    @Test
    void completedScosOverTracked() {
        assertThat(f(ScoreMethod.COMPLETED_SCOS, TWO_PLUS_ONE)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("0.6666667"));
    }

    @Test
    void noScoreButAllDoneIsTheMaximum() {
        List<ScoResult> all = List.of(sco(true, null), sco(true, null));
        for (ScoreMethod m : new ScoreMethod[] {ScoreMethod.AVERAGE, ScoreMethod.HIGHEST, ScoreMethod.SUM}) {
            assertThat(f(m, all)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("1"));
        }
    }

    @Test
    void noScoreAndNotAllDoneHasNoGrade() {
        List<ScoResult> some = List.of(sco(true, null), sco(false, null));
        for (ScoreMethod m : new ScoreMethod[] {ScoreMethod.AVERAGE, ScoreMethod.HIGHEST, ScoreMethod.SUM}) {
            assertThat(f(m, some)).isEmpty();
        }
    }

    @Test
    void completedScosAlwaysHasAGrade() {
        assertThat(f(ScoreMethod.COMPLETED_SCOS, List.of(sco(false, null), sco(false, null))))
                .hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("0"));
    }

    @Test
    void failedIsNotDone() {
        Normalized failed = new Normalized(ScoCompletion.UNKNOWN, ScoSuccess.FAILED, null, null, null, null, null, -1, null);
        Normalized passed = new Normalized(ScoCompletion.UNKNOWN, ScoSuccess.PASSED, null, null, null, null, null, -1, null);
        assertThat(ScormScoring.finished(List.of(new ScoResult(failed.done(), null)))).isFalse();
        assertThat(ScormScoring.finished(List.of(new ScoResult(passed.done(), null)))).isTrue();
    }

    @Test
    void betweenAttemptsUsesAttemptGrades() {
        List<AttemptTracks> attempts = List.of(
                new AttemptTracks(1, List.of(sco(true, "0.4"))),
                new AttemptTracks(2, List.of(sco(false, null))),
                new AttemptTracks(3, List.of(sco(true, "0.8"))));
        BigDecimal ten = new BigDecimal("10.00");
        assertGrade(AttemptGrades.Method.HIGHEST, ten, attempts, "8");
        assertGrade(AttemptGrades.Method.AVERAGE, ten, attempts, "6");
        assertGrade(AttemptGrades.Method.FIRST, ten, attempts, "4");
        assertGrade(AttemptGrades.Method.LAST, ten, attempts, "8");
        assertGrade(AttemptGrades.Method.HIGHEST, new BigDecimal("20"), attempts, "16");
        assertThat(ScormScoring.grade(ScoreMethod.AVERAGE, AttemptGrades.Method.HIGHEST, ten,
                List.of(new AttemptTracks(1, List.of(sco(false, null)))))).isEmpty();
        assertThat(ScormScoring.grade(ScoreMethod.AVERAGE, AttemptGrades.Method.HIGHEST, ten, List.of())).isEmpty();
    }

    private static void assertGrade(AttemptGrades.Method am, BigDecimal max, List<AttemptTracks> attempts, String expected) {
        assertThat(ScormScoring.grade(ScoreMethod.AVERAGE, am, max, attempts))
                .hasValueSatisfying(v -> assertThat(v).as(am.name()).isEqualByComparingTo(expected));
    }

    @Test
    void assetOnlyPackageIsFinishedAndWorthTheMaximum() {
        assertThat(ScormScoring.finished(List.of())).isTrue();
        for (ScoreMethod m : ScoreMethod.values()) {
            assertThat(f(m, List.of())).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("1"));
        }
    }
}
