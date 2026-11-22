package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.ArrayList;
import java.util.List;

/**
 * Class: PagoPluxConfig
 *
 * Ajustes de PagoPlux guardados en el portal (el secreto del webhook viene descifrado) y las tarifas del grupo de cobros. La pimienta
 * del hash NO está aquí: es una propiedad de la aplicación ({@link PagoPluxProperties}).
 */
public record PagoPluxConfig(boolean enabled, String mode, String establishmentEmail, String establishmentName, String webhookClientId,
                             String webhookClientSecret, Integer feeBp, Integer feeFixedCents, String taxMode) {

    /**
     * Function: ready
     *
     * Todo lo necesario para cobrar está presente (spec §6: correo, nombre, credenciales y ambas tarifas). El nombre del establecimiento
     * cuenta como presente solo si le queda algo tras el saneado con que viaja al Paybox (un {@code &&&} no cuenta). No mira
     * {@code enabled}: el interruptor lo suma {@code PagoPluxStatus}. Tampoco exige {@code taxMode}: sin él rige {@code BASE0} (spec §4.7),
     * que resuelve {@link PagoPluxConfigProvider}.
     */
    public boolean ready() { return missing().isEmpty(); }

    /**
     * Function: missing
     *
     * Los ajustes que faltan para poder cobrar, por su clave (la misma de {@code fields[].key} y de los errores de validación); vacío
     * es lo mismo que {@link #ready()}. No incluye la pimienta del hash: no es un ajuste del portal.
     */
    public List<String> missing() {
        List<String> m = new ArrayList<>();
        if (!filled(mode)) m.add(SettingKeys.PAGOPLUX_MODE);
        if (!filled(establishmentEmail)) m.add(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL);
        if (!establishmentNameUsable()) m.add(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME);
        if (!filled(webhookClientId)) m.add(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID);
        if (!filled(webhookClientSecret)) m.add(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET);
        if (feeBp == null) m.add(SettingKeys.BILLING_PAGOPLUX_FEE_BP);
        if (feeFixedCents == null) m.add(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS);
        return List.copyOf(m);
    }

    public boolean prod() { return "prod".equals(mode); }

    private static boolean filled(String s) { return s != null && !s.isBlank(); }

    /**
     * Function: establishmentNameUsable
     *
     * El nombre del establecimiento viaja al Paybox saneado y cortado a su tope ({@code PayboxRename}): uno como {@code &&&} o {@code {}}
     * no está en blanco pero se queda en nada, y con él el cobro saldría con el parámetro vacío. Se mira lo mismo que se enviaría.
     */
    private boolean establishmentNameUsable() {
        return !ParamSanitizer.clean(establishmentName, PayboxDataBuilder.ESTABLISHMENT_NAME_MAX).isEmpty();
    }

    /**
     * Function: toString
     *
     * Sin el secreto: el registro puede acabar en un log.
     */
    @Override
    public String toString() {
        return "PagoPluxConfig[enabled=" + enabled + ", mode=" + mode + ", establishmentEmail=" + establishmentEmail + ", establishmentName="
                + establishmentName + ", webhookClientId=" + webhookClientId + ", webhookClientSecret=" + (filled(webhookClientSecret) ? "***" : null)
                + ", feeBp=" + feeBp + ", feeFixedCents=" + feeFixedCents + ", taxMode=" + taxMode + "]";
    }
}
