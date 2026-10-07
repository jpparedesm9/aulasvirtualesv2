package cloud.aulasvirtuales.lms.theming.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Endurece el CSS extra del tenant, que el frontend inyecta tal cual. Rechaza lo que permite salir del bloque
 * {@code <style>} o ejecutar código. {@code url(} se permite (fondos): el riesgo residual de exfiltración se
 * mitiga con una {@code Content-Security-Policy} en el frontend (ver ADR-0016).
 */
@Component
public class CustomCssPolicy {

    public static final int MAX_LENGTH = 20_000;

    private static final List<String> FORBIDDEN = List.of("@import", "expression(", "javascript:", "behavior:", "-moz-binding");

    public void validate(String css) {
        if (css == null) return;
        if (css.length() > MAX_LENGTH) fail("más de " + MAX_LENGTH + " caracteres");
        if (css.indexOf('<') >= 0) fail("'<' no permitido");
        // Las secuencias de escape CSS (p. ej. "@\69mport") evitarían la detección textual de las palabras prohibidas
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
