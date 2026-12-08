package cloud.aulasvirtuales.lms.calendar.internal.realtimekit;

/**
 * Class: RealtimeKitConfig
 * Current RealtimeKit settings (decrypted). toString() never includes the secrets: this object may end up in a log.
 * Blank presets take their default value. A blank inbox bucket name means "no inbox": the inbox keys are then ignored, even if some are stored.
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

    /**
     * Function: isConfigured
     * Account, app and token, plus both inbox keys when an inbox bucket is named: what is needed to create meetings.
     *
     * Returns:
     * true when meetings can be created.
     */
    public boolean isConfigured() {
        return !accountId.isEmpty() && !appId.isEmpty() && !apiToken.isEmpty()
                && (!hasInbox() || (!inboxAccessKey.isEmpty() && !inboxSecretKey.isEmpty()));
    }

    /**
     * Function: hasInbox
     * Whether recordings are written by RealtimeKit into an inbox bucket (the bucket name is not blank). Without an inbox, RealtimeKit keeps
     * the recording and the backend imports it through the API download URL.
     *
     * Returns:
     * true when an inbox bucket is named.
     */
    public boolean hasInbox() { return !inboxBucket.isEmpty(); }

    @Override
    public String toString() {
        return "RealtimeKitConfig[accountId=" + accountId + ", appId=" + appId + ", apiToken=" + mask(apiToken) + ", inboxBucket=" + inboxBucket
                + ", inboxAccessKey=" + mask(inboxAccessKey) + ", inboxSecretKey=" + mask(inboxSecretKey)
                + ", presetHost=" + presetHost + ", presetParticipant=" + presetParticipant + "]";
    }

    private static String mask(String secret) { return secret.isEmpty() ? "-" : "****"; }

    private static String blankToEmpty(String s) { return s == null ? "" : s.trim(); }
}
