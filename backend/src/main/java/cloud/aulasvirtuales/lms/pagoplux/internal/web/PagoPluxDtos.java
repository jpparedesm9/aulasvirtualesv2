package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import cloud.aulasvirtuales.lms.pagoplux.PayerRules;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.CreateIntent;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.IntentView;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.Payer;
import cloud.aulasvirtuales.lms.pagoplux.internal.TransactionIds;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Cuerpos de la API de PagoPlux: ajustes del portal y pedidos de pago (el módulo no reutiliza los de {@code billing}: no depende de él). */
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

    /**
     * Datos de facturación del pagador (spec §4.2): sirven para el Paybox y no se guardan. La validez de la identificación (cédula o RUC de
     * persona natural) la comprueba {@code IntentService}. Las mismas restricciones que {@code PayerData}, con las que se validan los perfiles
     * de facturación ({@code PayerConstraintsParityTest}).
     */
    public record PayerBody(@NotBlank @Size(max = PayerRules.IDENTIFICATION_MAX) String identification, @NotBlank @Size(max = PayerRules.NAME_MAX) String name,
                            @NotBlank @Size(max = PayerRules.PHONE_MAX) String phone, @NotBlank @Size(max = PayerRules.ADDRESS_MAX) String address,
                            @NotBlank @Email @Size(max = PayerRules.EMAIL_MAX) String email) {
        Payer toPayer() { return new Payer(identification.trim(), name.trim(), phone.trim(), address.trim(), email.trim()); }
    }

    /** Cuerpo de {@code POST …/pagoplux/intents}: el importe no viaja, lo fija el servidor al cotizar el propósito. */
    public record IntentBody(@NotBlank @Pattern(regexp = "PLAN|PACK|MEMBERSHIP") String purpose, @NotBlank @Size(max = 200) String ref,
                             @NotNull @Valid PayerBody payer) {
        CreateIntent toCommand(UUID tenantId, UUID userId) { return new CreateIntent(tenantId, userId, purpose, ref.trim(), payer.toPayer()); }
    }

    /**
     * Cuerpo de {@code POST /api/public/pagoplux/claim}: el {@code id_transaccion} que el Paybox entregó al navegador en {@code onAuthorize}.
     * Solo lo asigna al pedido; liquidar exige el aviso autenticado del procesador.
     */
    public record ClaimBody(@NotNull UUID intentId, @NotBlank @Size(max = TransactionIds.MAX) String transactionId) { }

    /**
     * Estado público del pedido para la página de pago. Sin {@code note}: es el motivo interno de una revisión (identificación distinta,
     * importe distinto…) y esta lectura no lleva sesión.
     */
    public record IntentStatusView(UUID id, String status, String purpose) {
        static IntentStatusView of(IntentView v) { return new IntentStatusView(v.id(), v.status(), v.purpose()); }
    }

    /** Resultado de revisar la configuración guardada (no llama a PagoPlux): {@code ok} cuando no falta nada; {@code missing} como en la vista. */
    public record PagoPluxTestResult(boolean ok, List<String> missing) { }
}
