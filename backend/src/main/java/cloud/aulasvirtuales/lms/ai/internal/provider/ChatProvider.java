package cloud.aulasvirtuales.lms.ai.internal.provider;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.ChatMessage;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import java.util.List;

public interface ChatProvider {
    AiProvider provider();
    ProviderChat chat(AiConfig cfg, AiModelSpec model, List<ChatMessage> messages, ChatParams params);
}
