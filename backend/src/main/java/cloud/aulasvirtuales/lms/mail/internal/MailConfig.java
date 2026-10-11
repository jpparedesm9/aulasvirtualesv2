package cloud.aulasvirtuales.lms.mail.internal;

import java.util.ArrayList;
import java.util.List;

/**
 * Ajustes vigentes del correo saliente (portal superadmin, cifrados). {@code provider} nulo = «log» (solo registro), así una
 * instalación nueva arranca sin proveedor. Cambiar de proveedor (p. ej. a SES) es un ajuste más, no un despliegue.
 */
public record MailConfig(String provider, String fromAddress, String fromName, String replyTo, String brevoApiKey) {

    public static final String LOG = "log";
    public static final String BREVO = "brevo";

    public String effectiveProvider() {
        return provider == null || provider.isBlank() ? LOG : provider;
    }

    /** Claves de ajuste que faltan para poder enviar con el proveedor elegido (vacía = listo). */
    public List<String> missing() {
        List<String> m = new ArrayList<>();
        if (BREVO.equals(effectiveProvider())) {
            if (blank(fromAddress)) m.add("mail.from_address");
            if (blank(brevoApiKey)) m.add("mail.brevo.api_key");
        }
        return m;
    }

    /** Envía de verdad (no solo registra) y tiene todo lo necesario. */
    public boolean isConfigured() {
        return !LOG.equals(effectiveProvider()) && missing().isEmpty();
    }

    /** Lo propuesto no vacío se superpone a lo guardado (para «Probar» sin guardar); en blanco o nulo = usar el vigente. */
    public MailConfig withProposed(String provider, String fromAddress, String fromName, String replyTo, String brevoApiKey) {
        return new MailConfig(pick(provider, this.provider), pick(fromAddress, this.fromAddress), pick(fromName, this.fromName),
                pick(replyTo, this.replyTo), pick(brevoApiKey, this.brevoApiKey));
    }

    private static String pick(String proposed, String current) {
        return blank(proposed) ? current : proposed.trim();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    @Override
    public String toString() {   // nunca la clave en logs
        return "MailConfig[provider=" + effectiveProvider() + ", from=" + fromAddress + ", brevoApiKey=" + (blank(brevoApiKey) ? "-" : "***") + "]";
    }
}
