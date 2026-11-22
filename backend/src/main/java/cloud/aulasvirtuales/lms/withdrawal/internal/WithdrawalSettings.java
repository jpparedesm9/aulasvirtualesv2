package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: WithdrawalSettings
 *
 * Ajustes de retiro con sus valores por defecto (spec C §2). Retirar no cobra comisión: la de la plataforma se descuenta en cada venta,
 * así que {@link Values#commissionPct()} es siempre 0 (se conserva para el contrato de la API y las columnas del retiro).
 */
@Component
public class WithdrawalSettings {

    /**
     * Constant: DEFAULT_MIN_CENTS
     *
     * Mínimo de un retiro cuando el portal no configura {@code billing.withdrawal_min_cents}: 2000 centavos (USD 20).
     */
    public static final long DEFAULT_MIN_CENTS = 2_000L;

    /**
     * Class: Values
     *
     * Los ajustes vigentes. {@code contactEmail} es nulo si el superadmin no lo configuró.
     */
    public record Values(int commissionPct, long minCents, String contactEmail) { }

    private final PlatformSettings settings;

    WithdrawalSettings(PlatformSettings settings) { this.settings = settings; }

    /**
     * Function: current
     *
     * Ajustes globales, leídos sin caché: comisión siempre 0, el mínimo configurado (o el de por omisión) y el correo de contacto.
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
     * Ajustes para una institución: hoy iguales a los globales (la comisión del plan se cobra por venta, no al retirar).
     */
    public Values current(UUID tenantId) { return current(); }
}
