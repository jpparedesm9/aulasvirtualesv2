package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.membership.Ledger;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: LedgerAdjustmentService
 *
 * Manual ledger adjustment: the institution, the entry, its audit and the balance read go in ONE transaction. If the audit fails, the entry
 * is rolled back (this endpoint is the only way to amend the ledger, an adjustment cannot be left without a trace nor reapplied on retry).
 */
@Service
public class LedgerAdjustmentService {

    /**
     * Class: Result
     *
     * The created entry and the institution's balance after the adjustment.
     */
    public record Result(UUID entryId, long availableCents, long pendingCents) { }

    private final Ledger ledger;
    private final TenantLookup tenants;
    private final PlatformSettings platformSettings;

    public LedgerAdjustmentService(Ledger ledger, TenantLookup tenants, PlatformSettings platformSettings) {
        this.ledger = ledger;
        this.tenants = tenants;
        this.platformSettings = platformSettings;
    }

    /**
     * Function: adjust
     *
     * Adjusts the institution's balance with a signed entry and leaves the {@code billing.ledger.adjust} audit in the same transaction.
     *
     * Parameters:
     *
     *    actor       - Superadministrator who does it.
     *    tenantId    - Institution whose balance is corrected.
     *    amountCents - Signed amount in cents.
     *    note        - Reason; required (the ledger demands it).
     *
     * Returns:
     *
     *    The entry id and the resulting available and pending balance.
     *
     * Throws:
     *
     *    DomainException - 404 if the institution does not exist.
     */
    @Transactional
    public Result adjust(UUID actor, UUID tenantId, long amountCents, String note) {
        tenants.byId(tenantId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        UUID entryId = ledger.adjust(tenantId, amountCents, note);
        platformSettings.recordAudit(actor, "billing.ledger.adjust", null, "tenant=" + tenantId + " entry=" + entryId + " amountCents=" + amountCents + " note=" + note);
        LedgerBalance b = ledger.balance(tenantId);
        return new Result(entryId, b.availableCents(), b.pendingCents());
    }
}
