package cloud.aulasvirtuales.lms.membership.internal.web;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.MemberSource;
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

    public record JoinRequest(@NotBlank @Size(max = 120) String displayName, @NotBlank @Email @Size(max = 254) String email,
                              @NotBlank @Size(max = 128) String password, @Pattern(regexp = "es|en") String locale) { }
    public record JoinResponse(UUID subscriptionId, String approvalUrl, boolean confirmationSent) {
        public static JoinResponse of(MembershipJoinService.JoinResult r) { return new JoinResponse(r.subscriptionId(), r.approvalUrl(), r.confirmationSent()); }
    }
    public record ReturnRequest(@NotNull UUID subscriptionId) { }
    public record ConfirmRequest(@NotBlank @Size(max = 200) String token) { }
    /** {@code accountReady}: la persona ya puede iniciar sesión con acceso (ACTIVE o PAST_DUE en gracia). */
    public record ReturnResponse(SubscriptionStatus status, boolean accountReady) {
        public static ReturnResponse of(SubscriptionStatus s) { return new ReturnResponse(s, s == SubscriptionStatus.ACTIVE || s == SubscriptionStatus.PAST_DUE); }
    }
    public record MemberView(UUID id, SubscriptionStatus status, MemberSource source, int priceCents, Instant currentPeriodEnd, boolean cancelAtPeriodEnd) {
        public static MemberView of(MemberSub s) {
            return new MemberView(s.id(), s.status(), s.source(), s.priceCents(), s.currentPeriodEnd(), s.cancelAtPeriodEnd());
        }
    }
    public record MyMembership(MembershipJoinService.PublicView offer, MemberView subscription) { }

    public record MonthView(String month, long grossCents, long refundsCents, long feesCents, long commissionCents, long netCents) { }
    public record IncomeView(long availableCents, long pendingCents, List<MonthView> months, int activeMembers, long mrrCents, int holdDays) { }
    public record MemberRow(UUID subscriptionId, UUID userId, String displayName, String email, SubscriptionStatus status, MemberSource source,
                            int priceCents, Instant currentPeriodEnd, boolean cancelAtPeriodEnd, Instant createdAt) { }
    /** {@code netCents}: lo que el cobro acredita a la institución (importe − tarifa − comisión), sin descontar reembolsos. */
    public record PaymentRow(UUID id, String memberName, int amountCents, String status, Instant paidAt, Instant refundedAt, int feeCents, int commissionCents,
                             int netCents) { }
}
