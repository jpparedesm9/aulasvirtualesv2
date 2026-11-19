package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Ajustes `billing.*` del portal con sus valores por defecto (spec §4.1). */
@Component
public class BillingSettings {
    private final PlatformSettings settings;

    BillingSettings(PlatformSettings settings) { this.settings = settings; }

    private Map<String, String> v() { return settings.snapshot().values(); }
    private int intOr(String key, int dflt) {
        String s = v().get(key);
        return s == null ? dflt : Integer.parseInt(s);
    }

    /** Meses gratis del anual (ADR-0101): 2 por defecto. El descuento porcentual queda derivado de aquí. */
    public int annualFreeMonths() { return intOr(SettingKeys.BILLING_ANNUAL_FREE_MONTHS, 2); }
    /** Descuento equivalente, solo informativo (16,67 % → 17 con dos meses gratis). */
    public int annualDiscountPct() { return (int) Math.round(annualFreeMonths() * 100.0 / 12); }
    public int graceDays() { return intOr(SettingKeys.BILLING_GRACE_DAYS, 7); }
    public int holdDays() { return intOr(SettingKeys.BILLING_HOLD_DAYS, 14); }
    public int withdrawalCommissionPct() { return intOr(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, 10); }
    /** Parte variable de la tarifa estimada del procesador, en puntos básicos (540 = 5,40 %). */
    public int processorFeeBp() { return intOr(SettingKeys.BILLING_PROCESSOR_FEE_BP, 540); }
    /** Parte fija de la tarifa estimada del procesador por cobro, en centavos. */
    public int processorFeeFixedCents() { return intOr(SettingKeys.BILLING_PROCESSOR_FEE_FIXED_CENTS, 30); }
    /**
     * Parte variable de la tarifa estimada de PagoPlux, en puntos básicos (spec 2026-11-18 §4.7). Sin valor por defecto: activar PagoPlux
     * exige configurarla; sin ella (PagoPlux apagado) cuenta como 0.
     */
    public int pagoPluxFeeBp() { return intOr(SettingKeys.BILLING_PAGOPLUX_FEE_BP, 0); }
    /** Parte fija de la tarifa estimada de PagoPlux por cobro, en centavos; 0 si no está configurada (ver {@link #pagoPluxFeeBp}). */
    public int pagoPluxFeeFixedCents() { return intOr(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS, 0); }
    public long withdrawalMinCents() {
        String s = v().get(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS);
        return s == null ? 2_000L : Long.parseLong(s);
    }
    public Optional<String> contactEmail() { return Optional.ofNullable(v().get(SettingKeys.BILLING_CONTACT_EMAIL)); }
    public Optional<String> salesContactUrl() { return Optional.ofNullable(v().get(SettingKeys.BILLING_SALES_CONTACT_URL)); }

    /** Precio anual: tantos meses como 12 menos los gratis («dos meses gratis», ADR-0101). */
    public int annualPriceCents(int monthlyPriceCents) {
        return (int) Math.min(Integer.MAX_VALUE, monthlyPriceCents * (long) (12 - annualFreeMonths()));
    }
}
