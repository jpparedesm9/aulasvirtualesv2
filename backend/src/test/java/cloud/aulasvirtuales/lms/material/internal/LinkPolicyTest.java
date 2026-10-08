package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import org.junit.jupiter.api.Test;

class LinkPolicyTest {

    @Test
    void acceptsHttpAndHttpsWithAHost() {
        assertThat(LinkPolicy.require(" https://example.org/libro?x=1#p2 ").toString()).isEqualTo("https://example.org/libro?x=1#p2");
        assertThat(LinkPolicy.require("http://intranet.local/aula").getHost()).isEqualTo("intranet.local");
        assertThat(LinkPolicy.require("HTTPS://Example.org/x").getHost()).isEqualTo("Example.org");
    }

    @Test
    void rejectsScriptsDataCredentialsAndOversizedLinks() {
        for (String bad : List.of("javascript:alert(1)", "JavaScript:alert(1)", " javascript:alert(1)", "data:text/html,hola",
                "vbscript:x", "file:///etc/passwd", "blob:https://example.org/1", "ftp://example.org", "mailto:a@b.c",
                "https://user:pw@example.org", "https://user@example.org", "https://", "https:///sin-host", "https:example.org",
                "//example.org/x", "/relativo", "", "   ", "https://exa mple.org", "https://example.org/a b",
                "https://example.org/" + "a".repeat(2100))) {
            assertThatThrownBy(() -> LinkPolicy.require(bad)).as(bad)
                    .satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.LINK_INVALID));
        }
        assertThatThrownBy(() -> LinkPolicy.require(null)).isInstanceOf(DomainException.class);
    }
}
