package cloud.aulasvirtuales.lms.ai.internal.provider;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import org.springframework.stereotype.Component;

/** Resuelve el cliente por proveedor. Los switch no tienen default: un proveedor nuevo no compila sin implementarse. */
@Component
public class AiProviders {
    private final DeepInfraClient deepInfra;
    private final BedrockClient bedrock;
    private final AnthropicClient anthropic;

    public AiProviders(DeepInfraClient deepInfra, BedrockClient bedrock, AnthropicClient anthropic) {
        this.deepInfra = deepInfra;
        this.bedrock = bedrock;
        this.anthropic = anthropic;
    }

    public ChatProvider chat(AiProvider p) {
        return switch (p) {
            case BEDROCK -> bedrock;
            case DEEPINFRA -> deepInfra;
            case ANTHROPIC -> anthropic;
        };
    }

    public EmbeddingProvider embedding(AiProvider p) {
        return switch (p) {
            case BEDROCK -> bedrock;
            case DEEPINFRA -> deepInfra;
            case ANTHROPIC -> throw new IllegalStateException("Anthropic no ofrece embeddings");
        };
    }

    public DeepInfraClient deepInfra() { return deepInfra; }
    public BedrockClient bedrock() { return bedrock; }
    public AnthropicClient anthropic() { return anthropic; }
}
