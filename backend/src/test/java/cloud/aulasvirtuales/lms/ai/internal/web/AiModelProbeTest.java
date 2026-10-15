package cloud.aulasvirtuales.lms.ai.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfigProvider;
import cloud.aulasvirtuales.lms.ai.internal.provider.AiProviders;
import cloud.aulasvirtuales.lms.ai.internal.provider.ChatProvider;
import cloud.aulasvirtuales.lms.ai.internal.provider.ProviderException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AiModelProbeTest {

    static AiModelSpec spec(AiProvider p) {
        return new AiModelSpec(UUID.randomUUID(), p, AiModelSpec.Kind.CHAT, "m", "m", null, null, null, 2, false, null, Map.of(), true, 1, null, null, null, null);
    }

    String messageFor(AiProvider p, int status) {
        AiConfigProvider config = mock(AiConfigProvider.class);
        AiConfig cfg = new AiConfig("us-east-1", "ak", "sk", "k", "http://x", "k", "http://x", Duration.ofSeconds(1), Duration.ZERO, Duration.ZERO, Duration.ZERO,
                Duration.ofSeconds(1), Duration.ZERO);
        when(config.current()).thenReturn(cfg);
        ChatProvider cp = mock(ChatProvider.class);
        when(cp.chat(any(), any(), any(), any())).thenThrow(new ProviderException(status, false, "x"));
        AiProviders providers = mock(AiProviders.class);
        when(providers.chat(p)).thenReturn(cp);
        var r = new AiModelProbe(config, providers, mock(AiCatalog.class), JsonMapper.builder().build()).test(spec(p));
        assertThat(r.ok()).isFalse();
        return r.message();
    }

    @Test
    void usPrefixHintOnlyForBedrock() {
        assertThat(messageFor(AiProvider.BEDROCK, 404)).contains("us.");
        assertThat(messageFor(AiProvider.BEDROCK, 400)).contains("us.");
        assertThat(messageFor(AiProvider.ANTHROPIC, 404)).contains("revisa el id del modelo").doesNotContain("us.").doesNotContain("Bedrock");
        assertThat(messageFor(AiProvider.ANTHROPIC, 400)).doesNotContain("us.");
        assertThat(messageFor(AiProvider.DEEPINFRA, 404)).doesNotContain("us.");
    }
}
