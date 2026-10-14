package cloud.aulasvirtuales.lms.ai.internal.config;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import java.time.Duration;

/** Credenciales y parámetros vigentes (spec §4). toString no revela secretos. */
public record AiConfig(String bedrockRegion, String bedrockAccessKey, String bedrockSecretKey,
                       String deepInfraApiKey, String deepInfraBaseUrl,
                       String anthropicApiKey, String anthropicBaseUrl,
                       Duration maxWait, Duration fallbackWait, Duration chatTtl, Duration embeddingTtl,
                       Duration providerTimeout, Duration fastFail) {

    public static final String DEFAULT_DEEPINFRA_BASE_URL = "https://api.deepinfra.com/v1/openai";
    public static final String DEFAULT_ANTHROPIC_BASE_URL = "https://api.anthropic.com";

    public boolean isConfigured(AiProvider p) {
        return switch (p) {
            case BEDROCK -> notBlank(bedrockRegion) && notBlank(bedrockAccessKey) && notBlank(bedrockSecretKey);
            case DEEPINFRA -> notBlank(deepInfraApiKey) && notBlank(deepInfraBaseUrl);
            case ANTHROPIC -> notBlank(anthropicApiKey) && notBlank(anthropicBaseUrl);
        };
    }

    /** Auxiliar de pruebas: la misma configuración con otra clave de DeepInfra. */
    public AiConfig withKey(String k) {
        return new AiConfig(bedrockRegion, bedrockAccessKey, bedrockSecretKey, k, deepInfraBaseUrl, anthropicApiKey, anthropicBaseUrl, maxWait, fallbackWait, chatTtl, embeddingTtl, providerTimeout, fastFail);
    }

    /** Auxiliar de pruebas: la misma configuración con otra clave de Anthropic. */
    public AiConfig withAnthropicKey(String k) {
        return new AiConfig(bedrockRegion, bedrockAccessKey, bedrockSecretKey, deepInfraApiKey, deepInfraBaseUrl, k, anthropicBaseUrl, maxWait, fallbackWait, chatTtl, embeddingTtl, providerTimeout, fastFail);
    }

    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }

    @Override
    public String toString() {
        return "AiConfig[bedrock=" + isConfigured(AiProvider.BEDROCK) + ", deepinfra=" + isConfigured(AiProvider.DEEPINFRA) + ", anthropic=" + isConfigured(AiProvider.ANTHROPIC) + "]";
    }
}
