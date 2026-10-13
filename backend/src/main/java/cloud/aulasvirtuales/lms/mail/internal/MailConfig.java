package cloud.aulasvirtuales.lms.mail.internal;

import java.util.ArrayList;
import java.util.List;

/** Ajustes de correo vigentes (descifrados). toString() nunca incluye claves: este objeto puede acabar en un log. */
public record MailConfig(String provider, String fromAddress, String fromName, String replyTo, String brevoApiKey,
                         String cloudflareAccountId, String cloudflareApiToken) {

    public static final String LOG = "log";
    public static final String BREVO = "brevo";
    public static final String CLOUDFLARE = "cloudflare";

    public MailConfig {
        provider = blankToEmpty(provider);
        fromAddress = blankToEmpty(fromAddress);
        fromName = blankToEmpty(fromName);
        replyTo = blankToEmpty(replyTo);
        brevoApiKey = blankToEmpty(brevoApiKey);
        cloudflareAccountId = blankToEmpty(cloudflareAccountId);
        cloudflareApiToken = blankToEmpty(cloudflareApiToken);
    }

    /**
     * Proveedor que se usará. Sin proveedor guardado, Cloudflare (el proveedor por defecto) si ya tiene cuenta, token y
     * remitente; si no, {@code log}, para que una plataforma sin configurar arranque y no pierda correos con errores.
     */
    public String effectiveProvider() {
        if (!provider.isEmpty()) return provider;
        return missingFor(CLOUDFLARE).isEmpty() ? CLOUDFLARE : LOG;
    }

    /** Claves de ajuste que faltan para que el proveedor elegido pueda enviar. {@code log} no necesita ninguna. */
    public List<String> missing() { return missingFor(effectiveProvider()); }

    private List<String> missingFor(String p) {
        List<String> missing = new ArrayList<>();
        if (BREVO.equals(p)) {
            if (fromAddress.isEmpty()) missing.add("mail.from_address");
            if (brevoApiKey.isEmpty()) missing.add("mail.brevo.api_key");
        } else if (CLOUDFLARE.equals(p)) {
            if (fromAddress.isEmpty()) missing.add("mail.from_address");
            if (cloudflareAccountId.isEmpty()) missing.add("mail.cloudflare.account_id");
            if (cloudflareApiToken.isEmpty()) missing.add("mail.cloudflare.api_token");
        }
        return missing;
    }

    /** Hay un proveedor real elegido y con todo lo necesario. */
    public boolean isConfigured() { return !LOG.equals(effectiveProvider()) && missing().isEmpty(); }

    /** Lo propuesto (no vacío) sobre lo vigente: para probar antes de guardar. */
    public MailConfig withProposed(String provider, String fromAddress, String fromName, String replyTo, String brevoApiKey,
                                   String cloudflareAccountId, String cloudflareApiToken) {
        return new MailConfig(or(provider, this.provider), or(fromAddress, this.fromAddress), or(fromName, this.fromName),
                or(replyTo, this.replyTo), or(brevoApiKey, this.brevoApiKey), or(cloudflareAccountId, this.cloudflareAccountId),
                or(cloudflareApiToken, this.cloudflareApiToken));
    }

    @Override
    public String toString() {
        return "MailConfig[provider=" + effectiveProvider() + ", fromAddress=" + fromAddress + ", fromName=" + fromName
                + ", replyTo=" + replyTo + ", brevoApiKey=" + mask(brevoApiKey) + ", cloudflareAccountId=" + cloudflareAccountId
                + ", cloudflareApiToken=" + mask(cloudflareApiToken) + "]";
    }

    private static String mask(String secret) { return secret.isEmpty() ? "-" : "****"; }

    private static String blankToEmpty(String s) { return s == null ? "" : s.trim(); }

    private static String or(String proposed, String current) { return proposed == null || proposed.isBlank() ? current : proposed.trim(); }
}
