package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Términos para otros módulos: ajustes globales más la comisión del plan vigente de cada institución (ADR-0101). */
@Component
class BillingTermsImpl implements BillingTerms {
    private final BillingSettings settings;
    private final EntitlementService entitlements;
    private final PlatformSettings platformSettings;

    BillingTermsImpl(BillingSettings settings, EntitlementService entitlements, PlatformSettings platformSettings) {
        this.settings = settings;
        this.entitlements = entitlements;
        this.platformSettings = platformSettings;
    }

    @Override public int graceDays() { return settings.graceDays(); }
    @Override public int holdDays() { return settings.holdDays(); }

    @Override
    public int estimateProcessorFeeCents(int grossCents) { return fee(grossCents, settings.processorFeeBp(), settings.processorFeeFixedCents()); }

    @Override
    public int estimateFeeCents(String provider, int grossCents) {
        if (PaymentStore.PROVIDER_PAGOPLUX.equals(provider)) return fee(grossCents, settings.pagoPluxFeeBp(), settings.pagoPluxFeeFixedCents());
        return estimateProcessorFeeCents(grossCents);
    }

    private static int fee(int grossCents, int bp, int fixedCents) {
        if (grossCents < 0) throw new IllegalArgumentException("grossCents");
        long variable = (grossCents * (long) bp + 5_000) / 10_000;   // mitad hacia arriba (importes no negativos)
        return (int) Math.min(Integer.MAX_VALUE, variable + fixedCents);
    }

    /** El plan en fresco; si no fija comisión, el ajuste global leído en fresco (el porcentaje que se congela es el vigente al vender). */
    @Override
    public int commissionPct(UUID tenantId) {
        Integer fromPlan = entitlements.planCommissionPct(tenantId);
        if (fromPlan != null) return fromPlan;
        String v = platformSettings.fresh().values().get(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT);
        return v == null ? settings.withdrawalCommissionPct() : Integer.parseInt(v);
    }
}
