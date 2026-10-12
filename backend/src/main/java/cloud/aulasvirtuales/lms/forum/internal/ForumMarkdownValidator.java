package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.markdown.SafeUrlPolicy;

/**
 * Validación fail-closed de los textos del foro. Delega la política de enlaces en {@link SafeUrlPolicy} y añade lo propio del foro:
 * sin imágenes ({@code ![}), sin caracteres de control y con longitudes acotadas. Utilidad pura, sin Spring.
 */
final class ForumMarkdownValidator {

    static final int MAX_BODY_LENGTH = 10_000;
    static final int MAX_TITLE_LENGTH = 200;

    private ForumMarkdownValidator() {}

    /** Recorta los extremos, normaliza {@code \r\n} a {@code \n} y devuelve el cuerpo; lanza VALIDATION si no es aceptable. */
    static String requireBody(String raw) {
        if (raw == null) throw invalid();
        String body = raw.strip().replace("\r\n", "\n");
        if (body.isEmpty() || body.length() > MAX_BODY_LENGTH) throw invalid();
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (Character.isISOControl(c) && c != '\n' && c != '\t') throw invalid();
        }
        if (body.contains("![")) throw invalid();
        if (!SafeUrlPolicy.unsafeMarkdownLinks(body).isEmpty()) throw invalid();
        return body;
    }

    /** Recorta los extremos y exige una sola línea de 1 a 200 caracteres sin controles. */
    static String requireTitle(String raw) {
        if (raw == null) throw invalid();
        String title = raw.strip();
        if (title.isEmpty() || title.length() > MAX_TITLE_LENGTH) throw invalid();
        for (int i = 0; i < title.length(); i++) {
            if (Character.isISOControl(title.charAt(i))) throw invalid();
        }
        return title;
    }

    private static DomainException invalid() {
        return new DomainException(ErrorCode.VALIDATION);
    }
}
