package cloud.aulasvirtuales.lms.membership;

/**
 * Class: LedgerBalance
 *
 * Saldo del libro mayor en centavos USD: lo disponible para retirar y lo pendiente (aún dentro de {@code billing.hold_days}).
 */
public record LedgerBalance(long availableCents, long pendingCents) { }
