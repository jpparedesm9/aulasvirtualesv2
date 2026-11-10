package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.withdrawal.internal.LedgerAdjustmentService;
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

    private final LedgerAdjustmentService service;

    public PlatformLedgerController(LedgerAdjustmentService service) { this.service = service; }

    @PostMapping("/{id}/ledger-adjustments")
    @ResponseStatus(HttpStatus.CREATED)
    public LedgerAdjustmentView adjust(@PathVariable UUID id, @Valid @RequestBody LedgerAdjustmentRequest body) {
        UUID actor = actor();
        long amount = body.amountCents();
        // sin Math.abs: abs(Long.MIN_VALUE) es negativo y pasaría el tope
        if (amount == 0 || amount < -MAX_ABS_CENTS || amount > MAX_ABS_CENTS) throw invalid("amountCents");
        String note = PlatformWithdrawalController.clean(body.note(), "note", NOTE_MAX);
        LedgerAdjustmentService.Result r = service.adjust(actor, id, amount, note);
        return new LedgerAdjustmentView(r.entryId(), r.availableCents(), r.pendingCents());
    }

    private static DomainException invalid(String field) { return new DomainException(ErrorCode.VALIDATION).withProperty("field", field); }

    /** Defensa en profundidad: además de PLATFORM_ADMIN, el principal tiene que ser una persona de la plataforma. */
    private static UUID actor() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.PLATFORM || p.userId() == null) throw new DomainException(ErrorCode.FORBIDDEN);
        return p.userId();
    }
}
