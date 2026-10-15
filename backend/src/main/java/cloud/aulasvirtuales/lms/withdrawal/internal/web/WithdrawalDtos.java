package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import cloud.aulasvirtuales.lms.withdrawal.internal.Destinations;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalMethod;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStatus;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class WithdrawalDtos {
    private WithdrawalDtos() { }

    // ---- institución (spec C §5): del destino solo la pista; nunca el valor cifrado ni el descifrado
    public record WithdrawalView(UUID id, WithdrawalStatus status, long grossCents, BigDecimal commissionPct, long commissionCents, long netCents,
                                 WithdrawalMethod method, String destinationHint, Instant requestedAt, Instant decidedAt, Instant paidAt,
                                 String paidReference, String rejectReason) { }

    public record SummaryView(long availableCents, long pendingCents, long minCents, int commissionPct, int processingHours, WithdrawalView open) { }

    /** El destino viaja en el cuerpo: {@code Destinations.Input#toString()} está redactado y el DTO no se registra en ningún log. */
    public record WithdrawalRequest(@NotNull @Min(1) @Max(100_000_000) Long amountCents, @NotNull WithdrawalMethod method,
                                    @NotNull @Valid Destinations.Input destination) {
        @Override
        public String toString() { return "WithdrawalRequest[redacted]"; }
    }

    public static WithdrawalView view(Withdrawal w) {
        if (w == null) return null;
        return new WithdrawalView(w.id(), w.status(), w.grossCents(), w.commissionPct(), w.commissionCents(), w.netCents(), w.method(),
                w.destinationHint(), w.requestedAt(), w.decidedAt(), w.paidAt(), w.paidReference(), w.rejectReason());
    }
}
