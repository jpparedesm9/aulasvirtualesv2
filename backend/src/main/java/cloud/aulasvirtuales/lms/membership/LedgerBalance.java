package cloud.aulasvirtuales.lms.membership;

/**
 * Class: LedgerBalance
 *
 * Ledger balance in USD cents: what is available to withdraw and what is pending (still within {@code billing.hold_days}).
 */
public record LedgerBalance(long availableCents, long pendingCents) { }
