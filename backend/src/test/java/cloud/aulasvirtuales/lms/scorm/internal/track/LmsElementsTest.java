package cloud.aulasvirtuales.lms.scorm.internal.track;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScormVersion;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LmsElementsTest {

    @Test
    void lmsManagedElementsAreIgnored() {
        Map<String, String> in = new LinkedHashMap<>();
        for (String k : new String[] {"cmi.core.total_time", "cmi.core.student_id", "cmi.learner_id", "cmi.mode", "cmi.credit",
                "cmi.entry", "cmi.launch_data", "cmi.completion_threshold", "cmi.total_time", "cmi.core.lesson_mode",
                "cmi.core.credit", "cmi.student_data.mastery_score", "cmi.scaled_passing_score"}) {
            in.put(k, "x");
        }
        in.put("cmi.suspend_data", "ok");
        assertThat(LmsElements.accepted(ScormVersion.V2004, in)).containsOnlyKeys("cmi.suspend_data");
        assertThat(LmsElements.accepted(ScormVersion.V12, in)).containsOnlyKeys("cmi.suspend_data");
    }

    @Test
    void invalidNamesAreIgnored() {
        Map<String, String> in = new LinkedHashMap<>();
        in.put("evil", "x");
        in.put("cmi.", "x");
        in.put("cmi.a b", "x");
        in.put("cmi." + "a".repeat(251), "x");
        in.put("cmi." + "a".repeat(250), "x");
        in.put("cmi.core.lesson_status", "completed");
        in.put("cmi.core.score.raw", null);
        assertThat(LmsElements.accepted(ScormVersion.V12, in)).containsOnlyKeys("cmi." + "a".repeat(250), "cmi.core.lesson_status");
    }

    @Test
    void keepsInsertionOrder() {
        Map<String, String> in = new LinkedHashMap<>();
        in.put("cmi.z", "1");
        in.put("cmi.a", "2");
        assertThat(LmsElements.accepted(ScormVersion.V12, in).keySet()).containsExactly("cmi.z", "cmi.a");
    }
}
