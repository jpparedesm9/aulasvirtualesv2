package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Class: PagoPluxConfigProvider
 *
 * PagoPlux settings stored in the portal (encrypted secret). Same pattern as {@code PayPalConfigProvider}.
 */
@Component
public class PagoPluxConfigProvider {
    private static final Logger log = LoggerFactory.getLogger(PagoPluxConfigProvider.class);
    private final PlatformSettings settings;

    public PagoPluxConfigProvider(PlatformSettings settings) { this.settings = settings; }

    /**
     * Function: current
     *
     * The current settings, read with {@code PlatformSettings}' cache. If the database fails it returns an empty configuration (billing not
     * configured), it never throws.
     */
    public PagoPluxConfig current() { return read(false); }

    /**
     * Function: fresh
     *
     * Without cache: to decide a write or to test with what was just stored.
     */
    public PagoPluxConfig fresh() { return read(true); }

    /**
     * Function: freshOrThrow
     *
     * Like {@link #fresh()}, but a failure reading the settings is propagated instead of being seen as «not configured». For whoever must
     * distinguish both cases: the webhook answers 401 to a credential that is not configured (nobody must be able to get in) but 500 if the
     * database does not respond (a recoverable failure: PagoPlux retries and a payment's notice is not lost).
     */
    public PagoPluxConfig freshOrThrow() { return from(settings.fresh().values()); }

    /**
     * Function: afterApplying
     *
     * What would be configured after applying {@code changes} over what is stored, without writing anything: to reject a write that would
     * leave PagoPlux enabled and incomplete. It follows the rules of {@code PlatformSettings.update}: a null value changes nothing, a blank
     * one deletes the setting (and a blank secret is kept) and the others are stored without leftover spaces.
     */
    public PagoPluxConfig afterApplying(Map<String, String> changes) {
        Map<String, String> v = new HashMap<>(stored(true));
        changes.forEach((key, value) -> {
            if (value == null) return;
            String trimmed = value.trim();
            if (trimmed.isEmpty()) {
                if (!SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET.equals(key)) v.remove(key);
            } else v.put(key, trimmed);
        });
        return from(v);
    }

    private PagoPluxConfig read(boolean fresh) { return from(stored(fresh)); }

    private Map<String, String> stored(boolean fresh) {
        try {
            return (fresh ? settings.fresh() : settings.snapshot()).values();
        } catch (DataAccessException e) {
            // class only: the message could carry connection data
            log.warn("No se pudieron leer los ajustes de PagoPlux ({}); cobros sin configurar", e.getClass().getSimpleName());
            return Map.of();
        }
    }

    private static PagoPluxConfig from(Map<String, String> v) {
        return new PagoPluxConfig("true".equals(v.get(SettingKeys.PAGOPLUX_ENABLED)), v.getOrDefault(SettingKeys.PAGOPLUX_MODE, "sandbox"),
                v.get(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL), v.get(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME),
                v.get(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID), v.get(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET),
                intOrNull(v.get(SettingKeys.BILLING_PAGOPLUX_FEE_BP)), intOrNull(v.get(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS)),
                v.getOrDefault(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "BASE0"));
    }

    /**
     * Function: intOrNull
     *
     * Fees are validated on save; an unreadable value counts as absent (not ready) instead of breaking the read.
     */
    private static Integer intOrNull(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return Integer.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
