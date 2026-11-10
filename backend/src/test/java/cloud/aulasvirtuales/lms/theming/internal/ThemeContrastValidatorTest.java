package cloud.aulasvirtuales.lms.theming.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.theming.internal.ThemeContrastValidator.Violation;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ThemeContrastValidatorTest {

    private final ThemeContrastValidator v = new ThemeContrastValidator();

    /** Colores del tema {@code aulas} (V7), sin los de la familia {@code inverse}/{@code disabled}, que no se evalúan. */
    private static Map<String, Object> aulas() {
        return Map.of("color", Map.of(
                "bg", Map.of("app", "#fbfbfa", "surface", "#ffffff", "sunken", "#f7f7f5", "elevated", "#ffffff", "sidebar", "#f7f7f5"),
                "fg", Map.of("primary", "#1f1f1d", "default", "#2f2f2c", "muted", "#6b6b64", "subtle", "#8c8c84",
                        "onBrand", "#ffffff", "onStrong", "#ffffff", "link", "#4b41d4", "linkHover", "#3d36ad"),
                "border", Map.of("focus", "#5d54e8"),
                "fill", Map.of("strong", "#2f2f2c", "strongHover", "#1f1f1d"),
                "accent", Map.of("default", "#5d54e8", "hover", "#4b41d4"),
                "status", Map.ofEntries(
                        Map.entry("success", "#12b76a"), Map.entry("successSoft", "#ecfdf3"),
                        Map.entry("info", "#2e90fa"), Map.entry("infoSoft", "#eff8ff"),
                        Map.entry("warning", "#f79009"), Map.entry("warningSoft", "#fffaeb"),
                        Map.entry("danger", "#f04438"), Map.entry("dangerSoft", "#fef3f2"),
                        Map.entry("xp", "#e8a300"), Map.entry("xpSoft", "#fff8e1"))));
    }

    private static Map<String, Object> withMuted(String muted) {
        return JsonMerge.deepMerge(aulas(), Map.of("color", Map.of("fg", Map.of("muted", muted))));
    }

    private static Map<String, Object> withoutMuted() {
        return JsonMerge.deepMerge(aulas(), nullMuted());
    }

    private static Map<String, Object> nullMuted() {
        Map<String, Object> fg = new java.util.HashMap<>();
        fg.put("muted", null);
        return Map.of("color", Map.of("fg", fg));
    }

    static Stream<Arguments> cases() throws Exception {
        try (InputStream in = ThemeContrastValidatorTest.class.getResourceAsStream("/theming/contrast-cases.json")) {
            JsonNode root = JsonMapper.builder().build().readTree(in);
            return root.valueStream().map(n -> Arguments.of(n.get("a").asString(), n.get("b").asString(), n.get("ratio").asDouble()));
        }
    }

    static Stream<Arguments> meetsCases() throws Exception {
        try (InputStream in = ThemeContrastValidatorTest.class.getResourceAsStream("/theming/contrast-cases.json")) {
            JsonNode root = JsonMapper.builder().build().readTree(in);
            return root.valueStream().filter(n -> n.has("meets45"))
                    .map(n -> Arguments.of(n.get("a").asString(), n.get("b").asString(), n.get("meets45").asBoolean()));
        }
    }

    /** El umbral se decide con la razón sin redondear: #007eb7 sobre blanco es 4,4986 (se muestra 4,5) y no cumple 4,5. */
    @ParameterizedTest
    @MethodSource("meetsCases")
    void thresholdUsesTheUnroundedRatio(String a, String b, boolean meets45) {
        assertThat(ThemeContrastValidator.meets(a, b, 4.5)).isEqualTo(meets45);
    }

    @ParameterizedTest
    @MethodSource("cases")
    void ratioMatchesSharedCases(String a, String b, double ratio) {
        assertThat(ThemeContrastValidator.ratio(a, b)).isCloseTo(ratio, within(0.005));
    }

    @Test
    void aulasPassesContrast() {
        assertThat(v.check(aulas())).isEmpty();
    }

    @Test
    void flagsMutedTextOnSurface() {
        assertThat(v.check(withMuted("#bbbbbb")))
                .anyMatch(x -> x.path().equals("color.fg.muted") && x.against().equals("color.bg.surface") && x.min() == 4.5);
    }

    @Test
    void skipsColorThatIsNotHex() {
        Map<String, Object> rojo = withMuted("rojo");
        assertThatCode(() -> v.check(rojo)).doesNotThrowAnyException();
        assertThat(v.check(rojo)).noneMatch(x -> x.path().equals("color.fg.muted"));
        Map<String, Object> ausente = withoutMuted();
        assertThatCode(() -> v.check(ausente)).doesNotThrowAnyException();
        assertThat(v.check(ausente)).noneMatch(x -> x.path().equals("color.fg.muted"));
    }

    @Test
    void introducedIgnoresWhatAlreadyFailedTheSame() {
        Map<String, Object> failing = withMuted("#bbbbbb");
        assertThat(v.introduced(failing, failing)).isEmpty();
    }

    @Test
    void introducedCatchesAWorsenedPair() {
        assertThat(v.introduced(withMuted("#999999"), withMuted("#bbbbbb"))).extracting(Violation::path).contains("color.fg.muted");
    }

    @Test
    void introducedAcceptsAnImprovementThatStillFails() {
        assertThat(v.introduced(withMuted("#bbbbbb"), withMuted("#999999"))).isEmpty();
    }

    @Test
    void errorsHaveOneEntryPerPathWithItsWorstPairAndNoColon() {
        List<Map<String, String>> errors = ThemeContrastValidator.toErrors(v.check(withMuted("#bbbbbb")));
        assertThat(errors).filteredOn(e -> e.get("field").equals("color.fg.muted")).hasSize(1);
        Map<String, String> muted = errors.stream().filter(e -> e.get("field").equals("color.fg.muted")).findFirst().orElseThrow();
        assertThat(muted.get("message")).startsWith("contraste 1,").contains(" a 1 sobre bg.").endsWith("(mínimo 4,5 a 1)");
        assertThat(errors).allSatisfy(e -> assertThat(e.get("message")).doesNotContain(":"));
    }

    @Test
    void messageUsesDecimalCommaAndTrimsZeros() {
        assertThat(ThemeContrastValidator.message(new Violation("color.fg.muted", "color.bg.surface", 2.1, 4.5)))
                .isEqualTo("contraste 2,1 a 1 sobre bg.surface (mínimo 4,5 a 1)");
        assertThat(ThemeContrastValidator.message(new Violation("color.fg.subtle", "color.bg.app", 2.49, 3)))
                .isEqualTo("contraste 2,49 a 1 sobre bg.app (mínimo 3,0 a 1)");
    }
}
