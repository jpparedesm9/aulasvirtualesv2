package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.ArrayList;
import java.util.List;

/**
 * Class: PagoPluxConfig
 *
 * PagoPlux settings stored in the portal (the webhook secret comes decrypted) and the fees of the billing group. The hash pepper is NOT
 * here: it is an application property ({@link PagoPluxProperties}).
 */
public record PagoPluxConfig(boolean enabled, String mode, String establishmentEmail, String establishmentName, String webhookClientId,
                             String webhookClientSecret, Integer feeBp, Integer feeFixedCents, String taxMode) {

    /**
     * Function: ready
     *
     * Everything needed to charge is present (spec §6: email, name, credentials and both fees). The establishment name counts as present
     * only if something remains of it after the sanitizing with which it travels to the Paybox (a {@code &&&} does not count). It does not
     * look at {@code enabled}: the switch is added by {@code PagoPluxStatus}. Nor does it require {@code taxMode}: without it {@code BASE0}
     * applies (spec §4.7), which {@link PagoPluxConfigProvider} resolves.
     */
    public boolean ready() { return missing().isEmpty(); }

    /**
     * Function: missing
     *
     * The settings missing in order to charge, by their key (the same as {@code fields[].key} and the validation errors); empty is the same
     * as {@link #ready()}. It does not include the hash pepper: it is not a portal setting.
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
     * The establishment name travels to the Paybox sanitized and cut to its cap ({@code PayboxRename}): one such as {@code &&&} or
     * {@code {}} is not blank but ends up as nothing, and with it the charge would go out with the parameter empty. What would be sent is
     * what is checked.
     */
    private boolean establishmentNameUsable() {
        return !ParamSanitizer.clean(establishmentName, PayboxDataBuilder.ESTABLISHMENT_NAME_MAX).isEmpty();
    }

    /**
     * Function: toString
     *
     * Without the secret: the record can end up in a log.
     */
    @Override
    public String toString() {
        return "PagoPluxConfig[enabled=" + enabled + ", mode=" + mode + ", establishmentEmail=" + establishmentEmail + ", establishmentName="
                + establishmentName + ", webhookClientId=" + webhookClientId + ", webhookClientSecret=" + (filled(webhookClientSecret) ? "***" : null)
                + ", feeBp=" + feeBp + ", feeFixedCents=" + feeFixedCents + ", taxMode=" + taxMode + "]";
    }
}
