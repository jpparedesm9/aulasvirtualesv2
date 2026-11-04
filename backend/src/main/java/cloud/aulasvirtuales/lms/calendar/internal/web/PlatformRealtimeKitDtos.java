package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitConfig;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class PlatformRealtimeKitDtos {
    private PlatformRealtimeKitDtos() { }

    /** {@code configured} = hay lo necesario para crear reuniones que graban (cuenta, app, token y bandeja con sus credenciales). */
    public record RealtimeKitView(List<SettingView> fields, boolean configured, String webhookUrl) { }

    /**
     * Ausente = sin cambio; en blanco = borrar (no secretos) o conservar (secretos), como el servicio de vídeo. Los topes de longitud solo
     * acotan el cuerpo: el formato de cada valor lo valida el registro de ajustes.
     */
    public record RealtimeKitUpdate(@Size(max = 64) String accountId, @Size(max = 64) String appId, @Size(max = 600) String apiToken,
                                    @Size(max = 64) String inboxBucket, @Size(max = 600) String inboxAccessKey,
                                    @Size(max = 600) String inboxSecretKey, @Size(max = 100) String presetHost,
                                    @Size(max = 100) String presetParticipant) {

        /** Spring MVC puede loguear el cuerpo (DEBUG/TRACE): ni el token ni las claves de la bandeja salen de aquí. */
        @Override
        public String toString() {
            return "RealtimeKitUpdate[accountId=" + accountId + ", appId=" + appId + ", apiToken=****, inboxBucket=" + inboxBucket
                    + ", inboxAccessKey=****, inboxSecretKey=****, presetHost=" + presetHost + ", presetParticipant=" + presetParticipant + "]";
        }

        public Map<String, String> toValues() {
            Map<String, String> m = new LinkedHashMap<>();
            if (accountId != null) m.put(SettingKeys.REALTIMEKIT_ACCOUNT_ID, accountId);
            if (appId != null) m.put(SettingKeys.REALTIMEKIT_APP_ID, appId);
            if (apiToken != null) m.put(SettingKeys.REALTIMEKIT_API_TOKEN, apiToken);
            if (inboxBucket != null) m.put(SettingKeys.REALTIMEKIT_INBOX_BUCKET, inboxBucket);
            if (inboxAccessKey != null) m.put(SettingKeys.REALTIMEKIT_INBOX_ACCESS_KEY, inboxAccessKey);
            if (inboxSecretKey != null) m.put(SettingKeys.REALTIMEKIT_INBOX_SECRET_KEY, inboxSecretKey);
            if (presetHost != null) m.put(SettingKeys.REALTIMEKIT_PRESET_HOST, presetHost);
            if (presetParticipant != null) m.put(SettingKeys.REALTIMEKIT_PRESET_PARTICIPANT, presetParticipant);
            return m;
        }

        /** Lo propuesto no vacío sobre lo vigente (para «Probar conexión» antes de guardar). */
        public RealtimeKitConfig applyTo(RealtimeKitConfig current) {
            return new RealtimeKitConfig(or(accountId, current.accountId()), or(appId, current.appId()), or(apiToken, current.apiToken()),
                    or(inboxBucket, current.inboxBucket()), or(inboxAccessKey, current.inboxAccessKey()),
                    or(inboxSecretKey, current.inboxSecretKey()), or(presetHost, current.presetHost()),
                    or(presetParticipant, current.presetParticipant()));
        }

        private static String or(String proposed, String current) { return proposed == null || proposed.isBlank() ? current : proposed.trim(); }
    }

    /**
     * Resultado de «Probar conexión». {@code error} es un código fijo, nunca un mensaje de excepción: {@code not-configured},
     * {@code api-unreachable}, {@code inbox-unreachable}, o nulo si todo va bien.
     */
    public record TestResult(boolean apiOk, boolean inboxOk, String error) { }
}
