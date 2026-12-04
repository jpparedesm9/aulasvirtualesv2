package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Configures documents against {@link FakeVideoService} as the platform administrator would, and clears it after the test. */
public final class DocumentsTestSettings {
    public static final String API_KEY = "vp_test_key_docs_BBBBBBBBBBBBBBBBBBBBBBBB";
    public static final String WEBHOOK_SECRET = "whsec_docs_fake_CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC";

    private DocumentsTestSettings() { }

    /** Registers the documents key in the fake and stores the settings a successful connection would leave. */
    public static void configure(PlatformSettings settings, UUID actor, String baseUrl) {
        FakeVideoService.get().keyScope(API_KEY, FakeVideoService.PROJECT_ID, List.of("documents"));
        settings.update(actor, Map.of(
                SettingKeys.VIDEO_SERVICE_API_BASE_URL, baseUrl,
                SettingKeys.DOCUMENTS_API_KEY, API_KEY,
                SettingKeys.DOCUMENTS_PROJECT_ID, FakeVideoService.PROJECT_ID,
                SettingKeys.DOCUMENTS_WEBHOOK_SECRET, WEBHOOK_SECRET));
    }

    public static void clear(PlatformSettings settings, UUID actor) {
        for (String k : SettingKeys.DOCUMENTS) settings.clear(actor, k);
        settings.clear(actor, SettingKeys.VIDEO_SERVICE_API_BASE_URL);
    }
}
