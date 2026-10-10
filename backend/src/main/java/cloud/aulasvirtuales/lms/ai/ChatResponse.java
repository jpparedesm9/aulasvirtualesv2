package cloud.aulasvirtuales.lms.ai;

public record ChatResponse(String content, AiProvider provider, String modelId, boolean wasFallback, boolean fromCache,
                           int promptTokens, int completionTokens, int cachedTokens, long latencyMs, long queueWaitMs) { }
