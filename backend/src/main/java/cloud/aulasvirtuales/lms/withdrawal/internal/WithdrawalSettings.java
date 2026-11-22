package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: WithdrawalSettings
 *
 * Withdrawal settings with their default values (spec C §2). Withdrawing charges no commission: the platform's is deducted on each sale, so
 * {@link Values#commissionPct()} is always 0 (kept for the API contract and the withdrawal's columns).
 */
@Component
public class WithdrawalSettings {

    /**
     * Constant: DEFAULT_MIN_CENTS
     *
     * Minimum of a withdrawal when the portal does not configure {@code billing.withdrawal_min_cents}: 2000 cents (USD 20).
     */
    public static final long DEFAULT_MIN_CENTS = 2_000L;

    /**
     * Class: Values
     *
     * The current settings. {@code contactEmail} is null if the superadmin did not configure it.
     */
    public record Values(int commissionPct, long minCents, String contactEmail) { }

    private final PlatformSettings settings;

    WithdrawalSettings(PlatformSettings settings) { this.settings = settings; }

    /**
     * Function: current
     *
     * Global settings, read without cache: commission always 0, the configured minimum (or the default) and the contact email.
     */
    public Values current() {
        Map<String, String> v = settings.fresh().values();
        String min = v.get(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS);
        return new Values(0, minCents(min), v.get(SettingKeys.BILLING_CONTACT_EMAIL));
    }

    /** The configured minimum in cents; an absent, unreadable or negative value falls back to {@link #DEFAULT_MIN_CENTS}. */
    static long minCents(String raw) {
        if (raw == null) return DEFAULT_MIN_CENTS;
        try {
            long parsed = Long.parseLong(raw.trim());
            return parsed >= 0 ? parsed : DEFAULT_MIN_CENTS;
        } catch (NumberFormatException e) {
            return DEFAULT_MIN_CENTS;
        }
    }

    /**
     * Function: current
     *
     * Settings for an institution: today the same as the global ones (the plan's commission is charged per sale, not on withdrawal).
     */
    public Values current(UUID tenantId) { return current(); }
}
