package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.withdrawal.internal.Destination;
import cloud.aulasvirtuales.lms.withdrawal.internal.Destinations;
import cloud.aulasvirtuales.lms.withdrawal.internal.PlatformPaymentsQueries;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalMethod;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStatus;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class WithdrawalDtos {
    private WithdrawalDtos() { }

    // ---- ajuste manual del libro mayor (portal): importe firmado y nota obligatoria; el rango fino lo valida el controlador
    public record LedgerAdjustmentRequest(@NotNull Long amountCents, @NotNull @Size(max = 2000) String note) { }

    public record LedgerAdjustmentView(UUID id, long availableCents, long pendingCents) { }

    // ---- institución (spec C §5): del destino solo la pista; nunca el valor cifrado ni el descifrado
    public record WithdrawalView(UUID id, WithdrawalStatus status, long grossCents, BigDecimal commissionPct, long commissionCents, long netCents,
                                 WithdrawalMethod method, String destinationHint, Instant requestedAt, Instant decidedAt, Instant paidAt,
                                 String paidReference, String rejectReason) { }

    public record SummaryView(long availableCents, long pendingCents, long minCents, int commissionPct, int processingHours, WithdrawalView open) { }

    /**
     * El destino viaja en el cuerpo: {@code Destinations.Input#toString()} está redactado y el DTO no se registra en ningún log.
     * {@code expectedCommissionPct} es la comisión de la vista previa; si cambió, 409 WITHDRAWAL_TERMS_CHANGED (F3).
     */
    public record WithdrawalRequest(@NotNull @Min(1) @Max(100_000_000) Long amountCents,
                                    @NotNull @DecimalMin("0") @DecimalMax("100") BigDecimal expectedCommissionPct, @NotNull WithdrawalMethod method,
                                    @NotNull @Valid Destinations.Input destination) {
        @Override
        public String toString() { return "WithdrawalRequest[redacted]"; }
    }

    // ---- portal (spec C §5)
    public record PlatformWithdrawalRow(UUID id, WithdrawalStatus status, long grossCents, BigDecimal commissionPct, long commissionCents, long netCents,
                                        WithdrawalMethod method, String destinationHint, Instant requestedAt, Instant decidedAt, Instant paidAt,
                                        String paidReference, String rejectReason, UUID tenantId, String tenantSlug, String tenantName,
                                        long tenantAvailableCents) { }

    public record EventView(String action, String actorKind, UUID actorId, Instant at, String detail) { }

    /**
     * El único DTO con el destino en claro: solo lo devuelve GET /api/platform/withdrawals/{id}, que registra cada lectura y responde
     * {@code Cache-Control: no-store}. {@link #toString()} está redactado (logs, excepciones). Si no se pudo descifrar, {@code destination}
     * es nulo, {@code destinationReadable} es falso y {@code destinationIssue} dice por qué ({@code WITHDRAWAL_UNAVAILABLE} sin clave
     * maestra, {@code DESTINATION_UNREADABLE} con otra clave o el dato alterado), sin el texto de la excepción (F1).
     */
    public record PlatformWithdrawalDetail(PlatformWithdrawalRow withdrawal, Destination destination, boolean destinationReadable, String destinationIssue,
                                           long tenantPendingCents, List<EventView> events) {
        @Override
        public String toString() { return "PlatformWithdrawalDetail[" + (withdrawal == null ? null : withdrawal.id()) + ", redacted]"; }
    }

    public record WithdrawalCounts(int requested, int approved) { }

    // ---- portal: pagos y libro mayor (spec C §5); solo agregados y asientos, nunca el destino
    public record PaymentsPage(List<PlatformPaymentsQueries.PaymentRow> rows, PlatformPaymentsQueries.Totals totals) { }

    public record TenantLedgerView(UUID tenantId, String slug, String name, long availableCents, long pendingCents,
                                   List<PlatformPaymentsQueries.LedgerRow> entries) { }

    /** El controlador además recorta y rechaza caracteres de control y saltos de línea (Q7). */
    public record RejectRequest(@NotBlank @Size(max = 500) String reason) { }

    /** El controlador además recorta y rechaza caracteres de control y saltos de línea (Q7). */
    public record PaidRequest(@NotBlank @Size(max = 120) String reference) { }

    public static PlatformWithdrawalRow row(Withdrawal w, TenantInfo tenant, long tenantAvailableCents) {
        return new PlatformWithdrawalRow(w.id(), w.status(), w.grossCents(), w.commissionPct(), w.commissionCents(), w.netCents(), w.method(),
                w.destinationHint(), w.requestedAt(), w.decidedAt(), w.paidAt(), w.paidReference(), w.rejectReason(), w.tenantId(),
                tenant == null ? null : tenant.slug(), tenant == null ? null : tenant.name(), tenantAvailableCents);
    }

    public static EventView event(WithdrawalStore.Event e) { return new EventView(e.action(), e.actorKind(), e.actorId(), e.at(), e.detail()); }

    public static WithdrawalView view(Withdrawal w) {
        if (w == null) return null;
        return new WithdrawalView(w.id(), w.status(), w.grossCents(), w.commissionPct(), w.commissionCents(), w.netCents(), w.method(),
                w.destinationHint(), w.requestedAt(), w.decidedAt(), w.paidAt(), w.paidReference(), w.rejectReason());
    }
}
