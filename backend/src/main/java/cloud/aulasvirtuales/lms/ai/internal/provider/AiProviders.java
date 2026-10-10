package cloud.aulasvirtuales.lms.ai.internal.provider;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import org.springframework.stereotype.Component;

/** Resuelve el cliente por proveedor. */
@Component
public class AiProviders {
    private final DeepInfraClient deepInfra;
    private final BedrockClient bedrock;

    public AiProviders(DeepInfraClient deepInfra, BedrockClient bedrock) {
        this.deepInfra = deepInfra;
        this.bedrock = bedrock;
    }

    public ChatProvider chat(AiProvider p) { return p == AiProvider.BEDROCK ? bedrock : deepInfra; }
    public EmbeddingProvider embedding(AiProvider p) { return p == AiProvider.BEDROCK ? bedrock : deepInfra; }
    public DeepInfraClient deepInfra() { return deepInfra; }
    public BedrockClient bedrock() { return bedrock; }
}
