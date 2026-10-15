package cloud.aulasvirtuales.lms.ai.internal.config;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.AiTestSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class AiConfigProviderTest extends AbstractIntegrationTest {

    @Autowired AiConfigProvider provider;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;

    @AfterEach
    void clear() { AiTestSettings.clear(settings, BunnyTestSettings.rootId(dataSource)); }

    @Test
    void defaultsWhenNothingIsSaved() {
        AiConfig c = provider.current();
        assertThat(c.isConfigured(AiProvider.BEDROCK)).isFalse();
        assertThat(c.isConfigured(AiProvider.DEEPINFRA)).isFalse();
        assertThat(c.deepInfraBaseUrl()).isEqualTo("https://api.deepinfra.com/v1/openai");
        assertThat(c.maxWait()).isEqualTo(Duration.ofMillis(30_000));
        assertThat(c.fallbackWait()).isEqualTo(Duration.ofMillis(5_000));
        assertThat(c.chatTtl()).isEqualTo(Duration.ofHours(24));
        assertThat(c.embeddingTtl()).isEqualTo(Duration.ofDays(90));
        assertThat(c.providerTimeout()).isEqualTo(Duration.ofMillis(60_000));
        assertThat(c.fastFail()).isEqualTo(Duration.ofMillis(10_000));
        assertThat(c.toString()).doesNotContain("secret");
    }

    @Test
    void readsSavedSettings() {
        UUID root = BunnyTestSettings.rootId(dataSource);
        AiTestSettings.configure(settings, root);
        settings.update(root, Map.of(SettingKeys.AI_QUEUE_MAX_WAIT_MS, "2000", SettingKeys.AI_CACHE_CHAT_TTL_HOURS, "0"));
        AiConfig c = provider.current();
        assertThat(c.isConfigured(AiProvider.DEEPINFRA)).isTrue();
        assertThat(c.isConfigured(AiProvider.BEDROCK)).isTrue();
        assertThat(c.bedrockRegion()).isEqualTo("us-east-1");
        assertThat(c.maxWait()).isEqualTo(Duration.ofMillis(2000));
        assertThat(c.chatTtl()).isZero();
        assertThat(c.toString()).doesNotContain(AiTestSettings.AWS_SECRET).doesNotContain(AiTestSettings.DEEPINFRA_KEY);
    }

    @Test
    void anthropicKeyAndDefaultBaseUrlAreRead() {
        UUID root = BunnyTestSettings.rootId(dataSource);
        assertThat(provider.current().isConfigured(AiProvider.ANTHROPIC)).isFalse();
        settings.update(root, Map.of(SettingKeys.AI_ANTHROPIC_API_KEY, "sk-ant-test-0000000000"));
        AiConfig c = provider.current();
        assertThat(c.isConfigured(AiProvider.ANTHROPIC)).isTrue();
        assertThat(c.anthropicBaseUrl()).isEqualTo("https://api.anthropic.com");
        assertThat(c.toString()).doesNotContain("sk-ant-test-0000000000");
    }
}
