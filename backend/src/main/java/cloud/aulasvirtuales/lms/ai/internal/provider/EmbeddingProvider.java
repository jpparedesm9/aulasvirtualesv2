package cloud.aulasvirtuales.lms.ai.internal.provider;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import java.util.List;

public interface EmbeddingProvider {
    AiProvider provider();
    List<float[]> embed(AiConfig cfg, AiModelSpec model, List<String> texts);
}
