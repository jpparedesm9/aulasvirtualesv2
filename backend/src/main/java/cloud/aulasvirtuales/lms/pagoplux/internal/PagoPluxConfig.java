package cloud.aulasvirtuales.lms.pagoplux.internal;

/**
 * Ajustes de PagoPlux guardados en el portal (el secreto del webhook viene descifrado) y las tarifas del grupo de cobros. La pimienta
 * del hash NO está aquí: es una propiedad de la aplicación ({@link PagoPluxProperties}).
 */
public record PagoPluxConfig(boolean enabled, String mode, String establishmentEmail, String establishmentName, String webhookClientId,
                             String webhookClientSecret, Integer feeBp, Integer feeFixedCents, String taxMode) {

    /**
     * Todo lo necesario para cobrar está presente (spec §6: correo, nombre, credenciales y ambas tarifas). No mira {@code enabled}: el
     * interruptor lo suma {@code PagoPluxStatus}. Tampoco exige {@code taxMode}: sin él rige {@code BASE0} (spec §4.7), que resuelve
     * {@link PagoPluxConfigProvider}.
     */
    public boolean ready() {
        return filled(mode) && filled(establishmentEmail) && filled(establishmentName) && filled(webhookClientId)
                && filled(webhookClientSecret) && feeBp != null && feeFixedCents != null;
    }

    public boolean prod() { return "prod".equals(mode); }

    private static boolean filled(String s) { return s != null && !s.isBlank(); }

    /** Sin el secreto: el registro puede acabar en un log. */
    @Override
    public String toString() {
        return "PagoPluxConfig[enabled=" + enabled + ", mode=" + mode + ", establishmentEmail=" + establishmentEmail + ", establishmentName="
                + establishmentName + ", webhookClientId=" + webhookClientId + ", webhookClientSecret=" + (filled(webhookClientSecret) ? "***" : null)
                + ", feeBp=" + feeBp + ", feeFixedCents=" + feeFixedCents + ", taxMode=" + taxMode + "]";
    }
}
