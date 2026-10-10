package cloud.aulasvirtuales.lms.ai.internal.usage;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.AiSlot;
import java.math.BigDecimal;
import java.util.UUID;

/** Una fila de ai_call. Nunca lleva texto. */
public record AiCallRecord(UUID tenantId, AiSlot slot, AiProvider provider, String modelId, boolean wasFallback, boolean fromCache,
                           int promptTokens, int completionTokens, int cachedTokens, long latencyMs, long queueWaitMs,
                           Outcome outcome, BigDecimal costUsd) {
    public enum Outcome { OK, CACHE, RATE_LIMITED, TIMEOUT, CIRCUIT_OPEN, BUSY, INVALID, ERROR }
}
