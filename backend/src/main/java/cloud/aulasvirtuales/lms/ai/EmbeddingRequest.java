package cloud.aulasvirtuales.lms.ai;

import java.time.Duration;
import java.util.List;

/**
 * Class: EmbeddingRequest
 *
 * Up to 256 texts of 8,000 characters. {@code maxWait} is interpreted as in {@link ChatRequest}.
 */
public record EmbeddingRequest(List<String> texts, Duration maxWait) {
    public EmbeddingRequest {
        if (texts == null || texts.isEmpty()) throw new IllegalArgumentException("texts vacío");
        if (maxWait != null && maxWait.isNegative()) throw new IllegalArgumentException("maxWait negativo");
        texts = List.copyOf(texts);
    }
}
