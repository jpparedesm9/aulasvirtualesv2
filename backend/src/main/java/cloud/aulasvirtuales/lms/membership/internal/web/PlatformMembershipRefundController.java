package cloud.aulasvirtuales.lms.membership.internal.web;

import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.membership.MembershipRefunds;
import cloud.aulasvirtuales.lms.membership.internal.LedgerService;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Portal: «Reembolso manual» de un cobro de membresía de PagoPlux (spec 2026-11-18 §4.7, §8). Solo PLATFORM_ADMIN, con el mismo cableado
 * condicional que el resto del portal; vive en {@code membership} porque asienta en su libro mayor ({@code withdrawal}, dueño de la lista
 * de pagos, no puede escribir en él). Las reglas y la auditoría están en {@link MembershipRefunds}.
 */
@RestController
@RequestMapping("/api/platform/payments")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformMembershipRefundController {

    /** {@code amountCents} en centavos (1..lo que queda); {@code reference}, la del reembolso hecho fuera (1..100); {@code note}, 1..500. */
    public record ManualRefundRequest(Long amountCents, String reference, String note) { }

    /** Lo reembolsado del pago en total tras esta petición y lo que aún queda por reembolsar. */
    public record ManualRefundView(UUID paymentId, long refundedCents, long remainingCents) { }

    private final MembershipRefunds refunds;
    private final MembershipPayments payments;
    private final LedgerService ledger;

    public PlatformMembershipRefundController(MembershipRefunds refunds, MembershipPayments payments, LedgerService ledger) {
        this.refunds = refunds;
        this.payments = payments;
        this.ledger = ledger;
    }

    @PostMapping("/{paymentId}/manual-refund")
    public ManualRefundView refund(@PathVariable UUID paymentId, @RequestBody ManualRefundRequest body) {
        UUID actor = actor();
        if (body == null || body.amountCents() == null) throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "amountCents");
        refunds.refundManually(paymentId, body.amountCents(), body.reference(), body.note(), actor);
        long gross = payments.charges(paymentId).map(MembershipPayments.PaymentCharges::amountCents).orElse(0);
        long refunded = ledger.refundedCents(paymentId);
        return new ManualRefundView(paymentId, refunded, Math.max(gross - refunded, 0));
    }

    /** Defensa en profundidad: además de PLATFORM_ADMIN, el principal tiene que ser una persona de la plataforma. */
    private static UUID actor() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.PLATFORM || p.userId() == null) throw new DomainException(ErrorCode.FORBIDDEN);
        return p.userId();
    }
}
