package cloud.aulasvirtuales.lms.mail.internal;

import java.util.ArrayList;
import java.util.List;

/** Ajustes de correo vigentes (descifrados). toString() nunca incluye la clave: este objeto puede acabar en un log. */
public record MailConfig(String provider, String fromAddress, String fromName, String replyTo, String brevoApiKey) {

    public static final String LOG = "log";
    public static final String BREVO = "brevo";

    public MailConfig {
        provider = blankToEmpty(provider);
        fromAddress = blankToEmpty(fromAddress);
        fromName = blankToEmpty(fromName);
        replyTo = blankToEmpty(replyTo);
        brevoApiKey = blankToEmpty(brevoApiKey);
    }

    /** Proveedor que se usará: sin ajuste guardado, {@code log}. */
    public String effectiveProvider() { return provider.isEmpty() ? LOG : provider; }

    /** Claves de ajuste que faltan para que el proveedor elegido pueda enviar. {@code log} no necesita ninguna. */
    public List<String> missing() {
        List<String> missing = new ArrayList<>();
        if (BREVO.equals(effectiveProvider())) {
            if (fromAddress.isEmpty()) missing.add("mail.from_address");
            if (brevoApiKey.isEmpty()) missing.add("mail.brevo.api_key");
        }
        return missing;
    }

    /** Hay un proveedor real elegido y con todo lo necesario. */
    public boolean isConfigured() { return !LOG.equals(effectiveProvider()) && missing().isEmpty(); }

    /** Lo propuesto (no vacío) sobre lo vigente: para probar antes de guardar. */
    public MailConfig withProposed(String provider, String fromAddress, String fromName, String replyTo, String brevoApiKey) {
        return new MailConfig(or(provider, this.provider), or(fromAddress, this.fromAddress), or(fromName, this.fromName),
                or(replyTo, this.replyTo), or(brevoApiKey, this.brevoApiKey));
    }

    @Override
    public String toString() {
        return "MailConfig[provider=" + effectiveProvider() + ", fromAddress=" + fromAddress + ", fromName=" + fromName
                + ", replyTo=" + replyTo + ", brevoApiKey=" + (brevoApiKey.isEmpty() ? "-" : "****") + "]";
    }

    private static String blankToEmpty(String s) { return s == null ? "" : s.trim(); }

    private static String or(String proposed, String current) { return proposed == null || proposed.isBlank() ? current : proposed.trim(); }
}
