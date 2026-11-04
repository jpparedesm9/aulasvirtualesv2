package cloud.aulasvirtuales.lms.calendar.internal.realtimekit;

/**
 * Ajustes vigentes de RealtimeKit (descifrados). toString() nunca incluye los secretos: este objeto puede acabar en un log.
 * Los presets en blanco toman su valor por defecto.
 */
public record RealtimeKitConfig(String accountId, String appId, String apiToken, String inboxBucket, String inboxAccessKey,
                                String inboxSecretKey, String presetHost, String presetParticipant) {

    public static final String DEFAULT_PRESET_HOST = "group_call_host";
    public static final String DEFAULT_PRESET_PARTICIPANT = "group_call_participant";

    public RealtimeKitConfig {
        accountId = blankToEmpty(accountId);
        appId = blankToEmpty(appId);
        apiToken = blankToEmpty(apiToken);
        inboxBucket = blankToEmpty(inboxBucket);
        inboxAccessKey = blankToEmpty(inboxAccessKey);
        inboxSecretKey = blankToEmpty(inboxSecretKey);
        presetHost = blankToEmpty(presetHost).isEmpty() ? DEFAULT_PRESET_HOST : presetHost.trim();
        presetParticipant = blankToEmpty(presetParticipant).isEmpty() ? DEFAULT_PRESET_PARTICIPANT : presetParticipant.trim();
    }

    /** Cuenta, app, token y bandeja con sus credenciales: lo necesario para crear reuniones que graban a R2. */
    public boolean isConfigured() {
        return !accountId.isEmpty() && !appId.isEmpty() && !apiToken.isEmpty()
                && !inboxBucket.isEmpty() && !inboxAccessKey.isEmpty() && !inboxSecretKey.isEmpty();
    }

    @Override
    public String toString() {
        return "RealtimeKitConfig[accountId=" + accountId + ", appId=" + appId + ", apiToken=" + mask(apiToken) + ", inboxBucket=" + inboxBucket
                + ", inboxAccessKey=" + mask(inboxAccessKey) + ", inboxSecretKey=" + mask(inboxSecretKey)
                + ", presetHost=" + presetHost + ", presetParticipant=" + presetParticipant + "]";
    }

    private static String mask(String secret) { return secret.isEmpty() ? "-" : "****"; }

    private static String blankToEmpty(String s) { return s == null ? "" : s.trim(); }
}
