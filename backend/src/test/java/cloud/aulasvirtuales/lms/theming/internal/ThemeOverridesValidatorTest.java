package cloud.aulasvirtuales.lms.theming.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ThemeOverridesValidatorTest {

    private final ThemeOverridesValidator v = new ThemeOverridesValidator();

    /** DomainException lleva el código en el mensaje y el detalle («ruta: motivo») en args[0]. */
    private static void assertRejected(Runnable call, String path) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.THEME_INVALID);
                    assertThat(e.args()[0].toString()).startsWith(path);
                });
    }

    @Test
    void acceptsSemanticColorOverride() {
        assertThatCode(() -> v.validate(Map.of("color", Map.of("accent", Map.of("default", "#112233", "hover", "#001122")))))
                .doesNotThrowAnyException();
    }

    @Test
    void acceptsFontsFromClosedListAndNumericRanges() {
        assertThatCode(() -> v.validate(Map.of(
                "font", Map.of("sans", "IBM Plex Sans", "display", "Merriweather", "baseSizePx", 16),
                "radius", Map.of("xl", 24, "2xl", 32),
                "shadow", Map.of("focusRing", "rgba(93,84,232,0.18)"),
                "layout", Map.of("navStyle", "topbar", "density", "compact", "sidebarWidthPx", 240),
                "colorScheme", "dark"))).doesNotThrowAnyException();
    }

    @Test
    void rejectsUnknownColorGroupWithPath() {
        assertRejected(() -> v.validate(Map.of("color", Map.of("brand", Map.of("default", "#112233")))), "color.brand");
    }

    @Test
    void rejectsUnknownColorKeyWithFullPath() {
        assertRejected(() -> v.validate(Map.of("color", Map.of("bg", Map.of("foo", "#112233")))), "color.bg.foo");
    }

    @Test
    void rejectsNonHexColor() {
        assertRejected(() -> v.validate(Map.of("color", Map.of("bg", Map.of("app", "#ggg")))), "color.bg.app");
    }

    @Test
    void rejectsFontOutsideClosedList() {
        assertRejected(() -> v.validate(Map.of("font", Map.of("sans", "Comic Sans MS"))), "font.sans");
    }

    @Test
    void rejectsLegacySchemaKeys() {
        assertRejected(() -> v.validate(Map.of("colors", Map.of("primary", "#112233"))), "colors");
        assertRejected(() -> v.validate(Map.of("colorScheme", "auto")), "colorScheme");
    }

    @Test
    void rejectsOutOfRangeAndFractionalNumbers() {
        assertRejected(() -> v.validate(Map.of("radius", Map.of("xl", 33))), "radius.xl");
        assertRejected(() -> v.validate(Map.of("font", Map.of("baseSizePx", 15.5))), "font.baseSizePx");
        assertRejected(() -> v.validate(Map.of("layout", Map.of("sidebarWidthPx", 199))), "layout.sidebarWidthPx");
        assertRejected(() -> v.validate(Map.of("radius", Map.of("md", 4294967296L))), "radius.md");
    }

    @Test
    void rejectsFocusRingWithSpacesOrNonRgba() {
        assertRejected(() -> v.validate(Map.of("shadow", Map.of("focusRing", "rgba(93, 84, 232, 0.18)"))), "shadow.focusRing");
        assertRejected(() -> v.validate(Map.of("shadow", Map.of("focusRing", "#5d54e8"))), "shadow.focusRing");
    }
}
