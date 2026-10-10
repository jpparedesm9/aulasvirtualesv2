package cloud.aulasvirtuales.lms.ai.internal.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AiModelSpecTest {

    static AiModelSpec spec(BigDecimal in, BigDecimal out, BigDecimal cached) {
        return new AiModelSpec(UUID.randomUUID(), AiProvider.DEEPINFRA, AiModelSpec.Kind.CHAT, "m", "M", in, out, cached,
                100, true, null, Map.of(), true, 1, null, null, null, null);
    }

    @Test
    void costUsesCachedPriceForCachedTokensNeverAboveInput() {
        AiModelSpec s = spec(new BigDecimal("1.00"), new BigDecimal("2.00"), new BigDecimal("0.10"));
        // 1000 prompt (400 cached), 500 completion → 600×1 + 400×0.1 + 500×2 = 1640 / 1e6
        assertThat(s.costUsd(1000, 500, 400)).isEqualByComparingTo("0.001640");
        assertThat(s.costUsd(1000, 0, 5000)).isEqualByComparingTo("0.000100");   // cacheados acotados a la entrada
    }

    @Test
    void nullPricesCostZeroAndCachedFallsBackToInputPrice() {
        assertThat(spec(null, null, null).costUsd(1000, 1000, 100)).isEqualByComparingTo("0");
        assertThat(spec(new BigDecimal("1.00"), new BigDecimal("1.00"), null).costUsd(1000, 0, 500)).isEqualByComparingTo("0.001000");
    }

    @Test
    void keyJoinsProviderAndModel() {
        assertThat(spec(null, null, null).key()).isEqualTo("DEEPINFRA:m");
    }
}
