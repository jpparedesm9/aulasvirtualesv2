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
 * Ajuste manual del libro mayor: la institución, el asiento, su auditoría y la lectura del saldo van en UNA transacción. Si la auditoría
 * falla, el asiento se revierte (este endpoint es la única forma de enmendar el libro mayor, no puede quedar un ajuste sin rastro ni
 * reaplicarse al reintentar).
 */
@Service
public class LedgerAdjustmentService {

    public record Result(UUID entryId, long availableCents, long pendingCents) { }

    private final Ledger ledger;
    private final TenantLookup tenants;
    private final PlatformSettings platformSettings;

    public LedgerAdjustmentService(Ledger ledger, TenantLookup tenants, PlatformSettings platformSettings) {
        this.ledger = ledger;
        this.tenants = tenants;
        this.platformSettings = platformSettings;
    }

    @Transactional
    public Result adjust(UUID actor, UUID tenantId, long amountCents, String note) {
        tenants.byId(tenantId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        UUID entryId = ledger.adjust(tenantId, amountCents, note);
        platformSettings.recordAudit(actor, "billing.ledger.adjust", null, "tenant=" + tenantId + " entry=" + entryId + " amountCents=" + amountCents + " note=" + note);
        LedgerBalance b = ledger.balance(tenantId);
        return new Result(entryId, b.availableCents(), b.pendingCents());
    }
}
