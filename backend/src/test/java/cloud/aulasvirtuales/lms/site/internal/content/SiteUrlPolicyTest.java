package cloud.aulasvirtuales.lms.site.internal.content;

import static org.assertj.core.api.Assertions.assertThat;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SiteUrlPolicyTest {

    @ParameterizedTest
    @ValueSource(strings = {"/", "/courses", "/a/b?x=1#y", "https://ejemplo.org", "https://ejemplo.org/a?b=c", "https://sub.ejemplo.org:8443/x",
            "HTTPS://EJEMPLO.ORG/a", "Https://ejemplo.org", "https://a.org:65535", "https://xn--bcher-kva.example/x", "https://1.2.3.4:80"})
    void safe(String url) {
        assertThat(SiteUrlPolicy.isSafeUrl(url)).as(url).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "javascript:alert(1)", "JaVaScRiPt:alert(1)", "data:text/html,x", "vbscript:x", "mailto:a@b.org", "http://ejemplo.org",
            "HTTP://x", "//evil.example", "///evil.example", "/\\evil.example", "\\\\evil.example", "https://", "https:///x", "https:// ejemplo.org",
            "https://user@ejemplo.org", "https://:443/x", "https://eje mplo.org", " /courses", "/courses ", "/a\nb", "/a\tb", "/a\u0000b", "/a\u007fb",
            "/a\u0085b", "/a b", "courses", "#ancla", "https:ejemplo.org", "ftp://x.org", "java\tscript:alert(1)", "https://a..b", "https://a.org.", "https://-a.org", "https://a-.org", "https://a.org:0", "https://a.org:65536",
            "https://a.org:99999", "https://a.org:", "https://a.org:8x", "https://a_b.org"})
    void unsafe(String url) {
        assertThat(SiteUrlPolicy.isSafeUrl(url)).as(url).isFalse();
    }

    /** El esquema se compara en minúsculas ASCII: caracteres cuyo plegado Unicode da «s», «k»... no deben colar otro esquema. */
    @ParameterizedTest
    @ValueSource(strings = {"http\u017f://ejemplo.org", "HTTP\u017f://EJEMPLO.ORG/a", "htt\u017fps://ejemplo.org", "\u0130ttps://ejemplo.org",
            "https\uff1a//ejemplo.org", "ｈttps://ejemplo.org"})
    void unicodeFoldingLookalikesOfHttpsAreUnsafe(String url) {
        assertThat(SiteUrlPolicy.isSafeUrl(url)).as(url).isFalse();
    }

    @Test
    void lookalikeSchemeInsideAMarkdownLinkIsReported() {
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[x](http\u017f://ejemplo.org)")).isNotEmpty();
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[x](HTTPS://ejemplo.org)")).isEmpty();
    }

    @Test
    void nullIsUnsafe() {
        assertThat(SiteUrlPolicy.isSafeUrl(null)).isFalse();
    }

    @Test
    void markdownWithSafeLinksYieldsNothing() {
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[a](/x) y ![img](https://ejemplo.org/i.png) [b](https://ejemplo.org \"titulo\") [c](/ok)")).isEmpty();
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("sin enlaces y 1 < 2 y a <3 y x <")).isEmpty();
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks(null)).isEmpty();
    }

    @Test
    void markdownUnsafeLinksAreReturned() {
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[a](javascript:alert(1)) [b](/ok) [c](//evil.example) [d](data:text/html,x)"))
                .containsExactly("javascript:alert(1)", "//evil.example", "data:text/html,x");
    }

    @Test
    void markdownHostileVariants() {
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("![x](JAVASCRIPT:x)")).containsExactly("JAVASCRIPT:x");
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[x](<javascript:x>)")).contains("javascript:x");
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[x](  javascript:x  \"t\")")).containsExactly("javascript:x");
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[x]()")).containsExactly("");
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[x][r]\n\n[r]: javascript:x")).contains("javascript:x");
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("ver <javascript:alert(1)> y <https://ejemplo.org>")).contains("javascript:alert(1)");
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[x](http://ejemplo.org)")).isEqualTo(List.of("http://ejemplo.org"));
    }

    @Test
    void hrefLengthIsCappedAt2048() {
        assertThat(SiteUrlPolicy.isSafeUrl("/" + "a".repeat(2047))).isTrue();
        assertThat(SiteUrlPolicy.isSafeUrl("/" + "a".repeat(2048))).isFalse();
        assertThat(SiteUrlPolicy.isSafeUrl("https://ejemplo.org/" + "a".repeat(2028))).isTrue();
        assertThat(SiteUrlPolicy.isSafeUrl("https://ejemplo.org/" + "a".repeat(2029))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[a [b]](javascript:x)", "[a\\]](javascript:x)", "[![img](/a.png)](javascript:x)", "> [r]: javascript:x\n\n[x][r]",
            "- [r]: javascript:x\n\n[x][r]", "1. [r]: javascript:x", "> - > [r]: javascript:x", "   [r]: javascript:x", "[r]:\njavascript:x", "[r]: <javascript:x>",
            "[x](/&#47;evil.example)", "[x](/&sol;evil.example)", "[x](/a\\/b)", "[x](javascript:x", "[x](<javascript:x", "<javascript:x>", "<JAVASCRIPT:x>",
            "<data:text/html,x>", "[x](\tjavascript:x)", "[x](java\u0000script:x)", "[x](http://a.org)", "[foo\nbar]: javascript:x\n\n[foo bar]", "[\nfoo\n]: javascript:x\n\n[foo]", "> [foo\n> bar]: javascript:x",
            "<a href=\"javascript:x\">x</a>", "<img src=x onerror=1>", "x ]: y", "[a][b]", "\u00a0[r]: /ok", "<https://ejemplo.org>", "<b>x</b>", "<!-- c -->", "<?php", "[c](</ok>)"})
    void markdownBypassesAreCaught(String md) {
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks(md)).as(md).isNotEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[a [b]](/ok)", "[![img](/a.png)](https://ejemplo.org/x)", "**negrita** y *cursiva*\n- item [x](/a)\n1. otro", "a < b", "1 <2", "x <", "a <3", "- item [con](https://a.org/x_(y)) enlace", "2020. año",
            "[x](https://a.org/p?q=%2F%2F)", "a < b > c", "[no enlace] (espacio)"})
    void markdownSafeShapesPass(String md) {
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks(md)).as(md).isEmpty();
    }

    @Test
    void adversarialInputsAreLinearAndNeverThrow() {
        List<String> inputs = List.of("[a](".repeat(500), "[a](<".repeat(400), "[".repeat(2000), "[a](" + "(".repeat(2000), "](".repeat(1000), "<".repeat(2000),
                "[r]: ".repeat(400), "> ".repeat(1000) + "[r]: x", "[a](" + "x".repeat(200_000), "\\".repeat(5000), "[a](<" + "x".repeat(200_000),
                ("[a](" + "(".repeat(40)).repeat(50), "<a" + "b".repeat(100_000));
        for (String in : inputs) {
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
                SiteUrlPolicy.unsafeMarkdownLinks(in);
                SiteUrlPolicy.isSafeUrl(in);
            }, in.substring(0, Math.min(12, in.length())));
        }
    }
}
