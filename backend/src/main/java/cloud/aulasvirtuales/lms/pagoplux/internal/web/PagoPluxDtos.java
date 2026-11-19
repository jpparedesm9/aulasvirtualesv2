package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import jakarta.validation.constraints.Size;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Cuerpos de la API del portal para los ajustes de PagoPlux (el módulo no reutiliza los de {@code billing}: no depende de él). */
public final class PagoPluxDtos {
    private PagoPluxDtos() { }

    /**
     * {@code enabled} es el interruptor guardado; {@code ready}, que no falta nada para cobrar (ajustes del portal más la pimienta del hash
     * de la aplicación); {@code missing}, lo que falta: claves de ajuste ({@code fields[].key}) y, si no está definida, la propiedad
     * {@code app.pagoplux.hash-pepper}. PagoPlux cobra de verdad solo con las dos cosas: {@code enabled && ready}.
     */
    public record PagoPluxView(List<SettingView> fields, boolean ready, boolean enabled, List<String> missing, String webhookUrl) { }

    /**
     * PUT parcial, como el de PayPal: null = sin cambio; texto vacío en un ajuste que no es secreto = borrarlo; secreto en blanco u
     * omitido = conservar el guardado. {@code enabled} es {@code "true"} o {@code "false"}.
     */
    public record PagoPluxUpdate(@Size(max = 8) String enabled, @Size(max = 16) String mode, @Size(max = 254) String establishmentEmail,
                                 @Size(max = 200) String establishmentName, @Size(max = 128) String webhookClientId,
                                 @Size(max = 256) String webhookClientSecret, Integer feeBp, Integer feeFixedCents, @Size(max = 16) String taxMode) {
        public Map<String, String> toValues() {
            Map<String, String> m = new HashMap<>();
            if (enabled != null) m.put(SettingKeys.PAGOPLUX_ENABLED, enabled.trim());
            if (mode != null) m.put(SettingKeys.PAGOPLUX_MODE, mode.trim());
            if (establishmentEmail != null) m.put(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL, establishmentEmail.trim());
            if (establishmentName != null) m.put(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, establishmentName.trim());
            if (webhookClientId != null) m.put(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID, webhookClientId.trim());
            if (webhookClientSecret != null && !webhookClientSecret.isBlank()) m.put(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, webhookClientSecret.trim());
            if (feeBp != null) m.put(SettingKeys.BILLING_PAGOPLUX_FEE_BP, feeBp.toString());
            if (feeFixedCents != null) m.put(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS, feeFixedCents.toString());
            if (taxMode != null) m.put(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, taxMode.trim());
            return m;
        }
    }

    /** Resultado de revisar la configuración guardada (no llama a PagoPlux): {@code ok} cuando no falta nada; {@code missing} como en la vista. */
    public record PagoPluxTestResult(boolean ok, List<String> missing) { }
}
