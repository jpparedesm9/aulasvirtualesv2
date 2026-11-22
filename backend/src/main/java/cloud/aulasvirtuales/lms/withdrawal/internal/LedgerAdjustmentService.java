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
 * Ajuste manual del libro mayor: la institución, el asiento, su auditoría y la lectura del saldo van en UNA transacción. Si la auditoría
 * falla, el asiento se revierte (este endpoint es la única forma de enmendar el libro mayor, no puede quedar un ajuste sin rastro ni
 * reaplicarse al reintentar).
 */
@Service
public class LedgerAdjustmentService {

    /**
     * Class: Result
     *
     * El asiento creado y el saldo de la institución tras el ajuste.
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
     * Ajusta el saldo de la institución con un asiento firmado y deja la auditoría {@code billing.ledger.adjust} en la misma transacción.
     *
     * Parameters:
     *
     *    actor       - Superadministrador que lo hace.
     *    tenantId    - Institución cuyo saldo se corrige.
     *    amountCents - Importe firmado en centavos.
     *    note        - Motivo; obligatorio (lo exige el libro mayor).
     *
     * Returns:
     *
     *    El id del asiento y el saldo disponible y pendiente resultantes.
     *
     * Throws:
     *
     *    DomainException - 404 si la institución no existe.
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
