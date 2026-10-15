package cloud.aulasvirtuales.lms.site.internal.content;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class SiteContentValidatorTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String A = "11111111-1111-4111-8111-111111111111";
    private static final String C = "22222222-2222-4222-8222-222222222222";

    private final SiteContentValidator validator = new SiteContentValidator(Set.of("es", "en"), "es");

    private static JsonNode doc(String json) {
        return JSON.readTree(json);
    }

    private static String block(String type, String props) {
        return "{\"schemaVersion\":1,\"blocks\":[{\"id\":\"b1\",\"type\":\"" + type + "\",\"props\":" + props + "}]}";
    }

    private void rejects(String json, String pathFragment) {
        assertThatThrownBy(() -> validator.validate(doc(json))).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION);
            assertThat(String.valueOf(e.args()[0])).contains(pathFragment);
        });
    }

    private void accepts(String json) {
        assertThat(validator.validate(doc(json)).doc()).isNotNull();
    }

    // ---- fixtures compartidos (los reutilizará el frontend) ----

    static Stream<Path> files(String dir) throws Exception {
        Path root = Paths.get(SiteContentValidatorTest.class.getResource("/site/" + dir).toURI());
        try (Stream<Path> s = Files.list(root)) {
            return s.filter(p -> p.toString().endsWith(".json")).sorted().toList().stream();
        }
    }

    static Stream<Path> validFixtures() throws Exception { return files("valid"); }
    static Stream<Path> invalidFixtures() throws Exception { return files("invalid"); }

    @Test
    void fixtureDirectoriesAreNotEmpty() throws Exception {
        assertThat(validFixtures().count()).isGreaterThanOrEqualTo(5);
        assertThat(invalidFixtures().count()).isGreaterThanOrEqualTo(32);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validFixtures")
    void validFixturePasses(Path file) throws IOException {
        validator.validate(JSON.readTree(Files.readString(file)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidFixtures")
    void invalidFixtureFailsWithValidation(Path file) throws IOException {
        JsonNode node = JSON.readTree(Files.readString(file));
        assertThatThrownBy(() -> validator.validate(node)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION);
            Path sidecar = file.resolveSibling(file.getFileName().toString().replaceFirst("\\.json$", ".expect.txt"));
            assertThat(sidecar).as("sidecar .expect.txt para %s", file.getFileName()).exists();
            String expected = readExpectation(sidecar);
            assertThat(expected).isNotBlank();
            assertThat(String.valueOf(e.args()[0])).contains(expected);
        });
    }

    private static String readExpectation(Path sidecar) {
        try {
            return Files.readString(sidecar).strip();
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    // ---- reglas del documento ----

    @Test
    void minimalDocumentPasses() {
        var v = validator.validate(doc("{\"schemaVersion\":1,\"blocks\":[]}"));
        assertThat(v.assetIds()).isEmpty();
        assertThat(v.courseIds()).isEmpty();
    }

    @Test
    void nullOrNonObjectDocumentIsRejected() {
        assertThatThrownBy(() -> validator.validate(null)).isInstanceOf(DomainException.class);
        rejects("[]", "$");
        rejects("{\"schemaVersion\":1}", "blocks");
        rejects("{\"schemaVersion\":1,\"blocks\":{}}", "blocks");
        rejects("{\"schemaVersion\":1,\"blocks\":[],\"extra\":1}", "extra");
    }

    @Test
    void schemaVersionMustBeOne() {
        rejects("{\"schemaVersion\":2,\"blocks\":[]}", "schemaVersion");
        rejects("{\"schemaVersion\":\"1\",\"blocks\":[]}", "schemaVersion");
        rejects("{\"blocks\":[]}", "schemaVersion");
    }

    @Test
    void maxFortyBlocks() {
        String one = "{\"id\":\"b%d\",\"type\":\"spacer\",\"props\":{\"size\":\"S\"}}";
        assertThat(validator.validate(doc(blocks(40, one))).doc()).isNotNull();
        rejects(blocks(41, one), "blocks");
    }

    private static String blocks(int n, String tpl) {
        StringBuilder sb = new StringBuilder("{\"schemaVersion\":1,\"blocks\":[");
        for (int i = 0; i < n; i++) sb.append(i > 0 ? "," : "").append(tpl.formatted(i));
        return sb.append("]}").toString();
    }

    @Test
    void documentOver200KbIsRejected() {
        String text = "x".repeat(2000);
        String item = "{\"question\":{\"es\":\"" + text + "\",\"en\":\"" + text + "\"},\"answer\":{\"es\":\"" + text + "\",\"en\":\"" + text + "\"}}";
        // 30 pares * 8.000 caracteres = 240 KB > 200 KB (y por debajo del límite de pares)
        String items = String.join(",", java.util.Collections.nCopies(30, item));
        rejects(block("faq", "{\"items\":[" + items + "]}"), "200");
    }

    @Test
    void hrefLengthIsCapped() {
        String ok = "/" + "a".repeat(2047);
        String tooLong = "/" + "a".repeat(2048);
        String tpl = "{\"title\":{\"es\":\"T\"},\"subtitle\":{\"es\":\"S\"},\"primaryButton\":{\"label\":{\"es\":\"x\"},\"href\":\"%s\"}}";
        accepts(block("hero", tpl.formatted(ok)));
        rejects(block("hero", tpl.formatted(tooLong)), "primaryButton.href");
    }

    @Test
    void textLimitCountsCodePointsNotUtf16Units() {
        String emoji = "\uD83D\uDE00";
        accepts(block("richText", "{\"markdown\":{\"es\":\"" + emoji.repeat(2000) + "\"}}"));
        rejects(block("richText", "{\"markdown\":{\"es\":\"" + emoji.repeat(2001) + "\"}}"), "blocks[0].props.markdown.es");
    }

    @Test
    void documentJustUnder200KbPasses() {
        String text = "x".repeat(2000);
        String item = "{\"question\":{\"es\":\"" + text + "\",\"en\":\"" + text + "\"},\"answer\":{\"es\":\"" + text + "\",\"en\":\"" + text + "\"}}";
        String json = block("faq", "{\"items\":[" + String.join(",", java.util.Collections.nCopies(25, item)) + "]}");
        int bytes = JSON.writeValueAsBytes(doc(json)).length;
        assertThat(bytes).isBetween(190 * 1024, 200 * 1024 - 1);
        accepts(json);
    }

    @Test
    void textLimitIs2000Characters() {
        accepts(block("richText", "{\"markdown\":{\"es\":\"" + "a".repeat(2000) + "\"}}"));
        rejects(block("richText", "{\"markdown\":{\"es\":\"" + "a".repeat(2001) + "\"}}"), "blocks[0].props.markdown.es");
    }

    @Test
    void unknownBlockTypeIsRejected() {
        rejects(block("iframe", "{}"), "blocks[0].type");
        assertThat(SiteBlockTypes.ALL).containsExactlyInAnyOrder("hero", "richText", "image", "features", "featuredCourses", "announcement", "faq", "cta",
                "video", "loginCard", "membership", "footer", "spacer", "stats", "programs", "split", "testimonials");
    }

    @Test
    void membershipBlockTakesOnlyAnOptionalTitle() {
        accepts(block("membership", "{}"));
        accepts(block("membership", "{\"title\":{\"es\":\"Únete\",\"en\":\"Join\"}}"));
        rejects(block("membership", "{\"priceCents\":1500}"), "blocks[0].props.priceCents");
    }

    @Test
    void blockIdsMustBeUniqueAndWellFormed() {
        rejects("{\"schemaVersion\":1,\"blocks\":[{\"id\":\"x\",\"type\":\"spacer\",\"props\":{\"size\":\"S\"}},{\"id\":\"x\",\"type\":\"spacer\",\"props\":{\"size\":\"S\"}}]}",
                "blocks[1].id");
        rejects("{\"schemaVersion\":1,\"blocks\":[{\"type\":\"spacer\",\"props\":{\"size\":\"S\"}}]}", "blocks[0].id");
        rejects("{\"schemaVersion\":1,\"blocks\":[{\"id\":\"a b\",\"type\":\"spacer\",\"props\":{\"size\":\"S\"}}]}", "blocks[0].id");
        rejects("{\"schemaVersion\":1,\"blocks\":[{\"id\":\"x\",\"type\":\"spacer\",\"props\":{\"size\":\"S\"},\"zzz\":1}]}", "blocks[0].zzz");
        rejects("{\"schemaVersion\":1,\"blocks\":[{\"id\":\"x\",\"type\":\"spacer\",\"hidden\":\"no\",\"props\":{\"size\":\"S\"}}]}", "blocks[0].hidden");
    }

    @Test
    void unknownPropsAreRejected() {
        rejects(block("spacer", "{\"size\":\"S\",\"style\":\"x\"}"), "blocks[0].props.style");
        rejects(block("hero", "{\"title\":{\"es\":\"T\"},\"subtitle\":{\"es\":\"S\"},\"primaryButton\":{\"label\":{\"es\":\"x\"},\"href\":\"/a\",\"target\":\"_blank\"}}"),
                "primaryButton.target");
    }

    // ---- textos traducibles ----

    @Test
    void localizedTextRules() {
        String ok = block("hero", "{\"title\":{\"es\":\"T\"},\"subtitle\":{\"es\":\"S\"}}");
        accepts(ok);
        rejects(block("hero", "{\"title\":{\"en\":\"T\"},\"subtitle\":{\"es\":\"S\"}}"), "blocks[0].props.title");
        rejects(block("hero", "{\"title\":{\"es\":\"T\",\"fr\":\"x\"},\"subtitle\":{\"es\":\"S\"}}"), "title.fr");
        rejects(block("hero", "{\"title\":\"plain\",\"subtitle\":{\"es\":\"S\"}}"), "title");
        rejects(block("hero", "{\"title\":{\"es\":5},\"subtitle\":{\"es\":\"S\"}}"), "title.es");
        rejects(block("hero", "{\"title\":{\"es\":\"  \"},\"subtitle\":{\"es\":\"S\"}}"), "title.es");
        rejects(block("hero", "{\"subtitle\":{\"es\":\"S\"}}"), "title");
    }

    // ---- URLs hostiles ----

    @Test
    void hostileUrlsAreRejectedEverywhere() {
        for (String bad : List.of("javascript:alert(1)", "data:text/html,x", "//evil.example", "https://", "HTTP://x", "http://x.org")) {
            rejects(block("hero", "{\"title\":{\"es\":\"T\"},\"subtitle\":{\"es\":\"S\"},\"primaryButton\":{\"label\":{\"es\":\"x\"},\"href\":\"" + bad + "\"}}"),
                    "primaryButton.href");
            rejects(block("hero", "{\"title\":{\"es\":\"T\"},\"subtitle\":{\"es\":\"S\"},\"secondaryButton\":{\"label\":{\"es\":\"x\"},\"href\":\"" + bad + "\"}}"),
                    "secondaryButton.href");
            rejects(block("cta", "{\"title\":{\"es\":\"T\"},\"text\":{\"es\":\"S\"},\"button\":{\"label\":{\"es\":\"x\"},\"href\":\"" + bad + "\"}}"), "button.href");
            rejects(block("footer", "{\"text\":{\"es\":\"T\"},\"links\":[{\"label\":{\"es\":\"x\"},\"href\":\"" + bad + "\"}]}"), "links[0].href");
            rejects(block("announcement", "{\"tone\":\"info\",\"text\":{\"es\":\"T\"},\"link\":{\"label\":{\"es\":\"x\"},\"href\":\"" + bad + "\"}}"), "link.href");
            rejects(block("richText", "{\"markdown\":{\"es\":\"ver [x](" + bad + ")\"}}"), "markdown.es");
        }
    }

    @Test
    void safeUrlsPass() {
        for (String good : List.of("/courses", "https://ejemplo.org/a")) {
            accepts(block("cta", "{\"title\":{\"es\":\"T\"},\"text\":{\"es\":\"S\"},\"button\":{\"label\":{\"es\":\"x\"},\"href\":\"" + good + "\"}}"));
            accepts(block("richText", "{\"markdown\":{\"es\":\"ver [x](" + good + ")\"}}"));
        }
    }

    @Test
    void markdownLinksInOtherLocalesAreChecked() {
        rejects(block("richText", "{\"markdown\":{\"es\":\"ok\",\"en\":\"[x](javascript:alert(1))\"}}"), "markdown.en");
    }

    // ---- bloques ----

    @Test
    void imageRequiresAltOrDecorative() {
        rejects(block("image", "{\"image\":{\"assetId\":\"" + A + "\"}}"), "image.alt");
        rejects(block("image", "{\"image\":{\"assetId\":\"" + A + "\",\"decorative\":false}}"), "image.alt");
        accepts(block("image", "{\"image\":{\"assetId\":\"" + A + "\",\"alt\":{\"es\":\"Foto\"}}}"));
        accepts(block("image", "{\"image\":{\"assetId\":\"" + A + "\",\"decorative\":true},\"width\":\"content\"}"));
        rejects(block("image", "{\"image\":{\"assetId\":\"x\",\"decorative\":true}}"), "image.assetId");
        rejects(block("image", "{\"image\":{\"assetId\":\"" + A + "\",\"decorative\":true},\"width\":\"huge\"}"), "width");
        rejects(block("hero", "{\"title\":{\"es\":\"T\"},\"subtitle\":{\"es\":\"S\"},\"backgroundImage\":{\"assetId\":\"" + A + "\"}}"), "backgroundImage.alt");
    }

    @Test
    void featuresColumnsBetweenTwoAndFour() {
        String col = "{\"icon\":\"star\",\"title\":{\"es\":\"A\"},\"text\":{\"es\":\"a\"}}";
        for (int n = 2; n <= 4; n++) accepts(block("features", "{\"columns\":[" + String.join(",", java.util.Collections.nCopies(n, col)) + "]}"));
        for (int n : new int[] {0, 1, 5}) rejects(block("features", "{\"columns\":[" + String.join(",", java.util.Collections.nCopies(n, col)) + "]}"), "columns");
        rejects(block("features", "{\"columns\":[" + col + "," + col.replace("star", "skull") + "]}"), "columns[1].icon");
    }

    @Test
    void faqNeedsAtLeastOnePair() {
        rejects(block("faq", "{\"items\":[]}"), "items");
        rejects(block("faq", "{\"items\":[{\"question\":{\"es\":\"Q\"}}]}"), "items[0].answer");
        accepts(block("faq", "{\"items\":[{\"question\":{\"es\":\"Q\"},\"answer\":{\"es\":\"A\"}}]}"));
    }

    @Test
    void featuredCoursesBounds() {
        accepts(block("featuredCourses", "{\"courseIds\":[\"" + C + "\"]}"));
        rejects(block("featuredCourses", "{\"courseIds\":[]}"), "courseIds");
        rejects(block("featuredCourses", "{\"courseIds\":[\"abc\"]}"), "courseIds[0]");
        rejects(block("featuredCourses", "{\"courseIds\":[1]}"), "courseIds[0]");
        String twelve = String.join(",", Stream.generate(() -> "\"" + UUID.randomUUID() + "\"").limit(12).toList());
        accepts(block("featuredCourses", "{\"courseIds\":[" + twelve + "]}"));
        rejects(block("featuredCourses", "{\"courseIds\":[" + twelve + ",\"" + UUID.randomUUID() + "\"]}"), "courseIds");
    }

    @Test
    void videoRules() {
        accepts(block("video", "{\"youtubeId\":\"dQw4w9WgXcQ\",\"title\":{\"es\":\"V\"}}"));
        accepts(block("video", "{\"youtubeId\":\"a-_B1234567\",\"title\":{\"es\":\"V\"}}"));
        for (String id : List.of("short", "dQw4w9WgXcQx", "dQw4w9WgX!Q", "dQw4w9WgX Q"))
            rejects(block("video", "{\"youtubeId\":\"" + id + "\",\"title\":{\"es\":\"V\"}}"), "youtubeId");
        rejects(block("video", "{\"title\":{\"es\":\"V\"}}"), "youtubeId");
        rejects(block("video", "{\"youtubeId\":\"dQw4w9WgXcQ\"}"), "title");
        // solo YouTube: ni kind ni assetId existen
        rejects(block("video", "{\"kind\":\"youtube\",\"youtubeId\":\"dQw4w9WgXcQ\",\"title\":{\"es\":\"V\"}}"), "kind");
        rejects(block("video", "{\"youtubeId\":\"dQw4w9WgXcQ\",\"assetId\":\"" + A + "\",\"title\":{\"es\":\"V\"}}"), "assetId");
        rejects(block("video", "{\"kind\":\"file\",\"assetId\":\"" + A + "\",\"title\":{\"es\":\"V\"}}"), "kind");
    }

    @Test
    void enumsAndSimpleBlocks() {
        accepts(block("spacer", "{\"size\":\"L\"}"));
        rejects(block("spacer", "{\"size\":\"XL\"}"), "size");
        rejects(block("spacer", "{}"), "size");
        accepts(block("loginCard", "{}"));
        accepts(block("loginCard", "{\"title\":{\"es\":\"Entra\"}}"));
        rejects(block("loginCard", "{\"title\":{\"fr\":\"x\"}}"), "title");
        rejects(block("announcement", "{\"tone\":\"danger\",\"text\":{\"es\":\"x\"}}"), "tone");
        rejects(block("richText", "{\"markdown\":{\"es\":\"x\"},\"align\":\"justify\"}"), "align");
        accepts(block("richText", "{\"markdown\":{\"es\":\"x\"},\"align\":\"right\"}"));
        rejects(block("hero", "{\"title\":{\"es\":\"T\"},\"subtitle\":{\"es\":\"S\"}}".replace("}}", "},\"align\":\"top\"}")), "align");
        rejects(block("footer", "{\"text\":{\"es\":\"x\"}}"), "links");
        accepts(block("footer", "{\"text\":{\"es\":\"x\"},\"links\":[],\"contact\":{\"es\":\"c\"}}"));
    }

    @Test
    void propsMustBeAnObject() {
        rejects("{\"schemaVersion\":1,\"blocks\":[{\"id\":\"x\",\"type\":\"spacer\"}]}", "blocks[0].props");
        rejects("{\"schemaVersion\":1,\"blocks\":[{\"id\":\"x\",\"type\":\"spacer\",\"props\":[]}]}", "blocks[0].props");
    }

    // ---- ids recolectados ----

    @Test
    void collectsAssetAndCourseIds() {
        String json = "{\"schemaVersion\":1,\"blocks\":["
                + "{\"id\":\"h\",\"type\":\"hero\",\"props\":{\"title\":{\"es\":\"T\"},\"subtitle\":{\"es\":\"S\"},\"backgroundImage\":{\"assetId\":\"" + A + "\",\"decorative\":true}}},"
                + "{\"id\":\"i\",\"type\":\"image\",\"props\":{\"image\":{\"assetId\":\"33333333-3333-4333-8333-333333333333\",\"decorative\":true}}},"
                + "{\"id\":\"c\",\"type\":\"featuredCourses\",\"props\":{\"courseIds\":[\"" + C + "\"]}}]}";
        var v = validator.validate(doc(json));
        assertThat(v.assetIds()).containsExactlyInAnyOrder(UUID.fromString(A), UUID.fromString("33333333-3333-4333-8333-333333333333"));
        assertThat(v.courseIds()).containsExactly(UUID.fromString(C));
    }
}
