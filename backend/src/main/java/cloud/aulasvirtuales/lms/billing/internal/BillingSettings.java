package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Ajustes `billing.*` del portal con sus valores por defecto (spec §4.1). */
@Component
public class BillingSettings implements cloud.aulasvirtuales.lms.billing.BillingTerms {
    private final PlatformSettings settings;

    BillingSettings(PlatformSettings settings) { this.settings = settings; }

    private Map<String, String> v() { return settings.snapshot().values(); }
    private int intOr(String key, int dflt) {
        String s = v().get(key);
        return s == null ? dflt : Integer.parseInt(s);
    }

    public int annualDiscountPct() { return intOr(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, 15); }
    @Override
    public int graceDays() { return intOr(SettingKeys.BILLING_GRACE_DAYS, 7); }
    @Override
    public int holdDays() { return intOr(SettingKeys.BILLING_HOLD_DAYS, 7); }
    public int withdrawalCommissionPct() { return intOr(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, 10); }
    public long withdrawalMinCents() {
        String s = v().get(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS);
        return s == null ? 2_000L : Long.parseLong(s);
    }
    public Optional<String> contactEmail() { return Optional.ofNullable(v().get(SettingKeys.BILLING_CONTACT_EMAIL)); }
    public Optional<String> salesContactUrl() { return Optional.ofNullable(v().get(SettingKeys.BILLING_SALES_CONTACT_URL)); }

    /** Precio anual: 12 meses con el descuento, redondeado a centavos (spec §5). Aritmética en long: 100_000_000 * 12 * 100 desborda int. */
    public int annualPriceCents(int monthlyPriceCents) {
        return (int) Math.round(monthlyPriceCents * 12L * (100 - annualDiscountPct()) / 100.0);
    }
}
