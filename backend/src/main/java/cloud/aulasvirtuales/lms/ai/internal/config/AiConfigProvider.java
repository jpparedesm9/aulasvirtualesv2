package cloud.aulasvirtuales.lms.ai.internal.config;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/** Lee los ajustes ai.* del portal (cifrados, recarga en caliente con la caché de settings). BD caída = «sin configurar», nunca 500. */
@Component
public class AiConfigProvider {

    private static final Logger log = LoggerFactory.getLogger(AiConfigProvider.class);

    private final PlatformSettings settings;

    public AiConfigProvider(PlatformSettings settings) { this.settings = settings; }

    public AiConfig current() {
        Map<String, String> v;
        try {
            v = settings.snapshot().values();
        } catch (DataAccessException e) {
            log.warn("No se pudieron leer los ajustes de IA ({}); se trata como sin configurar", e.getClass().getSimpleName());
            v = Map.of();
        }
        return new AiConfig(v.get(SettingKeys.AI_BEDROCK_REGION), v.get(SettingKeys.AI_BEDROCK_ACCESS_KEY), v.get(SettingKeys.AI_BEDROCK_SECRET_KEY),
                v.get(SettingKeys.AI_DEEPINFRA_API_KEY), v.getOrDefault(SettingKeys.AI_DEEPINFRA_BASE_URL, AiConfig.DEFAULT_DEEPINFRA_BASE_URL),
                v.get(SettingKeys.AI_ANTHROPIC_API_KEY), v.getOrDefault(SettingKeys.AI_ANTHROPIC_BASE_URL, AiConfig.DEFAULT_ANTHROPIC_BASE_URL),
                millis(v, SettingKeys.AI_QUEUE_MAX_WAIT_MS, 30_000), millis(v, SettingKeys.AI_QUEUE_FALLBACK_WAIT_MS, 5_000),
                Duration.ofHours(num(v, SettingKeys.AI_CACHE_CHAT_TTL_HOURS, 24)), Duration.ofDays(num(v, SettingKeys.AI_CACHE_EMBEDDING_TTL_DAYS, 90)),
                millis(v, SettingKeys.AI_PROVIDER_TIMEOUT_MS, 60_000), millis(v, SettingKeys.AI_RETRY_FAST_FAIL_MS, 10_000));
    }

    private static Duration millis(Map<String, String> v, String key, long def) { return Duration.ofMillis(num(v, key, def)); }

    private static long num(Map<String, String> v, String key, long def) {
        String s = v.get(key);
        if (s == null) return def;
        try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { return def; }
    }
}
