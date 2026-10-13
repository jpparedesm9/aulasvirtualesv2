package cloud.aulasvirtuales.lms.mail.internal.web;

import cloud.aulasvirtuales.lms.mail.internal.MailConfig;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MailSettingsDtos {
    private MailSettingsDtos() { }

    /** {@code provider} = el efectivo («log» si no hay ninguno); {@code configured} = envía de verdad y no le falta nada. */
    public record MailView(List<SettingView> fields, String provider, boolean configured, List<String> missing) { }

    /** Ausente = sin cambio; en blanco = borrar (no secretos) o conservar (secretos), como el resto de ajustes del portal. */
    public record MailUpdate(@Size(max = 16) String provider, @Size(max = 254) String fromAddress, @Size(max = 100) String fromName,
                             @Size(max = 254) String replyTo, @Size(max = 256) String brevoApiKey,
                             @Size(max = 64) String cloudflareAccountId, @Size(max = 256) String cloudflareApiToken) {

        public Map<String, String> toValues() {
            Map<String, String> m = new LinkedHashMap<>();
            if (provider != null) m.put(SettingKeys.MAIL_PROVIDER, provider);
            if (fromAddress != null) m.put(SettingKeys.MAIL_FROM_ADDRESS, fromAddress);
            if (fromName != null) m.put(SettingKeys.MAIL_FROM_NAME, fromName);
            if (replyTo != null) m.put(SettingKeys.MAIL_REPLY_TO, replyTo);
            if (brevoApiKey != null) m.put(SettingKeys.MAIL_BREVO_API_KEY, brevoApiKey);
            if (cloudflareAccountId != null) m.put(SettingKeys.MAIL_CLOUDFLARE_ACCOUNT_ID, cloudflareAccountId);
            if (cloudflareApiToken != null) m.put(SettingKeys.MAIL_CLOUDFLARE_API_TOKEN, cloudflareApiToken);
            return m;
        }

        /** Lo que quedará guardado tras el PUT (mismas reglas de en blanco que {@link #toValues()}). */
        public MailConfig mergeInto(MailConfig c) {
            return new MailConfig(plain(provider, c.provider()), plain(fromAddress, c.fromAddress()), plain(fromName, c.fromName()),
                    plain(replyTo, c.replyTo()), secret(brevoApiKey, c.brevoApiKey()), plain(cloudflareAccountId, c.cloudflareAccountId()),
                    secret(cloudflareApiToken, c.cloudflareApiToken()));
        }

        /** Para «Probar»: lo propuesto no vacío se superpone a lo guardado. */
        public MailConfig applyTo(MailConfig c) {
            return c.withProposed(provider, fromAddress, fromName, replyTo, brevoApiKey, cloudflareAccountId, cloudflareApiToken);
        }

        private static String secret(String proposed, String current) {
            return proposed == null || proposed.isBlank() ? current : proposed.trim();
        }

        private static String plain(String proposed, String current) {
            if (proposed == null) return current;
            return proposed.isBlank() ? null : proposed.trim();
        }
    }

    /** «Probar»: valores propuestos (opcionales) y, si {@code sendTo} viene, un correo de prueba real a esa dirección. */
    public record MailTestRequest(@Valid MailUpdate settings, @Size(max = 254) String sendTo) { }
}
