package cloud.aulasvirtuales.lms.ai.internal.catalog;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Una fila de ai_model lista para llamar. Precios en USD por 1M tokens (null = desconocido → costo 0). */
public record AiModelSpec(UUID id, AiProvider provider, Kind kind, String modelId, String label,
                          BigDecimal priceIn, BigDecimal priceOut, BigDecimal priceCached,
                          int maxConcurrency, boolean supportsJson, Integer dimensions, Map<String, Object> extraParams,
                          boolean active, int sortOrder, String notes, Boolean lastTestOk, Instant lastTestAt, Integer lastTestMs) {

    public enum Kind { CHAT, EMBEDDING }

    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);

    public String key() { return provider + ":" + modelId; }

    /** Los cacheados son parte de la entrada, nunca más que ella; sin precio de caché se cobran como entrada. */
    public BigDecimal costUsd(int promptTokens, int completionTokens, int cachedTokens) {
        if (priceIn == null && priceOut == null) return BigDecimal.ZERO.setScale(6, RoundingMode.HALF_UP);
        BigDecimal in = priceIn == null ? BigDecimal.ZERO : priceIn;
        BigDecimal out = priceOut == null ? BigDecimal.ZERO : priceOut;
        BigDecimal cachedPrice = priceCached == null ? in : priceCached;
        int cached = Math.max(0, Math.min(cachedTokens, promptTokens));
        int fresh = Math.max(0, promptTokens - cached);
        BigDecimal total = in.multiply(BigDecimal.valueOf(fresh))
                .add(cachedPrice.multiply(BigDecimal.valueOf(cached)))
                .add(out.multiply(BigDecimal.valueOf(Math.max(0, completionTokens))));
        return total.divide(MILLION, 6, RoundingMode.HALF_UP);
    }
}
