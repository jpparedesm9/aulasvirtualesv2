package cloud.aulasvirtuales.lms.scorm.internal.track;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScormVersion;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CmiNormalizerTest {

    private static final ScormVersion V12 = ScormVersion.V12;
    private static final ScormVersion V04 = ScormVersion.V2004;
    private static final Thresholds NONE = Thresholds.NONE;

    private static BigDecimal bd(String s) { return new BigDecimal(s); }

    private static Normalized n12(Map<String, String> cmi) { return CmiNormalizer.normalize(V12, cmi, NONE); }

    private static LaunchContext ctx(LaunchMode mode, long total) { return new LaunchContext("u1", "Ana", mode, total, null); }

    @Test
    void lessonStatus12MapsToCompletionAndSuccess() {
        Object[][] rows = {
                {"completed", ScoCompletion.COMPLETED, ScoSuccess.UNKNOWN},
                {"passed", ScoCompletion.COMPLETED, ScoSuccess.PASSED},
                {"failed", ScoCompletion.UNKNOWN, ScoSuccess.FAILED},
                {"incomplete", ScoCompletion.INCOMPLETE, ScoSuccess.UNKNOWN},
                {"browsed", ScoCompletion.INCOMPLETE, ScoSuccess.UNKNOWN},
                {"not attempted", ScoCompletion.NOT_ATTEMPTED, ScoSuccess.UNKNOWN},
                {"", ScoCompletion.NOT_ATTEMPTED, ScoSuccess.UNKNOWN},
                {"weird", ScoCompletion.UNKNOWN, ScoSuccess.UNKNOWN}};
        for (Object[] r : rows) {
            Normalized n = n12(Map.of("cmi.core.lesson_status", (String) r[0]));
            assertThat(n.completion()).as((String) r[0]).isEqualTo(r[1]);
            assertThat(n.success()).as((String) r[0]).isEqualTo(r[2]);
        }
        assertThat(n12(Map.of()).completion()).isEqualTo(ScoCompletion.NOT_ATTEMPTED);
        assertThat(n12(Map.of("cmi.core.lesson_status", "completed")).done()).isTrue();
        assertThat(n12(Map.of("cmi.core.lesson_status", "failed")).done()).isFalse();
    }

    @Test
    void rawWithoutRangeIsOverHundredIn12() {
        Normalized n = n12(Map.of("cmi.core.lesson_status", "completed", "cmi.core.score.raw", "85"));
        assertThat(n.score()).isEqualByComparingTo("0.85");
        assertThat(n.completion()).isEqualTo(ScoCompletion.COMPLETED);
        assertThat(n.done()).isTrue();
    }

    @Test
    void masteryScoreTurnsCompletedIntoPassedOrFailed() {
        Thresholds t = new Thresholds(bd("80"), null, null);
        Map<String, String> pass = Map.of("cmi.core.lesson_status", "completed", "cmi.core.score.raw", "85");
        Normalized ok = CmiNormalizer.normalize(V12, pass, t);
        assertThat(ok.success()).isEqualTo(ScoSuccess.PASSED);
        assertThat(ok.done()).isTrue();
        Thresholds t90 = new Thresholds(bd("90"), null, null);
        Normalized ko = CmiNormalizer.normalize(V12, pass, t90);
        assertThat(ko.success()).isEqualTo(ScoSuccess.FAILED);
        assertThat(ko.done()).isFalse();
        assertThat(ko.score()).isEqualByComparingTo("0.85");
    }

    @Test
    void masteryScoreDoesNotOverrideAnExplicitPassedOrFailed() {
        Thresholds t = new Thresholds(bd("90"), null, null);
        Normalized n = CmiNormalizer.normalize(V12, Map.of("cmi.core.lesson_status", "passed", "cmi.core.score.raw", "50"), t);
        assertThat(n.success()).isEqualTo(ScoSuccess.PASSED);
    }

    @Test
    void scaledWinsIn2004AndIsClamped() {
        assertThat(CmiNormalizer.normalize(V04, Map.of("cmi.score.scaled", "1.4", "cmi.score.raw", "10"), NONE).score())
                .isEqualByComparingTo("1");
        assertThat(CmiNormalizer.normalize(V04, Map.of("cmi.score.scaled", "-0.2"), NONE).score()).isEqualByComparingTo("0");
        assertThat(CmiNormalizer.normalize(V04, Map.of("cmi.score.scaled", "0.5", "cmi.score.raw", "10"), NONE).score())
                .isEqualByComparingTo("0.5");
        assertThat(CmiNormalizer.normalize(V04, Map.of("cmi.score.scaled", "0.5"), NONE).score().scale()).isEqualTo(7);
    }

    @Test
    void rawWithRangeIsRescaled() {
        Normalized n = n12(Map.of("cmi.core.score.raw", "15", "cmi.core.score.min", "10", "cmi.core.score.max", "20"));
        assertThat(n.score()).isEqualByComparingTo("0.5");
        assertThat(CmiNormalizer.normalize(V04, Map.of("cmi.score.raw", "5", "cmi.score.max", "10"), NONE).score())
                .isEqualByComparingTo("0.5");
    }

    @Test
    void emptyRangeHasNoScore() {
        assertThat(n12(Map.of("cmi.core.score.raw", "5", "cmi.core.score.min", "10", "cmi.core.score.max", "10")).score()).isNull();
        assertThat(n12(Map.of("cmi.core.score.raw", "5", "cmi.core.score.max", "0")).score()).isNull();
        assertThat(n12(Map.of("cmi.core.score.raw", "abc")).score()).isNull();
        assertThat(n12(Map.of()).score()).isNull();
    }

    @Test
    void hostileNumbersAreAbsentAndFast() {
        java.time.Duration limit = java.time.Duration.ofSeconds(1);
        for (String bad : new String[] {"1e400", "1e100000000", "1e999999999", "1e-100000000", "NaN", "Infinity", "9".repeat(80)}) {
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(limit, () -> {
                Normalized n = CmiNormalizer.normalize(V12, Map.of("cmi.core.score.raw", bad, "cmi.core.score.max", bad), NONE);
                assertThat(n.score()).as(bad).isNull();
                assertThat(n.raw()).as(bad).isNull();
                Normalized m = CmiNormalizer.normalize(V04, Map.of("cmi.score.scaled", bad, "cmi.progress_measure", bad), NONE);
                assertThat(m.score()).as(bad).isNull();
            });
        }
    }

    @Test
    void missingLearnerIsNotWrittenAsNull() {
        Map<String, String> m = CmiNormalizer.launchCmi(V12, Map.of(), NONE, new LaunchContext(null, null, LaunchMode.NORMAL, 0, null));
        assertThat(m).doesNotContainKeys("cmi.core.student_id", "cmi.core.student_name").doesNotContainValue(null);
    }

    @Test
    void progressMeasureDecidesCompletionWithThreshold() {
        Thresholds t = new Thresholds(null, bd("0.8"), null);
        Map<String, String> low = Map.of("cmi.completion_status", "completed", "cmi.progress_measure", "0.79");
        assertThat(CmiNormalizer.normalize(V04, low, t).completion()).isEqualTo(ScoCompletion.INCOMPLETE);
        Map<String, String> high = Map.of("cmi.completion_status", "incomplete", "cmi.progress_measure", "0.8");
        assertThat(CmiNormalizer.normalize(V04, high, t).completion()).isEqualTo(ScoCompletion.COMPLETED);
        assertThat(CmiNormalizer.normalize(V04, low, NONE).completion()).isEqualTo(ScoCompletion.COMPLETED);
    }

    @Test
    void scaledPassingScoreDecidesSuccess() {
        Thresholds t = new Thresholds(null, null, bd("0.7"));
        assertThat(CmiNormalizer.normalize(V04, Map.of("cmi.success_status", "passed", "cmi.score.scaled", "0.6"), t).success())
                .isEqualTo(ScoSuccess.FAILED);
        assertThat(CmiNormalizer.normalize(V04, Map.of("cmi.success_status", "unknown", "cmi.score.scaled", "0.7"), t).success())
                .isEqualTo(ScoSuccess.PASSED);
        assertThat(CmiNormalizer.normalize(V04, Map.of("cmi.success_status", "passed"), t).success()).isEqualTo(ScoSuccess.PASSED);
    }

    @Test
    void vocabulary2004AndSessionAndExit() {
        Normalized n = CmiNormalizer.normalize(V04, Map.of("cmi.completion_status", "bogus", "cmi.success_status", "bogus",
                "cmi.session_time", "PT1M", "cmi.exit", "suspend"), NONE);
        assertThat(n.completion()).isEqualTo(ScoCompletion.UNKNOWN);
        assertThat(n.success()).isEqualTo(ScoSuccess.UNKNOWN);
        assertThat(n.sessionSeconds()).isEqualTo(60);
        assertThat(n.exit()).isEqualTo("suspend");
        Normalized none = n12(Map.of());
        assertThat(none.sessionSeconds()).isEqualTo(-1);
        assertThat(none.exit()).isNull();
    }

    @Test
    void launchCmiResumesWhenSuspendedOrWithData() {
        LaunchContext c = ctx(LaunchMode.NORMAL, 0);
        assertThat(CmiNormalizer.launchCmi(V12, Map.of(), NONE, c)).containsEntry("cmi.core.entry", "ab-initio");
        assertThat(CmiNormalizer.launchCmi(V12, Map.of("cmi.core.exit", "suspend"), NONE, c)).containsEntry("cmi.core.entry", "resume");
        assertThat(CmiNormalizer.launchCmi(V12, Map.of("cmi.suspend_data", "abc"), NONE, c)).containsEntry("cmi.core.entry", "resume");
        assertThat(CmiNormalizer.launchCmi(V12, Map.of("cmi.core.lesson_location", "p3", "cmi.core.exit", ""), NONE, c))
                .containsEntry("cmi.core.entry", "resume");
        assertThat(CmiNormalizer.launchCmi(V12, Map.of("cmi.core.exit", "time-out", "cmi.suspend_data", "abc"), NONE, c))
                .containsEntry("cmi.core.entry", "");
        assertThat(CmiNormalizer.launchCmi(V12, Map.of("cmi.core.lesson_status", "completed"), NONE, c)).containsEntry("cmi.core.entry", "");
        assertThat(CmiNormalizer.launchCmi(V04, Map.of(), NONE, c)).containsEntry("cmi.entry", "ab-initio");
        assertThat(CmiNormalizer.launchCmi(V04, Map.of("cmi.exit", "suspend"), NONE, c)).containsEntry("cmi.entry", "resume");
        assertThat(CmiNormalizer.launchCmi(V04, Map.of("cmi.location", "x"), NONE, c)).containsEntry("cmi.entry", "resume");
        assertThat(CmiNormalizer.launchCmi(V04, Map.of("cmi.exit", "normal", "cmi.suspend_data", "a"), NONE, c)).containsEntry("cmi.entry", "");
    }

    @Test
    void launchCmiIsBrowseAndNoCreditInPreview() {
        Map<String, String> m = CmiNormalizer.launchCmi(V12, Map.of(), NONE, ctx(LaunchMode.PREVIEW, 0));
        assertThat(m).containsEntry("cmi.core.lesson_mode", "browse").containsEntry("cmi.core.credit", "no-credit");
        Map<String, String> m4 = CmiNormalizer.launchCmi(V04, Map.of(), NONE, ctx(LaunchMode.PREVIEW, 0));
        assertThat(m4).containsEntry("cmi.mode", "browse").containsEntry("cmi.credit", "no-credit");
    }

    @Test
    void reviewIsReviewAndNoCredit() {
        Map<String, String> m = CmiNormalizer.launchCmi(V12, Map.of(), NONE, ctx(LaunchMode.REVIEW, 0));
        assertThat(m).containsEntry("cmi.core.lesson_mode", "review").containsEntry("cmi.core.credit", "no-credit");
        Map<String, String> m4 = CmiNormalizer.launchCmi(V04, Map.of(), NONE, ctx(LaunchMode.REVIEW, 0));
        assertThat(m4).containsEntry("cmi.mode", "review").containsEntry("cmi.credit", "no-credit");
        Map<String, String> n = CmiNormalizer.launchCmi(V12, Map.of(), NONE, ctx(LaunchMode.NORMAL, 0));
        assertThat(n).containsEntry("cmi.core.lesson_mode", "normal").containsEntry("cmi.core.credit", "credit");
    }

    @Test
    void lmsManagedElementsCarryTotalTimeAndThresholds() {
        LaunchContext c = new LaunchContext("u1", "Ana", LaunchMode.NORMAL, 5405, "datos");
        Map<String, String> stored = Map.of("cmi.core.total_time", "9999:00:00", "cmi.core.student_id", "otro", "cmi.suspend_data", "s");
        Map<String, String> m12 = CmiNormalizer.launchCmi(V12, stored, new Thresholds(bd("80.00"), null, null), c);
        assertThat(m12).containsEntry("cmi.core.total_time", "0001:30:05").containsEntry("cmi.student_data.mastery_score", "80")
                .containsEntry("cmi.core.student_id", "u1").containsEntry("cmi.core.student_name", "Ana")
                .containsEntry("cmi.launch_data", "datos").containsEntry("cmi.suspend_data", "s");
        Map<String, String> m04 = CmiNormalizer.launchCmi(V04, Map.of(), new Thresholds(null, bd("0.80"), bd("0.5")), c);
        assertThat(m04).containsEntry("cmi.total_time", "PT1H30M5S").containsEntry("cmi.completion_threshold", "0.8")
                .containsEntry("cmi.scaled_passing_score", "0.5").containsEntry("cmi.learner_id", "u1")
                .containsEntry("cmi.learner_name", "Ana").containsEntry("cmi.launch_data", "datos");
        Map<String, String> bare = CmiNormalizer.launchCmi(V04, Map.of(), NONE, ctx(LaunchMode.NORMAL, 0));
        assertThat(bare).doesNotContainKeys("cmi.completion_threshold", "cmi.scaled_passing_score", "cmi.launch_data")
                .containsEntry("cmi.total_time", "PT0S");
    }
}
