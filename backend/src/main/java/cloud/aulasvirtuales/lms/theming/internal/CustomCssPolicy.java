package cloud.aulasvirtuales.lms.theming.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Class: CustomCssPolicy
 *
 * Hardens the tenant's extra CSS, which the frontend injects as is. It rejects what allows escaping the
 * {@code <style>} block or executing code. {@code url(} is allowed (backgrounds): the residual exfiltration risk is
 * mitigated with a {@code Content-Security-Policy} in the frontend (see ADR-0016).
 */
@Component
public class CustomCssPolicy {

    /**
     * Constant: MAX_LENGTH
     *
     * Maximum characters of the extra CSS.
     */
    public static final int MAX_LENGTH = 20_000;

    private static final List<String> FORBIDDEN = List.of("@import", "expression(", "javascript:", "behavior:", "-moz-binding");

    /**
     * Function: validate
     *
     * Rejects CSS that exceeds {@code MAX_LENGTH}, contains {@code <}, a backslash (CSS escape sequences, e.g.
     * {@code @\69mport}, would evade textual detection of the forbidden words), control characters (except line feed and
     * tab) or any of the forbidden words ({@code @import}, {@code expression(}, {@code javascript:}, {@code behavior:},
     * {@code -moz-binding}), case-insensitively.
     *
     * Parameters:
     *
     *    css - CSS to validate; {@code null} is accepted.
     *
     * Throws:
     *
     *    DomainException THEME_INVALID with the reason.
     */
    public void validate(String css) {
        if (css == null) return;
        if (css.length() > MAX_LENGTH) fail("más de " + MAX_LENGTH + " caracteres");
        if (css.indexOf('<') >= 0) fail("'<' no permitido");
        // CSS escape sequences (e.g. "@\69mport") would evade textual detection of the forbidden words
        if (css.indexOf('\\') >= 0) fail("'\\' no permitido");
        for (int i = 0; i < css.length(); i++) {
            char c = css.charAt(i);
            if ((c < 0x20 && c != '\n' && c != '\r' && c != '\t') || c == 0x7f) fail("carácter de control no permitido");
        }
        String lower = css.toLowerCase(Locale.ROOT);
        for (String word : FORBIDDEN) {
            if (lower.contains(word)) fail("'" + word + "' no permitido");
        }
    }

    private static void fail(String why) {
        throw new DomainException(ErrorCode.THEME_INVALID, "customCss: " + why);
    }
}
