package cloud.aulasvirtuales.lms.billing;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Set;

/**
 * Class: CancelReason
 *
 * Optional reason for a cancellation: a code from a short list and a free text. It lives in the root of {@code billing} because it is used
 * by memberships and by the institution's plan, each with its own list of codes.
 *
 * Parameters:
 *
 *    code - Code from the list; null if none was chosen.
 *    text - Free text, already trimmed, of at most {@value #MAX_TEXT} characters; null if none was written.
 */
public record CancelReason(String code, String text) {

    /**
     * Constant: NONE
     *
     * No reason.
     */
    public static final CancelReason NONE = new CancelReason(null, null);
    public static final int MAX_TEXT = 500;
    /**
     * Constant: MEMBER_CODES
     *
     * Codes a member can choose (spec §4.2): price, I do not use it, the content, technical problems, other.
     */
    public static final Set<String> MEMBER_CODES = Set.of("PRICE", "NOT_USING", "CONTENT", "TECHNICAL", "OTHER");

    /**
     * Constant: PLAN_CODES
     *
     * Codes the institution can choose when cancelling its plan (spec §4.6): price, we do not use it, a feature is missing, we are
     * switching platforms, other.
     */
    public static final Set<String> PLAN_CODES = Set.of("PRICE", "NOT_USING", "MISSING_FEATURE", "SWITCHING", "OTHER");

    /**
     * Function: member
     *
     * Reason from a member: validates against {@link #MEMBER_CODES}.
     *
     * Parameters:
     *
     *    code - Chosen code, or null.
     *    text - Free text, or null.
     *
     * Throws:
     *
     *    DomainException - {@code VALIDATION}, as in {@link #of}.
     */
    public static CancelReason member(String code, String text) { return of(code, text, MEMBER_CODES); }

    /**
     * Function: plan
     *
     * Reason for cancelling the institution's plan: validates against {@link #PLAN_CODES}.
     *
     * Parameters:
     *
     *    code - Chosen code, or null.
     *    text - Free text, or null.
     *
     * Throws:
     *
     *    DomainException - {@code VALIDATION}, as in {@link #of}.
     */
    public static CancelReason plan(String code, String text) { return of(code, text, PLAN_CODES); }

    /**
     * Function: of
     *
     * Normalizes and validates: an empty code and a blank text count as absent, and the text is trimmed. A code outside {@code allowed} or
     * a text longer than {@value #MAX_TEXT} characters: {@code VALIDATION}.
     *
     * Parameters:
     *
     *    code    - Chosen code, or null.
     *    text    - Free text, or null.
     *    allowed - Allowed codes.
     *
     * Returns:
     *
     *    The normalized reason.
     *
     * Throws:
     *
     *    DomainException - {@code VALIDATION} with {@code reasonCode} or {@code reasonText} as the argument.
     */
    public static CancelReason of(String code, String text, Set<String> allowed) {
        String c = code == null || code.isBlank() ? null : code;
        String x = text == null || text.isBlank() ? null : text.strip();
        if (c != null && !allowed.contains(c)) throw new DomainException(ErrorCode.VALIDATION, "reasonCode");
        if (x != null && x.length() > MAX_TEXT) throw new DomainException(ErrorCode.VALIDATION, "reasonText");
        return new CancelReason(c, x);
    }
}
