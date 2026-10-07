package cloud.aulasvirtuales.lms.theming.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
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

    private static void assertInvalid(ThemeOverridesValidator v, Map<String, Object> overrides) {
        assertThatThrownBy(() -> v.validate(overrides)).isInstanceOf(DomainException.class);
    }

    @Test
    void fontFamilyUsesAllowlist() {
        assertThatCode(() -> validator.validate(Map.of("typography", Map.of(
                "fontFamily", "Inter, system-ui, sans-serif", "headingFontFamily", "\"Source Sans 3\", serif")))).doesNotThrowAnyException();
        for (String bad : new String[] {"</style><script>", "x} @import url(//evil)", "a\\b", "a\nb", "url(x)", "a;b", "a{b", "a/*b", "", "   "}) {
            assertInvalid(validator, Map.of("typography", Map.of("fontFamily", bad)));
            assertInvalid(validator, Map.of("typography", Map.of("headingFontFamily", bad)));
        }
    }

    @Test
    void numericRangesAreStrictIntegers() {
        assertInvalid(validator, Map.of("typography", Map.of("baseSizePx", 4294967296L)));   // intValue() daría 0
        assertInvalid(validator, Map.of("typography", Map.of("baseSizePx", 20.9)));
        assertInvalid(validator, Map.of("typography", Map.of("baseSizePx", Double.NaN)));
        assertInvalid(validator, Map.of("typography", Map.of("baseSizePx", "16")));
        assertInvalid(validator, Map.of("shape", Map.of("radiusPx", -1)));
        assertThatCode(() -> validator.validate(Map.of("typography", Map.of("baseSizePx", 20)))).doesNotThrowAnyException();
        assertThatCode(() -> validator.validate(Map.of("shape", Map.of("radiusPx", 32)))).doesNotThrowAnyException();
    }
}
