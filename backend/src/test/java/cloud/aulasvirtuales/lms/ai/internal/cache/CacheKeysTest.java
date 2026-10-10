package cloud.aulasvirtuales.lms.ai.internal.cache;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.ai.ChatMessage;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CacheKeysTest {

    @Test
    void sameInputsSameKeyRegardlessOfMapOrder() {
        List<ChatMessage> m = List.of(ChatMessage.stableSystem("Eres un tutor"), ChatMessage.user("¿Qué es un átomo?"));
        byte[] a = CacheKeys.chat("DEEPINFRA:m", m, 256, true, Map.of("x", 1, "y", "z"));
        byte[] b = CacheKeys.chat("DEEPINFRA:m", m, 256, true, new java.util.LinkedHashMap<>(Map.of("y", "z", "x", 1)));
        assertThat(a).hasSize(32).isEqualTo(b);
    }

    @Test
    void anyDifferenceChangesTheKey() {
        List<ChatMessage> m = List.of(ChatMessage.user("hola"));
        byte[] base = CacheKeys.chat("DEEPINFRA:m", m, 256, false, Map.of());
        assertThat(CacheKeys.chat("BEDROCK:m", m, 256, false, Map.of())).isNotEqualTo(base);
        assertThat(CacheKeys.chat("DEEPINFRA:m", m, 257, false, Map.of())).isNotEqualTo(base);
        assertThat(CacheKeys.chat("DEEPINFRA:m", m, 256, true, Map.of())).isNotEqualTo(base);
        assertThat(CacheKeys.chat("DEEPINFRA:m", List.of(ChatMessage.user("hola ")), 256, false, Map.of())).isNotEqualTo(base);
        assertThat(CacheKeys.chat("DEEPINFRA:m", List.of(ChatMessage.system("hola")), 256, false, Map.of())).isNotEqualTo(base);
    }

    @Test
    void embeddingKeyNormalizesWhitespaceOnly() {
        assertThat(CacheKeys.embedding("m", 1024, Map.of(), "a  b\n c")).isEqualTo(CacheKeys.embedding("m", 1024, Map.of(), "a b c"));
        assertThat(CacheKeys.embedding("m", 1024, Map.of(), "a b c")).isNotEqualTo(CacheKeys.embedding("m", 1024, Map.of(), "A b c"));
        assertThat(CacheKeys.normalize("  x \t y  ")).isEqualTo("x y");
    }

    @Test
    void embeddingKeyDependsOnDimensionsAndExtraParams() {
        byte[] d1024 = CacheKeys.embedding("BEDROCK:amazon.titan-embed-text-v2:0", 1024, Map.of(), "hola");
        byte[] d512 = CacheKeys.embedding("BEDROCK:amazon.titan-embed-text-v2:0", 512, Map.of(), "hola");
        assertThat(d1024).hasSize(32).isNotEqualTo(d512);
        assertThat(CacheKeys.embedding("m", null, Map.of(), "hola")).isNotEqualTo(CacheKeys.embedding("m", 1024, Map.of(), "hola"));
        assertThat(CacheKeys.embedding("m", 1024, Map.of("normalize", true), "hola")).isNotEqualTo(CacheKeys.embedding("m", 1024, Map.of(), "hola"));
        assertThat(CacheKeys.embedding("m", 1024, Map.of("a", 1, "b", 2), "hola"))
                .isEqualTo(CacheKeys.embedding("m", 1024, new java.util.LinkedHashMap<>(Map.of("b", 2, "a", 1)), "hola"));
        assertThat(CacheKeys.embedding("m", 1024, null, "a  b")).isEqualTo(CacheKeys.embedding("m", 1024, Map.of(), "a b"));
    }
}
