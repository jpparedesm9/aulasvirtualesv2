package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.membership.Ledger;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: TenantBalance
 *
 * Único punto de C que conoce la API de B («Dependencias de B», punto 2). Se llama dentro de la transacción y bajo el bloqueo del llamante.
 */
@Component
public class TenantBalance {

    /**
     * Class: Snapshot
     *
     * Saldo disponible y pendiente de la institución, en centavos.
     */
    public record Snapshot(long availableCents, long pendingCents) { }

    private final Ledger ledger;

    TenantBalance(Ledger ledger) { this.ledger = ledger; }

    /**
     * Function: of
     *
     * Lee el saldo del libro mayor de la institución ({@link Ledger#balance}).
     *
     * Parameters:
     *
     *    tenantId - Institución consultada.
     *
     * Returns:
     *
     *    El saldo disponible y el pendiente.
     */
    public Snapshot of(UUID tenantId) {
        LedgerBalance b = ledger.balance(tenantId);
        return new Snapshot(b.availableCents(), b.pendingCents());
    }
}
