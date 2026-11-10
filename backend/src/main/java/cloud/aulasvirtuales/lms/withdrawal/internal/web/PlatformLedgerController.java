package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import cloud.aulasvirtuales.lms.membership.Ledger;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.LedgerAdjustmentRequest;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.LedgerAdjustmentView;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Portal: ajuste manual del libro mayor de una institución (importe firmado + nota obligatoria). Vive en {@code withdrawal} porque
 * {@code billing} no puede depender de {@code membership}. Solo PLATFORM_ADMIN, con las mismas reglas que {@link PlatformWithdrawalController};
 * cada ajuste queda en {@code platform_audit} con el importe y la nota.
 */
@RestController
@RequestMapping("/api/platform/billing/tenants")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformLedgerController {

    static final long MAX_ABS_CENTS = 10_000_000L;
    static final int NOTE_MAX = 500;

    private final Ledger ledger;
    private final TenantLookup tenants;
    private final PlatformSettings platformSettings;

    public PlatformLedgerController(Ledger ledger, TenantLookup tenants, PlatformSettings platformSettings) {
        this.ledger = ledger;
        this.tenants = tenants;
        this.platformSettings = platformSettings;
    }

    @PostMapping("/{id}/ledger-adjustments")
    @ResponseStatus(HttpStatus.CREATED)
    public LedgerAdjustmentView adjust(@PathVariable UUID id, @Valid @RequestBody LedgerAdjustmentRequest body) {
        UUID actor = actor();
        tenants.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        long amount = body.amountCents();
        if (amount == 0 || Math.abs(amount) > MAX_ABS_CENTS) throw invalid("amountCents");
        String note = PlatformWithdrawalController.clean(body.note(), "note", NOTE_MAX);
        UUID entryId = ledger.adjust(id, amount, note);
        platformSettings.recordAudit(actor, "billing.ledger.adjust", null, "tenant=" + id + " entry=" + entryId + " amountCents=" + amount + " note=" + note);
        LedgerBalance b = ledger.balance(id);
        return new LedgerAdjustmentView(entryId, b.availableCents(), b.pendingCents());
    }

    private static DomainException invalid(String field) { return new DomainException(ErrorCode.VALIDATION).withProperty("field", field); }

    /** Defensa en profundidad: además de PLATFORM_ADMIN, el principal tiene que ser una persona de la plataforma. */
    private static UUID actor() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.PLATFORM || p.userId() == null) throw new DomainException(ErrorCode.FORBIDDEN);
        return p.userId();
    }
}
