package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.UUID;

/** Credenciales de IA de prueba (apuntan a los proveedores simulados, que no validan firmas). */
public final class AiTestSettings {
    public static final String DEEPINFRA_KEY = "test-deepinfra-key-0000";
    public static final String ANTHROPIC_KEY = "sk-ant-test-0000000000";
    public static final String AWS_ACCESS = "AKIATESTACCESSKEY000";
    public static final String AWS_SECRET = "test-aws-secret-key-0000000000";

    private AiTestSettings() { }

    public static void configure(PlatformSettings settings, UUID actor) {
        settings.update(actor, Map.of(
                SettingKeys.AI_BEDROCK_REGION, "us-east-1",
                SettingKeys.AI_BEDROCK_ACCESS_KEY, AWS_ACCESS,
                SettingKeys.AI_BEDROCK_SECRET_KEY, AWS_SECRET,
                SettingKeys.AI_DEEPINFRA_API_KEY, DEEPINFRA_KEY,
                SettingKeys.AI_DEEPINFRA_BASE_URL, FakeDeepInfra.get().baseUrl()));
    }

    public static void clear(PlatformSettings settings, UUID actor) {
        for (String k : SettingKeys.AI) settings.clear(actor, k);
    }
}
