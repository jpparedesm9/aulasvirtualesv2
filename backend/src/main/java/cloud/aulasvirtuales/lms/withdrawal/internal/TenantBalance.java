package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.membership.Ledger;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: TenantBalance
 *
 * The only point of C that knows B's API («Dependencies of B», point 2). It is called inside the transaction and under the caller's lock.
 */
@Component
public class TenantBalance {

    /**
     * Class: Snapshot
     *
     * The institution's available and pending balance, in cents.
     */
    public record Snapshot(long availableCents, long pendingCents) { }

    private final Ledger ledger;

    TenantBalance(Ledger ledger) { this.ledger = ledger; }

    /**
     * Function: of
     *
     * Reads the institution's ledger balance ({@link Ledger#balance}).
     *
     * Parameters:
     *
     *    tenantId - Institution queried.
     *
     * Returns:
     *
     *    The available and the pending balance.
     */
    public Snapshot of(UUID tenantId) {
        LedgerBalance b = ledger.balance(tenantId);
        return new Snapshot(b.availableCents(), b.pendingCents());
    }
}
