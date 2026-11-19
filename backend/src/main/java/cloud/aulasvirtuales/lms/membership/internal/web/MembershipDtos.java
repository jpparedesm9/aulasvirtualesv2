package cloud.aulasvirtuales.lms.membership.internal.web;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.Cancellation;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberCancellationService;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.membership.internal.MembershipJoinService;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Contrato HTTP de membresías (spec B §4). Las tareas siguientes añaden aquí sus records. */
public final class MembershipDtos {
    private MembershipDtos() { }

    public record OfferUpdate(@NotNull Boolean enabled, @NotNull @Min(0) @Max(100_000) Integer priceCents, @Size(max = 80) String title,
                              @Size(max = 600) String benefits) { }

    /**
     * Medio de pago de un alta: {@code PAYPAL} o {@code PAGOPLUX}; cualquier otro valor, 422. Sin él decide el servidor
     * ({@code MembershipJoinService.pagoPluxFor}): PayPal si está configurado, si no PagoPlux si está activo.
     */
    static final String PROVIDERS = "PAYPAL|PAGOPLUX";

    /** {@code provider} opcional (ver {@link #PROVIDERS}); con una oferta gratuita se ignora. */
    public record JoinRequest(@NotBlank @Size(max = 120) String displayName, @NotBlank @Email @Size(max = 254) String email,
                              @NotBlank @Size(max = 128) String password, @Pattern(regexp = "es|en") String locale,
                              @Pattern(regexp = PROVIDERS) String provider) { }
    /** Cuerpo opcional del alta con sesión: solo el medio de pago. */
    public record SignedInJoinRequest(@Pattern(regexp = PROVIDERS) String provider) { }
    /**
     * {@code approvalUrl}: enlace de aprobación de PayPal; {@code payUrl}: ruta relativa a {@code /pagar} de PagoPlux (la valida el
     * frontend). Nulos los dos en un alta gratuita.
     */
    public record JoinResponse(UUID subscriptionId, String approvalUrl, boolean confirmationSent, String payUrl) {
        public static JoinResponse of(MembershipJoinService.JoinResult r) {
            return new JoinResponse(r.subscriptionId(), r.approvalUrl(), r.confirmationSent(), r.payUrl());
        }
    }
    /** «Renovar» (prepago con PagoPlux): la fila que se paga y la ruta relativa a {@code /pagar}. */
    public record RenewResponse(UUID subscriptionId, String payUrl) {
        public static RenewResponse of(MembershipJoinService.JoinResult r) { return new RenewResponse(r.subscriptionId(), r.payUrl()); }
    }
    public record ReturnRequest(@NotNull UUID subscriptionId) { }
    public record ConfirmRequest(@NotBlank @Size(max = 200) String token) { }
    /**
     * {@code accountReady}: la persona ya puede iniciar sesión con acceso (ACTIVE o PAST_DUE en gracia). {@code source}: fuente de la fila
     * ({@code PAYPAL|PAGOPLUX|FREE|MANUAL}), para que la página de retorno sepa qué espera; solo de una fila que el endpoint ya podía leer.
     */
    public record ReturnResponse(SubscriptionStatus status, boolean accountReady, MemberSource source) {
        public static ReturnResponse of(MemberSub s) {
            return new ReturnResponse(s.status(), s.status() == SubscriptionStatus.ACTIVE || s.status() == SubscriptionStatus.PAST_DUE, s.source());
        }
    }
    /**
     * Vista del miembro: datos de la baja (nulos si no la pidió), sin decir si PayPal ya la confirmó (para él ya está hecha).
     * «Mantener» (spec §4.3): {@code keepAvailable} si puede mantener la cancelada ahora, {@code keepPriceCents} el precio de la oferta
     * de hoy con el que se mantendría (nulo si no puede) y {@code successor} la sucesora ya aprobada (nula si no la hay).
     */
    public record MemberView(UUID id, SubscriptionStatus status, MemberSource source, int priceCents, Instant currentPeriodEnd, boolean cancelAtPeriodEnd,
                             Instant cancelRequestedAt, CancelOrigin cancelOrigin, String cancelReasonCode, String cancelReasonText,
                             boolean keepAvailable, Integer keepPriceCents, SuccessorView successor) {
        public static MemberView of(MembershipJoinService.Mine m) {
            MemberSub s = m.current();
            Cancellation c = s.cancellation();
            return new MemberView(s.id(), s.status(), s.source(), s.priceCents(), s.currentPeriodEnd(), s.cancelAtPeriodEnd(),
                    c == null ? null : c.requestedAt(), c == null ? null : c.origin(), c == null ? null : c.reasonCode(), c == null ? null : c.reasonText(),
                    m.keepAvailable(), m.keepPriceCents(), m.successor() == null ? null : SuccessorView.of(m.successor()));
        }
    }
    /** Sucesora aprobada de «mantener»: {@code firstChargeAt}, el día de su primer cobro (el fin de lo ya pagado). */
    public record SuccessorView(SubscriptionStatus status, int priceCents, Instant firstChargeAt) {
        public static SuccessorView of(MemberSub s) { return new SuccessorView(s.status(), s.priceCents(), s.currentPeriodStart()); }
    }
    /** Respuesta de «Mantener mi suscripción»: el enlace de aprobación en PayPal. */
    public record KeepResponse(String approveUrl) { }
    /** Cuerpo opcional de «Cancelar suscripción»: motivo de la lista y texto libre, ambos opcionales (se validan en {@code CancelReason}). */
    public record CancelRequest(String reasonCode, String reasonText) { }
    public record MyMembership(MembershipJoinService.PublicView offer, MemberView subscription) { }

