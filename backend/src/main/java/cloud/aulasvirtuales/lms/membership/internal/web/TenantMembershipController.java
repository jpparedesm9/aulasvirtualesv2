package cloud.aulasvirtuales.lms.membership.internal.web;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.billing.CancelReason;
import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.membership.internal.LedgerService;
import cloud.aulasvirtuales.lms.membership.internal.MemberCancellationService;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionService;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.membership.internal.MembershipJoinService;
import cloud.aulasvirtuales.lms.membership.internal.MembershipOfferService;
import cloud.aulasvirtuales.lms.membership.internal.MembershipOfferService.OfferView;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.CancelRequest;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.IncomeView;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.JoinResponse;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.KeepResponse;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.MemberCancelPreview;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.MemberCancelRequest;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.MemberCancelResponse;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.MemberRow;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.MemberView;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.MonthView;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.MyMembership;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.OfferUpdate;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.PaymentRow;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.RenewResponse;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.SignedInJoinRequest;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.shared.web.PageResponse;
import jakarta.validation.Valid;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Membresía de la institución: oferta e ingresos ({@code membership:manage}) y «Mi membresía» (cualquier usuario con sesión). */
@RestController
@RequestMapping("/api/tenant/membership")
public class TenantMembershipController {

    private final MembershipOfferService offers;
    private final MembershipJoinService join;
    private final MemberSubscriptionService lifecycle;
    private final LedgerService ledger;
    private final MemberSubscriptionStore subs;
    private final MembershipPayments payments;
    private final UserAccounts accounts;
    private final BillingTerms terms;
    private final Memberships memberships;
    private final MemberCancellationService cancellations;

    public TenantMembershipController(MembershipOfferService offers, MembershipJoinService join, MemberSubscriptionService lifecycle, LedgerService ledger,
                                      MemberSubscriptionStore subs, MembershipPayments payments, UserAccounts accounts, BillingTerms terms,
                                      Memberships memberships, MemberCancellationService cancellations) {
        this.offers = offers;
        this.join = join;
        this.lifecycle = lifecycle;
        this.ledger = ledger;
        this.subs = subs;
        this.payments = payments;
        this.accounts = accounts;
        this.terms = terms;
        this.memberships = memberships;
        this.cancellations = cancellations;
    }

    @GetMapping("/offer")
    @PreAuthorize("@perm.has('membership:manage')")
    public OfferView offer() { return offers.view(TenantContext.require()); }

    @PutMapping("/offer")
    @PreAuthorize("@perm.has('membership:manage')")
    public OfferView updateOffer(@Valid @RequestBody OfferUpdate body) {
        return offers.update(TenantContext.require(), body.enabled(), body.priceCents(), body.title(), body.benefits());
    }

    /** Saldo disponible y retenido, ingresos por mes (UTC, el del pago; el actual el último) y cifras de miembros. */
    @GetMapping("/income")
    @PreAuthorize("@perm.has('membership:manage')")
    public IncomeView income(@RequestParam(defaultValue = "12") int months) {
        UUID tenantId = TenantContext.require();
        int m = Math.max(1, Math.min(months, 24));
        LedgerBalance b = ledger.balance(tenantId);
        List<MonthView> series = ledger.lastMonths(tenantId, m).stream().map(x -> new MonthView(x.month(), x.grossCents(), x.refundsCents(), x.feesCents(), x.commissionCents(), x.netCents())).toList();
        return new IncomeView(b.availableCents(), b.pendingCents(), series, memberships.activeMemberIds(tenantId).size(), subs.mrrCents(tenantId), terms.holdDays());
    }

    @GetMapping("/members")
    @PreAuthorize("@perm.has('membership:manage')")
    public PageResponse<MemberRow> members(@RequestParam(required = false) SubscriptionStatus status, @RequestParam(defaultValue = "0") int page,
                                           @RequestParam(defaultValue = "20") int size) {
        UUID tenantId = TenantContext.require();
        int s = Math.max(1, Math.min(size, 100));
        int p = Math.max(0, page);
        List<MemberSub> rows = subs.page(tenantId, status, p, s);
        Map<UUID, UserAccount> users = accounts.findAllById(rows.stream().map(MemberSub::userId).distinct().toList()).stream()
                .collect(Collectors.toMap(UserAccount::id, Function.identity(), (a, b) -> a));
        List<MemberRow> content = rows.stream().map(r -> {
            UserAccount u = users.get(r.userId());
            return MemberRow.of(r, u == null ? null : u.displayName(), u == null ? null : u.email());
        }).toList();
        return new PageResponse<>(content, subs.count(tenantId, status), p, s);
    }

    /** Lo que verá el administrador antes de cancelar el cobro de un miembro: fin del periodo y si puede reembolsar (y cuánto se descuenta). */
    @GetMapping("/members/{userId}/cancel-preview")
    @PreAuthorize("@perm.has('membership:manage')")
    public MemberCancelPreview cancelPreview(@PathVariable UUID userId) {
        return MemberCancelPreview.of(cancellations.preview(TenantContext.require(), userId));
    }

