package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.Locale;

/**
 * Class: AssignmentRules
 *
 * Pure assignment rules: submission window (lateness is {@code Window.LATE}), date ordering and word counting. A null date means
 * "no limit".
 */
final class AssignmentRules {

    /** State of the submission window at an instant. {@code LATE} and {@code OPEN} accept submissions; {@code CLOSED} does not. */
    enum Window { NOT_OPEN, OPEN, LATE, CLOSED }

    private AssignmentRules() { }

    static Window window(Instant now, Instant openAt, Instant dueAt, Instant cutoffAt) {
        if (openAt != null && now.isBefore(openAt)) return Window.NOT_OPEN;
        if (cutoffAt != null && now.isAfter(cutoffAt)) return Window.CLOSED;
        if (dueAt != null && now.isAfter(dueAt)) return Window.LATE;
        return Window.OPEN;
    }

    /**
     * Function: requireDates
     *
     * opening ≤ due ≤ cutoff, with absent dates unrestricted; otherwise 422.
     */
    static void requireDates(Instant openAt, Instant dueAt, Instant cutoffAt) {
        if (after(openAt, dueAt) || after(dueAt, cutoffAt) || after(openAt, cutoffAt)) throw new DomainException(ErrorCode.VALIDATION);
    }

    private static boolean after(Instant first, Instant second) {
        return first != null && second != null && first.isAfter(second);
    }

    /** Maximum length of a submission link (the CHECK of {@code assignment_submission.link_url}). */
    static final int MAX_LINK_LENGTH = 2048;

    /**
     * Submission link: only {@code https} with a host, no credentials and ≤ 2048 characters; returns the link with surrounding
     * whitespace trimmed. Any other case ⇒ 422 {@code LINK_INVALID}. (Minimal local rule: {@code material.internal.LinkPolicy} is not
     * accessible from this module and also admits {@code http}.)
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
     * Words separated by whitespace or Unicode separators ({@code \s} and {@code \p{Z}}: NBSP, U+2003, U+3000…); null or only
     * separators ⇒ 0.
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