    public record MonthView(String month, long grossCents, long refundsCents, long feesCents, long commissionCents, long netCents) { }
    public record IncomeView(long availableCents, long pendingCents, List<MonthView> months, int activeMembers, long mrrCents, int holdDays) { }
    /** Fila de la lista de miembros (administración): con los datos de la baja y {@code cancelPending} (pedida y aún sin confirmar en PayPal). */
    public record MemberRow(UUID subscriptionId, UUID userId, String displayName, String email, SubscriptionStatus status, MemberSource source,
                            int priceCents, Instant currentPeriodEnd, boolean cancelAtPeriodEnd, Instant createdAt, Instant cancelRequestedAt,
                            CancelOrigin cancelOrigin, String cancelReasonCode, String cancelReasonText, boolean cancelPending) {
        public static MemberRow of(MemberSub r, String displayName, String email) {
            Cancellation c = r.cancellation();
            return new MemberRow(r.id(), r.userId(), displayName, email, r.status(), r.source(), r.priceCents(), r.currentPeriodEnd(), r.cancelAtPeriodEnd(),
                    r.createdAt(), c == null ? null : c.requestedAt(), c == null ? null : c.origin(), c == null ? null : c.reasonCode(),
                    c == null ? null : c.reasonText(), c != null && c.pending());
        }
    }
    /**
     * Cancelar el cobro de un miembro (administración): reembolsar o no el último pago y una nota opcional (se recorta; más de 500
     * caracteres, 422).
     */
    public record MemberCancelRequest(boolean refundLastPayment, String note) { }
    /** Vista previa: ver {@code MemberCancellationService.Preview}. {@code refundBlocked}: NO_PAYMENT, PERIOD_ENDED, ALREADY_REFUNDED o INSUFFICIENT_BALANCE. */
    public record MemberCancelPreview(boolean cancellable, Instant periodEnd, boolean refundable, Integer refundDebitCents, String refundBlocked) {
        public static MemberCancelPreview of(MemberCancellationService.Preview p) {
            return new MemberCancelPreview(p.cancellable(), p.periodEnd(), p.refundable(), p.refundDebitCents(), p.refundBlocked() == null ? null : p.refundBlocked().name());
        }
    }
    /** {@code refund}: NONE (no se pidió), DONE o FAILED (PayPal lo rechazó; la baja sigue hecha). */
    public record MemberCancelResponse(MemberRow member, String refund) { }
    /** {@code netCents}: lo que el cobro acredita a la institución (importe − tarifa − comisión), sin descontar reembolsos. */
    public record PaymentRow(UUID id, String memberName, int amountCents, String status, Instant paidAt, Instant refundedAt, int feeCents, int commissionCents,
                             int netCents) { }
}