    /** Cancela el cobro de un miembro (origen ADMIN, nota opcional) y, si se pide, reembolsa su último pago (spec cancelación §4.4). */
    @PostMapping("/members/{userId}/cancel")
    @PreAuthorize("@perm.has('membership:manage')")
    public MemberCancelResponse cancelMember(@PathVariable UUID userId, @RequestBody(required = false) MemberCancelRequest body) {
        UUID tenantId = TenantContext.require();
        MemberCancellationService.Result r = cancellations.cancel(tenantId, userId, body != null && body.refundLastPayment(), body == null ? null : body.note(), userId());
        UserAccount u = accounts.findById(r.member().userId()).orElse(null);
        return new MemberCancelResponse(MemberRow.of(r.member(), u == null ? null : u.displayName(), u == null ? null : u.email()), r.refund().name());
    }

    @GetMapping("/payments")
    @PreAuthorize("@perm.has('membership:manage')")
    public PageResponse<PaymentRow> payments(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        UUID tenantId = TenantContext.require();
        int s = Math.max(1, Math.min(size, 100));
        int p = Math.max(0, page);
        List<MembershipPayments.MembershipPayment> rows = payments.page(tenantId, p, s);
        Map<UUID, UUID> userBySub = new HashMap<>();   // computeIfAbsent con null no guarda: miembro borrado, la fila sale sin nombre
        for (MembershipPayments.MembershipPayment r : rows) {
            if (r.memberSubscriptionId() != null) {
                userBySub.computeIfAbsent(r.memberSubscriptionId(), id -> subs.byId(id).filter(x -> tenantId.equals(x.tenantId())).map(MemberSub::userId).orElse(null));
            }
        }
        Map<UUID, String> names = accounts.findAllById(userBySub.values().stream().filter(Objects::nonNull).distinct().toList()).stream()
                .collect(Collectors.toMap(UserAccount::id, UserAccount::displayName, (a, b) -> a));
        List<PaymentRow> content = rows.stream().map(r -> {
            UUID userId = r.memberSubscriptionId() == null ? null : userBySub.get(r.memberSubscriptionId());
            return new PaymentRow(r.id(), userId == null ? null : names.get(userId), r.amountCents(), r.status(), r.paidAt(), r.refundedAt(),
                    r.feeCents(), r.commissionCents(), r.amountCents() - r.feeCents() - r.commissionCents());
        }).toList();
        return new PageResponse<>(content, payments.count(tenantId), p, s);
    }

    @GetMapping("/me")
    public MyMembership me() {
        UUID tenantId = TenantContext.require();
        UUID userId = userId();
        return new MyMembership(join.publicView(tenantId, false), join.mine(tenantId, userId).map(MemberView::of).orElse(null));
    }

    /** Alta con sesión; cuerpo opcional con el medio de pago ({@code PAYPAL} o {@code PAGOPLUX}; sin él, {@link MembershipJoinService#pagoPluxFor}). */
    @PostMapping("/join")
    public JoinResponse joinSignedIn(@Valid @RequestBody(required = false) SignedInJoinRequest body) {
        UUID tenantId = TenantContext.require();
        return JoinResponse.of(join.pagoPluxFor(body == null ? null : body.provider()) ? join.joinSignedInPrepaid(tenantId, userId()) : join.joinSignedIn(tenantId, userId()));
    }

    /**
     * «Renovar» una membresía prepago con PagoPlux: la fila que se paga (la ACTIVE prepago del miembro o una PENDING nueva) y la ruta a
     * {@code /pagar} que vuelve a «Mi membresía». 503 sin PagoPlux; 409 MEMBERSHIP_CLOSED con la venta cerrada o gratuita; 409
     * MEMBERSHIP_EXISTS si otra fuente tiene una abierta.
     */
    @PostMapping("/me/renew")
    public RenewResponse renew() { return RenewResponse.of(join.renew(TenantContext.require(), userId())); }

    /** Cancela la renovación de la propia membresía; motivo opcional. Nunca 502: si PayPal falla, la baja queda registrada y se reintenta. */
    @PostMapping("/me/cancel")
    public MyMembership cancel(@RequestBody(required = false) CancelRequest body) {
        CancelReason reason = body == null ? CancelReason.NONE : CancelReason.member(body.reasonCode(), body.reasonText());
        lifecycle.cancelByMember(TenantContext.require(), userId(), reason);
        return me();
    }

    /**
     * «Mantener mi suscripción»: crea la sucesora de la cancelada con el primer cobro al fin de lo ya pagado y devuelve el enlace de
     * aprobación en PayPal. 409 BILLING_STATE si no hay nada que mantener o la oferta está cerrada o es gratuita.
     */
    @PostMapping("/me/keep")
    public KeepResponse keep() { return new KeepResponse(join.keep(TenantContext.require(), userId())); }

    private static UUID userId() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.USER) throw new DomainException(ErrorCode.FORBIDDEN);
        return p.userId();
    }
}
