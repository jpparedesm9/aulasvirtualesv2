package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Ajustes de retiro con sus valores por defecto (spec C §2). Retirar no cobra comisión: la de la plataforma se descuenta en cada venta,
 * así que {@link Values#commissionPct()} es siempre 0 (se conserva para el contrato de la API y las columnas del retiro).
 */
@Component
public class WithdrawalSettings {

    public static final long DEFAULT_MIN_CENTS = 2_000L;

    /** {@code contactEmail} es nulo si el superadmin no lo configuró. */
    public record Values(int commissionPct, long minCents, String contactEmail) { }

    private final PlatformSettings settings;

    WithdrawalSettings(PlatformSettings settings) { this.settings = settings; }

    /** Ajustes globales. */
    public Values current() {
        Map<String, String> v = settings.fresh().values();
        String min = v.get(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS);
        return new Values(0, min == null ? DEFAULT_MIN_CENTS : Long.parseLong(min), v.get(SettingKeys.BILLING_CONTACT_EMAIL));
    }

    /** Ajustes para una institución: hoy iguales a los globales (la comisión del plan se cobra por venta, no al retirar). */
    public Values current(UUID tenantId) { return current(); }
}
