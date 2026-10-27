package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.UUID;

/** Configura VIDEO_SERVICE (apuntando a FakeVideoService) como lo haría el superadministrador, y lo borra después del test. */
public final class VideoServiceTestSettings {
    private VideoServiceTestSettings() { }

    /** {@code baseUrl} = {@link FakeVideoService#baseUrl()}; la entrega cuelga de {@code baseUrl + "/delivery"}. */
    public static void configure(PlatformSettings settings, UUID actor, String baseUrl) {
        settings.update(actor, Map.of(
                SettingKeys.VIDEO_SERVICE_API_BASE_URL, baseUrl,
                SettingKeys.VIDEO_SERVICE_DELIVERY_BASE_URL, baseUrl + "/delivery",
                SettingKeys.VIDEO_SERVICE_PROJECT_ID, FakeVideoService.PROJECT_ID,
                SettingKeys.VIDEO_SERVICE_API_KEY, FakeVideoService.API_KEY,
                SettingKeys.VIDEO_SERVICE_PLAYBACK_SECRET, FakeVideoService.PLAYBACK_SECRET,
                SettingKeys.VIDEO_SERVICE_WEBHOOK_SECRET, FakeVideoService.WEBHOOK_SECRET));
    }

    public static void clear(PlatformSettings settings, UUID actor) {
        for (String k : SettingKeys.VIDEO_SERVICE) settings.clear(actor, k);
    }
}
