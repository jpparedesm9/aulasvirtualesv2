package cloud.aulasvirtuales.lms.ai.internal.web;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.AiSlot;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class AiDtos {
    private AiDtos() { }

    // ---------------------------------------------------------------- ajustes
    public record AiSettingsView(List<SettingView> fields, boolean bedrockConfigured, boolean deepInfraConfigured,
                                boolean anthropicConfigured) { }

    /** Ausente = sin cambio; en blanco = borrar (no secretos) o conservar (secretos), como Bunny. */
    public record AiSettingsUpdate(@Size(max = 32) String bedrockRegion, @Size(max = 128) String bedrockAccessKey, @Size(max = 128) String bedrockSecretKey,
                                   @Size(max = 256) String deepInfraApiKey, @Size(max = 512) String deepInfraBaseUrl,
                                   @Size(max = 256) String anthropicApiKey, @Size(max = 512) String anthropicBaseUrl,
                                   @Size(max = 10) String queueMaxWaitMs, @Size(max = 10) String queueFallbackWaitMs,
                                   @Size(max = 10) String cacheChatTtlHours, @Size(max = 10) String cacheEmbeddingTtlDays,
                                   @Size(max = 10) String providerTimeoutMs, @Size(max = 10) String retryFastFailMs) {

        public Map<String, String> toValues() {
            Map<String, String> m = new LinkedHashMap<>();
            put(m, SettingKeys.AI_BEDROCK_REGION, bedrockRegion);
            put(m, SettingKeys.AI_BEDROCK_ACCESS_KEY, bedrockAccessKey);
            put(m, SettingKeys.AI_BEDROCK_SECRET_KEY, bedrockSecretKey);
            put(m, SettingKeys.AI_DEEPINFRA_API_KEY, deepInfraApiKey);
            put(m, SettingKeys.AI_DEEPINFRA_BASE_URL, deepInfraBaseUrl);
            put(m, SettingKeys.AI_ANTHROPIC_API_KEY, anthropicApiKey);
            put(m, SettingKeys.AI_ANTHROPIC_BASE_URL, anthropicBaseUrl);
            put(m, SettingKeys.AI_QUEUE_MAX_WAIT_MS, queueMaxWaitMs);
            put(m, SettingKeys.AI_QUEUE_FALLBACK_WAIT_MS, queueFallbackWaitMs);
            put(m, SettingKeys.AI_CACHE_CHAT_TTL_HOURS, cacheChatTtlHours);
            put(m, SettingKeys.AI_CACHE_EMBEDDING_TTL_DAYS, cacheEmbeddingTtlDays);
            put(m, SettingKeys.AI_PROVIDER_TIMEOUT_MS, providerTimeoutMs);
            put(m, SettingKeys.AI_RETRY_FAST_FAIL_MS, retryFastFailMs);
            return m;
        }

        private static void put(Map<String, String> m, String k, String v) { if (v != null) m.put(k, v); }

        /** Lo propuesto no vacío se superpone a lo vigente (para «Probar» sin guardar). */
        public AiConfig applyTo(AiConfig c) {
            return new AiConfig(or(bedrockRegion, c.bedrockRegion()), or(bedrockAccessKey, c.bedrockAccessKey()), or(bedrockSecretKey, c.bedrockSecretKey()),
                    or(deepInfraApiKey, c.deepInfraApiKey()), or(deepInfraBaseUrl, c.deepInfraBaseUrl()),
                    or(anthropicApiKey, c.anthropicApiKey()), or(anthropicBaseUrl, c.anthropicBaseUrl()),
                    c.maxWait(), c.fallbackWait(), c.chatTtl(), c.embeddingTtl(), c.providerTimeout(), c.fastFail());
        }

        private static String or(String proposed, String current) { return proposed == null || proposed.isBlank() ? current : proposed.trim(); }
    }

    public record TestResult(boolean ok, String step, String message, long elapsedMs) { }

    // ---------------------------------------------------------------- catálogo (Task 12)
    public record ModelView(UUID id, AiProvider provider, AiModelSpec.Kind kind, String modelId, String label, BigDecimal priceIn, BigDecimal priceOut,
                            BigDecimal priceCached, int maxConcurrency, boolean supportsJson, Integer dimensions, Map<String, Object> extraParams,
                            boolean active, int sortOrder, String notes, Boolean lastTestOk, Instant lastTestAt, Integer lastTestMs, boolean assigned) {
        public static ModelView of(AiModelSpec m, boolean assigned) {
            return new ModelView(m.id(), m.provider(), m.kind(), m.modelId(), m.label(), m.priceIn(), m.priceOut(), m.priceCached(), m.maxConcurrency(),
                    m.supportsJson(), m.dimensions(), m.extraParams(), m.active(), m.sortOrder(), m.notes(), m.lastTestOk(), m.lastTestAt(), m.lastTestMs(), assigned);
        }
    }

    public record ModelUpsert(@NotNull AiProvider provider, @NotNull AiModelSpec.Kind kind, @NotBlank @Size(max = 160) String modelId,
                              @NotBlank @Size(max = 80) String label,
                              @DecimalMin("0") BigDecimal priceIn, @DecimalMin("0") BigDecimal priceOut, @DecimalMin("0") BigDecimal priceCached,
                              @NotNull @Min(1) @Max(10000) Integer maxConcurrency, @NotNull Boolean supportsJson, @Min(64) @Max(8192) Integer dimensions,
                              Map<String, Object> extraParams, @NotNull Boolean active, @NotNull @Min(0) @Max(100000) Integer sortOrder, @Size(max = 500) String notes) { }

    public record ModelTestResult(boolean ok, String message, long elapsedMs, int promptTokens, int completionTokens, Boolean jsonHonored) { }

    // ---------------------------------------------------------------- asignaciones y uso (Task 13)
    public record AssignmentView(AiSlot slot, ModelView primary, List<ModelView> fallbacks, double temperature, Integer maxTokens, boolean ready) { }

    public record AssignmentUpdate(UUID primaryModelId, List<UUID> fallbackModelIds, @NotNull Double temperature, Integer maxTokens) { }

    public record UsageView(int days, List<ModelUsageView> models, List<TenantUsageView> topTenants, Map<String, Integer> inFlight) { }
    public record ModelUsageView(AiProvider provider, String modelId, long calls, long promptTokens, long completionTokens, long cachedTokens,
                                 BigDecimal costUsd, long spilloverCalls, long cacheCalls, long errorCalls, int p50LatencyMs, int p95LatencyMs, int p95QueueMs,
                                 boolean circuitOpen) { }
    public record TenantUsageView(UUID tenantId, long calls, BigDecimal costUsd) { }
}
