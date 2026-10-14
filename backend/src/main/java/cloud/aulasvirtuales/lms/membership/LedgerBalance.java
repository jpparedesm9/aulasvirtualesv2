package cloud.aulasvirtuales.lms.membership;

/** Saldo del libro mayor en centavos USD. */
public record LedgerBalance(long availableCents, long pendingCents) { }
