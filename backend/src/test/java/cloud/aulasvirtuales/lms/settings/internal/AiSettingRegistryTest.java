package cloud.aulasvirtuales.lms.settings.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import org.junit.jupiter.api.Test;

class AiSettingRegistryTest {

    @Test
    void knowsEveryAiKeyAndMarksSecrets() {
        for (String k : SettingKeys.AI) assertThat(SettingRegistry.require(k)).isNotNull();
        assertThat(SettingRegistry.require(SettingKeys.AI_BEDROCK_SECRET_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.AI_BEDROCK_ACCESS_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.AI_DEEPINFRA_API_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.AI_BEDROCK_REGION).secret()).isFalse();
    }

    @Test
    void validatesValues() {
        assertThat(SettingRegistry.require(SettingKeys.AI_BEDROCK_REGION).validator().apply("us-east-1")).isNull();
        assertThat(SettingRegistry.require(SettingKeys.AI_BEDROCK_REGION).validator().apply("US East")).isNotNull();
        assertThat(SettingRegistry.require(SettingKeys.AI_DEEPINFRA_BASE_URL).validator().apply("https://api.deepinfra.com/v1/openai")).isNull();
        assertThat(SettingRegistry.require(SettingKeys.AI_DEEPINFRA_BASE_URL).validator().apply("http://api.deepinfra.com")).isNotNull();
        assertThat(SettingRegistry.require(SettingKeys.AI_DEEPINFRA_BASE_URL).validator().apply("http://127.0.0.1:9999/v1")).isNull();
        assertThat(SettingRegistry.require(SettingKeys.AI_QUEUE_MAX_WAIT_MS).validator().apply("30000")).isNull();
        assertThat(SettingRegistry.require(SettingKeys.AI_QUEUE_MAX_WAIT_MS).validator().apply("500")).isNotNull();
        assertThat(SettingRegistry.require(SettingKeys.AI_CACHE_CHAT_TTL_HOURS).validator().apply("0")).isNull();
        assertThat(SettingRegistry.require(SettingKeys.AI_CACHE_CHAT_TTL_HOURS).validator().apply("721")).isNotNull();
        assertThat(SettingRegistry.require(SettingKeys.AI_DEEPINFRA_API_KEY).validator().apply("short")).isNotNull();
        assertThatThrownBy(() -> SettingRegistry.require("ai.nope")).isInstanceOf(DomainException.class);
    }

    @Test
    void anthropicKeyIsSecretAndValidated() {
        var key = SettingRegistry.require(SettingKeys.AI_ANTHROPIC_API_KEY);
        assertThat(key.secret()).isTrue();
        assertThat(key.validator().apply("con espacios")).isNotNull();
        assertThat(key.validator().apply("sk-ant-api03-abc_DEF-123")).isNull();
        var url = SettingRegistry.require(SettingKeys.AI_ANTHROPIC_BASE_URL);
        assertThat(url.secret()).isFalse();
        assertThat(url.validator().apply("https://api.anthropic.com")).isNull();
        assertThat(url.validator().apply("http://api.anthropic.com")).isNotNull();
    }
}
