package cloud.aulasvirtuales.lms.ai;

import java.util.List;

/**
 * Class: EmbeddingResponse
 *
 * Vectors in the order of the texts. {@code fromCache} = how many came from the cache.
 */
public record EmbeddingResponse(List<float[]> vectors, String modelId, int dimensions, int fromCache) { }
