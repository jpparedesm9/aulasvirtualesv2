package cloud.aulasvirtuales.lms.billing;

import java.util.UUID;

/**
 * Interface: BillingTerms
 *
 * Billing terms configurable in the portal that other modules need (spec A §4.1, spec B §2, ADR-0101).
 */
public interface BillingTerms {
    /**
     * Function: graceDays
     *
     * Days the entitlement is kept after a failed payment ({@code billing.grace_days}, 7 by default).
     */
    int graceDays();
    /**
     * Function: holdDays
     *
     * Days a charge takes to count as available for withdrawal ({@code billing.hold_days}, 14 by default).
     */
    int holdDays();
    /**
     * Function: commissionPct
     *
     * Per-sale commission of the institution: that of its current plan, or {@code billing.withdrawal_commission_pct} if the plan does not
     * set one; 0 if it is exempt.
     *
     * Parameters:
     *
     *    tenantId - Institution that sells.
     */
    int commissionPct(UUID tenantId);
    /**
     * Function: estimateProcessorFeeCents
     *
     * Estimated processor fee for a charge whose event does not carry it: {@code billing.processor_fee_bp} basis points of the gross (to
     * the cent, half up) plus {@code billing.processor_fee_fixed_cents}.
     */
    int estimateProcessorFeeCents(int grossCents);
    /**
     * Function: estimateFeeCents
     *
     * Estimated fee according to the charge provider (spec 2026-11-18 §4.7): {@code PAGOPLUX} uses {@code billing.pagoplux_fee_bp} and
     * {@code billing.pagoplux_fee_fixed_cents} (0 if not configured); any other, {@link #estimateProcessorFeeCents}.
     */
    int estimateFeeCents(String provider, int grossCents);
}
