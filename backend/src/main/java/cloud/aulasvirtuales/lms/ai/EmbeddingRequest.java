package cloud.aulasvirtuales.lms.ai;

import java.time.Duration;
import java.util.List;

/**
 * Class: EmbeddingRequest
 *
 * Hasta 256 textos de 8 000 caracteres. {@code maxWait} se interpreta como en {@link ChatRequest}.
 */
public record EmbeddingRequest(List<String> texts, Duration maxWait) {
    public EmbeddingRequest {
        if (texts == null || texts.isEmpty()) throw new IllegalArgumentException("texts vacío");
        if (maxWait != null && maxWait.isNegative()) throw new IllegalArgumentException("maxWait negativo");
        texts = List.copyOf(texts);
    }
}
