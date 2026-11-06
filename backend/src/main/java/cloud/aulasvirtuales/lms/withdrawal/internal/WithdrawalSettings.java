package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.billing.BillingTerms;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Ajustes de retiro con sus valores por defecto (spec C §2). Se leen «en fresco»: el porcentaje que se congela es el vigente al solicitar. */
@Component
public class WithdrawalSettings {

    public static final int DEFAULT_COMMISSION_PCT = 10;
    public static final long DEFAULT_MIN_CENTS = 2_000L;

    /** {@code contactEmail} es nulo si el superadmin no lo configuró. */
    public record Values(int commissionPct, long minCents, String contactEmail) { }

    private final PlatformSettings settings;
    private final BillingTerms terms;

    WithdrawalSettings(PlatformSettings settings, BillingTerms terms) {
        this.settings = settings;
        this.terms = terms;
    }

    /** Ajustes globales (comisión por defecto). */
    public Values current() {
        Map<String, String> v = settings.fresh().values();
        String pct = v.get(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT);
        String min = v.get(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS);
        return new Values(pct == null ? DEFAULT_COMMISSION_PCT : Integer.parseInt(pct), min == null ? DEFAULT_MIN_CENTS : Long.parseLong(min),
                v.get(SettingKeys.BILLING_CONTACT_EMAIL));
    }

    /** Ajustes para una institución: la comisión es la de su plan vigente (ADR-0101). */
    public Values current(UUID tenantId) {
        Values v = current();
        return new Values(terms.commissionPct(tenantId), v.minCents(), v.contactEmail());
    }
}
