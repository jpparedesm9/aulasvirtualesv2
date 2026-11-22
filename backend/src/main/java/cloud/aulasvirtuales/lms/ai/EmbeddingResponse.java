package cloud.aulasvirtuales.lms.ai;

import java.util.List;

/**
 * Class: EmbeddingResponse
 *
 * Vectores en el orden de los textos. {@code fromCache} = cuántos salieron de la caché.
 */
public record EmbeddingResponse(List<float[]> vectors, String modelId, int dimensions, int fromCache) { }
