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

    /** {@code configured} = there is what meetings need (account, app, token and, if an inbox bucket is named, both its keys). */
    public record RealtimeKitView(List<SettingView> fields, boolean configured, String webhookUrl) { }

    /**
     * Absent = no change; blank = clear (non-secrets) or keep (secrets), like the video service. The length caps only bound the body: the
     * format of each value is validated by the settings registry. A blank {@code inboxBucket} means "no inbox".
     */
    public record RealtimeKitUpdate(@Size(max = 64) String accountId, @Size(max = 64) String appId, @Size(max = 600) String apiToken,
                                    @Size(max = 64) String inboxBucket, @Size(max = 600) String inboxAccessKey,
                                    @Size(max = 600) String inboxSecretKey, @Size(max = 100) String presetHost,
                                    @Size(max = 100) String presetParticipant) {

        /** Spring MVC may log the body (DEBUG/TRACE): neither the token nor the inbox keys leave from here. */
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

        /** The non-blank proposed values over the current ones (for "Probar conexión" before saving). */
        public RealtimeKitConfig applyTo(RealtimeKitConfig current) {
            return new RealtimeKitConfig(or(accountId, current.accountId()), or(appId, current.appId()), or(apiToken, current.apiToken()),
                    or(inboxBucket, current.inboxBucket()), or(inboxAccessKey, current.inboxAccessKey()),
                    or(inboxSecretKey, current.inboxSecretKey()), or(presetHost, current.presetHost()),
                    or(presetParticipant, current.presetParticipant()));
        }

        private static String or(String proposed, String current) { return proposed == null || proposed.isBlank() ? current : proposed.trim(); }
    }

    /**
     * Result of "Probar conexión". {@code inboxOk} is {@code null} when no inbox bucket is configured (nothing was probed). {@code error} is
     * a fixed code, never an exception message: {@code not-configured}, {@code api-unreachable}, {@code inbox-unreachable}, or null when all
     * is well.
     */
    public record TestResult(boolean apiOk, Boolean inboxOk, String error) { }
}
