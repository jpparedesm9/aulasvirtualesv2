package cloud.aulasvirtuales.lms.pagoplux.internal;

/**
 * Class: TransactionIds
 *
 * Single normalization of PagoPlux's {@code id_transaccion}, the same for the browser's claim and for the webhook notice: without
 * surrounding spaces and from 1 to {@value #MAX} characters. This way one and the same transaction is written the same way through both
 * paths (the match compares the exact text) and an oversized value never reaches the unique index of {@code payment_intent} or that of
 * {@code pagoplux_event}.
 */
public final class TransactionIds {
    /** The same cap that validates the claim body ({@code ClaimBody}). */
    public static final int MAX = 128;

    private TransactionIds() { }

    /**
     * Function: normalize
     *
     * The id without surrounding spaces, or {@code null} if it is missing, ends up empty or exceeds {@value #MAX} characters.
     *
     * Parameters:
     *
     *    raw - {@code id_transaccion} as it arrived.
     *
     * Returns:
     *
     *    The normalized id, or {@code null} if it is not usable.
     */
    public static String normalize(String raw) {
        if (raw == null) return null;
        String v = raw.strip();
        return v.isEmpty() || v.length() > MAX ? null : v;
    }
}
