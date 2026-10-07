package cloud.aulasvirtuales.lms.theming.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonMergeTest {

    @Test
    void deepMergeOverridesLeavesAndKeepsSiblings() {
        Map<String, Object> base = Map.of("colors", Map.of("primary", "#000000", "text", "#111111"), "darkMode", "auto");
        Map<String, Object> over = new HashMap<>();
        over.put("colors", Map.of("primary", "#ff0000"));
        Map<String, Object> merged = JsonMerge.deepMerge(base, over);
        @SuppressWarnings("unchecked") Map<String, Object> colors = (Map<String, Object>) merged.get("colors");
        assertThat(colors).containsEntry("primary", "#ff0000").containsEntry("text", "#111111");
        assertThat(merged).containsEntry("darkMode", "auto");
    }

    @Test
    void nullRemovesKeyAndInputsAreNotMutated() {
        Map<String, Object> base = Map.of("colors", Map.of("primary", "#000000", "text", "#111111"), "darkMode", "auto");
        Map<String, Object> over = new HashMap<>();
        over.put("darkMode", null);
        Map<String, Object> inner = new HashMap<>();
        inner.put("text", null);
        over.put("colors", inner);
        Map<String, Object> merged = JsonMerge.deepMerge(base, over);
        assertThat(merged).doesNotContainKey("darkMode");
        @SuppressWarnings("unchecked") Map<String, Object> colors = (Map<String, Object>) merged.get("colors");
        assertThat(colors).containsOnlyKeys("primary");
        assertThat(base).containsKey("darkMode");   // la base no se muta
    }

    @Test
    void nullOverridesYieldsCopyOfBase() {
        Map<String, Object> base = Map.of("darkMode", "auto");
        assertThat(JsonMerge.deepMerge(base, null)).isEqualTo(base).isNotSameAs(base);
    }
}
