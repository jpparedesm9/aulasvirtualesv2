package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalService;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.SummaryView;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.WithdrawalRequest;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.WithdrawalView;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * «Retiros» de la institución (spec C §5). La institución sale siempre del host ({@link TenantContext}), nunca del cuerpo; el
 * solicitante es siempre un usuario (una persona de plataforma recibe 403). El cuerpo lleva datos bancarios: no se registra y las
 * respuestas solo llevan la pista del destino.
 */
@RestController
@RequestMapping("/api/tenant/withdrawals")
@PreAuthorize("@perm.has('withdrawal:manage')")
public class TenantWithdrawalController {

    private final WithdrawalService service;

    public TenantWithdrawalController(WithdrawalService service) { this.service = service; }

    @GetMapping("/summary")
    public SummaryView summary() {
        WithdrawalService.Summary s = service.summary(TenantContext.require());
        return new SummaryView(s.availableCents(), s.pendingCents(), s.minCents(), s.commissionPct(), s.processingHours(), WithdrawalDtos.view(s.open()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public WithdrawalView request(@Valid @RequestBody WithdrawalRequest body) {
        UUID userId = userId();
        return WithdrawalDtos.view(service.request(TenantContext.require(), userId, body.amountCents(), body.expectedCommissionPct(), body.method(),
                body.destination()));
    }

    @GetMapping
    public List<WithdrawalView> history(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.history(TenantContext.require(), Math.min(Math.max(0, page), 1_000_000), Math.min(Math.max(1, size), 100)).stream()
                .map(WithdrawalDtos::view).toList();
    }

    /** Idempotente; el retiro de otra institución responde 404 (lo comprueba el servicio con la institución del host). */
    @PostMapping("/{id}/cancel")
    public WithdrawalView cancel(@PathVariable UUID id) {
        UUID userId = userId();
        return WithdrawalDtos.view(service.cancel(TenantContext.require(), userId, id).withdrawal());
    }

    private static UUID userId() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.USER) throw new DomainException(ErrorCode.FORBIDDEN);
        return p.userId();
    }
}
