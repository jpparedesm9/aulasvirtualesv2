package cloud.aulasvirtuales.lms.theming.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import org.junit.jupiter.api.Test;

class CustomCssPolicyTest {

    private final CustomCssPolicy policy = new CustomCssPolicy();

    @Test
    void acceptsBenignCssIncludingUrlAndWhitespaceControls() {
        assertThatCode(() -> policy.validate(null)).doesNotThrowAnyException();
        assertThatCode(() -> policy.validate("")).doesNotThrowAnyException();
        assertThatCode(() -> policy.validate(".brand{color:#fff}\r\n\t.hero{background:url(https://cdn.example/x.png)}")).doesNotThrowAnyException();
        assertThatCode(() -> policy.validate("a".repeat(20_000))).doesNotThrowAnyException();
    }

    @Test
    void rejectsDangerousConstructsCaseInsensitively() {
        String[] bad = {"</style><script>alert(1)</script>", "a<b", "@import url(x.css);", "@IMPORT 'x';", "a{width:expression(alert(1))}",
                "a{width:ExPrEsSiOn(1)}", "a{background:JavaScript:alert(1)}", "a{behavior:url(x.htc)}",
                "a{-MOZ-BINDING:url(x)}", "@\\69mport 'x';", "a{}\u0000", "a{}\u001b", "a{}\u007f", "a".repeat(20_001)};
        for (String css : bad) {
            assertThatThrownBy(() -> policy.validate(css)).as(css).isInstanceOfSatisfying(DomainException.class,
                    e -> assertThat(String.valueOf(e.args()[0])).startsWith("customCss: "));
        }
    }
}
