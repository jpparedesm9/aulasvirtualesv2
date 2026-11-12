package cloud.aulasvirtuales.lms.auth.internal.sso.web;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.Map;

public final class SsoSettingsDtos {
    private SsoSettingsDtos() { }

    public record GoogleView(String clientId, boolean secretSet) { }

    /** secretExpiresAt: {@code YYYY-MM-DD} o null; expiresSoon: vence en 30 días o menos (o ya venció). */
    public record MicrosoftView(String clientId, boolean secretSet, String secretExpiresAt, boolean expiresSoon) { }

    /** URIs de redirección que el propietario registra en cada app: {@code <app.sso.callback-base-url>/sso/callback/{provider}}. */
    public record RedirectUris(String google, String microsoft) { }

    public record SsoView(GoogleView google, MicrosoftView microsoft, RedirectUris redirectUris) { }

    public record GoogleUpdate(@Size(max = 256) String clientId, @Size(max = 512) String clientSecret) { }

    public record MicrosoftUpdate(@Size(max = 256) String clientId, @Size(max = 512) String clientSecret, @Size(max = 10) String secretExpiresAt) { }

    /**
     * Ausente = sin cambio; los no secretos en blanco se borran; un secreto en blanco conserva el vigente.
     */
    public record SsoUpdate(GoogleUpdate google, MicrosoftUpdate microsoft) {

        public Map<String, String> toValues() {
            Map<String, String> m = new LinkedHashMap<>();
            if (google != null) {
                put(m, SettingKeys.AUTH_GOOGLE_CLIENT_ID, google.clientId());
                put(m, SettingKeys.AUTH_GOOGLE_CLIENT_SECRET, google.clientSecret());
            }
            if (microsoft != null) {
                put(m, SettingKeys.AUTH_MICROSOFT_CLIENT_ID, microsoft.clientId());
                put(m, SettingKeys.AUTH_MICROSOFT_CLIENT_SECRET, microsoft.clientSecret());
                put(m, SettingKeys.AUTH_MICROSOFT_SECRET_EXPIRES_AT, microsoft.secretExpiresAt());
            }
            return m;
        }

        private static void put(Map<String, String> m, String key, String value) {
            if (value != null) m.put(key, value);
        }
    }

    public record SsoTestRequest(@NotBlank String provider) { }

    public record SsoTestResult(boolean ok, String detail) { }
}
