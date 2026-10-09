package cloud.aulasvirtuales.lms.site.internal.content;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SiteUrlPolicyTest {

    @ParameterizedTest
    @ValueSource(strings = {"/", "/courses", "/a/b?x=1#y", "https://ejemplo.org", "https://ejemplo.org/a?b=c", "https://sub.ejemplo.org:8443/x",
            "HTTPS://EJEMPLO.ORG/a", "Https://ejemplo.org"})
    void safe(String url) {
        assertThat(SiteUrlPolicy.isSafeUrl(url)).as(url).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "javascript:alert(1)", "JaVaScRiPt:alert(1)", "data:text/html,x", "vbscript:x", "mailto:a@b.org", "http://ejemplo.org",
            "HTTP://x", "//evil.example", "///evil.example", "/\\evil.example", "\\\\evil.example", "https://", "https:///x", "https:// ejemplo.org",
            "https://user@ejemplo.org", "https://:443/x", "https://eje mplo.org", " /courses", "/courses ", "/a\nb", "/a\tb", "/a\u0000b", "/a\u007fb",
            "/a\u0085b", "/a b", "courses", "#ancla", "https:ejemplo.org", "ftp://x.org", "java\tscript:alert(1)"})
    void unsafe(String url) {
        assertThat(SiteUrlPolicy.isSafeUrl(url)).as(url).isFalse();
    }

    @Test
    void nullIsUnsafe() {
        assertThat(SiteUrlPolicy.isSafeUrl(null)).isFalse();
    }

    @Test
    void markdownWithSafeLinksYieldsNothing() {
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[a](/x) y ![img](https://ejemplo.org/i.png) [b](https://ejemplo.org \"titulo\") [c](</ok>)")).isEmpty();
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("sin enlaces <b> y 1 < 2")).isEmpty();
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks(null)).isEmpty();
    }

    @Test
    void markdownUnsafeLinksAreReturned() {
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[a](javascript:alert(1)) [b](/ok) [c](//evil.example) [d](data:text/html,x)"))
                .containsExactly("javascript:alert(1", "//evil.example", "data:text/html,x");
    }

    @Test
    void markdownHostileVariants() {
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("![x](JAVASCRIPT:x)")).containsExactly("JAVASCRIPT:x");
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[x](<javascript:x>)")).containsExactly("javascript:x");
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[x](  javascript:x  \"t\")")).containsExactly("javascript:x");
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[x]()")).containsExactly("");
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[x][r]\n\n[r]: javascript:x")).containsExactly("javascript:x");
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("ver <javascript:alert(1)> y <https://ejemplo.org>")).containsExactly("javascript:alert(1)");
        assertThat(SiteUrlPolicy.unsafeMarkdownLinks("[x](http://ejemplo.org)")).isEqualTo(List.of("http://ejemplo.org"));
    }
}
