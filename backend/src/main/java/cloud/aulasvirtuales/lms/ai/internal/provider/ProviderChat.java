package cloud.aulasvirtuales.lms.ai.internal.provider;

public record ProviderChat(String content, int promptTokens, int completionTokens, int cachedTokens) { }
