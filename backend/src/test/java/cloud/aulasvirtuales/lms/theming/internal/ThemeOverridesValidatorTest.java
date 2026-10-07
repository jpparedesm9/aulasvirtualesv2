package cloud.aulasvirtuales.lms.theming.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ThemeOverridesValidatorTest {

    private final ThemeOverridesValidator validator = new ThemeOverridesValidator();

    @Test
    void acceptsKnownKeysWithValidValues() {
        assertThatCode(() -> validator.validate(Map.of(
                "colors", Map.of("primary", "#112233", "accent", "#ABCDEF"),
                "typography", Map.of("baseSizePx", 15, "fontFamily", "Lato, sans-serif"),
                "shape", Map.of("radiusPx", 0),
                "layout", Map.of("navStyle", "topbar", "density", "compact"),
                "darkMode", "dark"))).doesNotThrowAnyException();
    }

    @Test
    void rejectsUnknownKeysBadColorsAndOutOfRange() {
        assertThatThrownBy(() -> validator.validate(Map.of("colors", Map.of("primary", "red")))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> validator.validate(Map.of("colors", Map.of("brandX", "#112233")))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> validator.validate(Map.of("shape", Map.of("radiusPx", 99)))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> validator.validate(Map.of("typography", Map.of("baseSizePx", 8)))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> validator.validate(Map.of("layout", Map.of("navStyle", "floating")))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> validator.validate(Map.of("scripts", "alert(1)"))).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> validator.validate(Map.of("typography", Map.of("fontFamily", "x".repeat(300))))).isInstanceOf(DomainException.class);
    }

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
}
