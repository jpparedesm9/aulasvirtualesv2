package cloud.aulasvirtuales.lms.membership;

import java.util.UUID;

/**
 * Interface: Ledger
 *
 * The institution's ledger for other modules (withdrawals, C charges). It is append-only: an error is corrected with an adjustment, never
 * by editing entries.
 */
public interface Ledger {
    /**
     * Function: balance
     *
     * Available = entries with {@code available_at <= now()}; pending = the rest. It can be negative.
     *
     * Parameters:
     *
     *    tenantId - Institution queried.
     *
     * Returns:
     *
     *    The available and the pending balance, in USD cents.
     */
    LedgerBalance balance(UUID tenantId);

    /**
     * Function: adjust
     *
     * Signed manual adjustment (note required), available immediately. Returns the entry id. This is the only way the ledger is amended.
     *
     * Parameters:
     *
     *    tenantId    - Institution whose balance is corrected.
     *    amountCents - Signed amount in cents: positive credits, negative debits.
     *    note        - Reason; required.
     *
     * Returns:
     *
     *    The entry id.
     *
     * Throws:
     *
     *    IllegalArgumentException - In the implementation, if the note is missing or blank.
     */
    UUID adjust(UUID tenantId, long amountCents, String note);
}
