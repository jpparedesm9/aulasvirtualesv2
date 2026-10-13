package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.Locale;

/**
 * Reglas puras de la tarea: ventana de entrega, tardanza, orden de fechas y conteo de palabras. Una fecha nula significa «sin
 * límite».
 */
final class AssignmentRules {

    /** Estado de la ventana de entrega en un instante. {@code LATE} y {@code OPEN} aceptan entregas; {@code CLOSED} no. */
    enum Window { NOT_OPEN, OPEN, LATE, CLOSED }

    private AssignmentRules() { }

    static Window window(Instant now, Instant openAt, Instant dueAt, Instant cutoffAt) {
        if (openAt != null && now.isBefore(openAt)) return Window.NOT_OPEN;
        if (cutoffAt != null && now.isAfter(cutoffAt)) return Window.CLOSED;
        if (dueAt != null && now.isAfter(dueAt)) return Window.LATE;
        return Window.OPEN;
    }

    /** ¿Una entrega hecha en {@code submittedAt} es tardía? Solo si es estrictamente posterior a {@code dueAt}. */
    static boolean isLate(Instant submittedAt, Instant dueAt) {
        return dueAt != null && submittedAt != null && submittedAt.isAfter(dueAt);
    }

    /** apertura ≤ entrega ≤ límite, con las fechas ausentes sin restricción; si no, 422. */
    static void requireDates(Instant openAt, Instant dueAt, Instant cutoffAt) {
        if (after(openAt, dueAt) || after(dueAt, cutoffAt) || after(openAt, cutoffAt)) throw new DomainException(ErrorCode.VALIDATION);
    }

    private static boolean after(Instant first, Instant second) {
        return first != null && second != null && first.isAfter(second);
    }

    /** Longitud máxima de un enlace de entrega (el CHECK de {@code assignment_submission.link_url}). */
    static final int MAX_LINK_LENGTH = 2048;

    /**
     * Enlace de entrega: solo {@code https} con host, sin credenciales y ≤ 2048 caracteres; devuelve el enlace sin espacios de los
     * bordes. Otro caso ⇒ 422 {@code LINK_INVALID}. (Regla mínima local: {@code material.internal.LinkPolicy} no es accesible desde
     * este módulo y además admite {@code http}.)
     */
    static String requireLink(String raw) {
        if (raw == null) throw invalidLink("");
        String s = raw.strip();
        if (s.isEmpty() || s.length() > MAX_LINK_LENGTH) throw invalidLink(s);
        URI u;
        try {
            u = new URI(s);
        } catch (URISyntaxException e) {
            throw invalidLink(s);
        }
        boolean https = u.getScheme() != null && u.getScheme().toLowerCase(Locale.ROOT).equals("https");
        if (!https || u.getHost() == null || u.getRawUserInfo() != null) throw invalidLink(s);
        return s;
    }

    private static DomainException invalidLink(String raw) {
        return new DomainException(ErrorCode.LINK_INVALID, raw.length() > 80 ? raw.substring(0, 80) + "…" : raw);
    }

    /**
     * Palabras separadas por espacio en blanco o separadores Unicode ({@code \s} y {@code \p{Z}}: NBSP, U+2003, U+3000…); nulo o
     * solo separadores ⇒ 0.
     */
    static int wordCount(String text) {
        if (text == null) return 0;
        int words = 0;
        boolean inWord = false;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            boolean separator = Character.isWhitespace(cp) || Character.isSpaceChar(cp);
            if (!separator && !inWord) words++;
            inWord = !separator;
        }
        return words;
    }
}
