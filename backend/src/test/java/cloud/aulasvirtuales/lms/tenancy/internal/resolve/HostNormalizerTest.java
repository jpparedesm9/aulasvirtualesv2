package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class HostNormalizerTest {
    @Test
    void lowercasesStripsPortAndTrailingDot() {
        assertThat(HostNormalizer.normalize("Demo.AulasVirtuales.cloud:8443")).isEqualTo("demo.aulasvirtuales.cloud");
        assertThat(HostNormalizer.normalize("demo.aulasvirtuales.cloud.")).isEqualTo("demo.aulasvirtuales.cloud");
        assertThat(HostNormalizer.normalize(" localhost:8080 ")).isEqualTo("localhost");
        assertThat(HostNormalizer.normalize("[::1]:8080")).isEqualTo("::1");
    }

    @Test
    void nullOrBlankBecomesEmpty() {
        assertThat(HostNormalizer.normalize(null)).isEmpty();
        assertThat(HostNormalizer.normalize("  ")).isEmpty();
    }

    @Test
    void stripsEveryTrailingDot() {
        assertThat(HostNormalizer.normalize("demo.aulasvirtuales.cloud...")).isEqualTo("demo.aulasvirtuales.cloud");
        assertThat(HostNormalizer.normalize("a..b..")).isEqualTo("a..b");
        assertThat(HostNormalizer.normalize("demo.aulasvirtuales.cloud..:8443")).isEqualTo("demo.aulasvirtuales.cloud");
        assertThat(HostNormalizer.normalize("...")).isEmpty();
    }

    @Test
    void stripsMillionsOfTrailingDotsInLinearTime() {
        // Con un substring por punto esto copiaba ~2·10^12 bytes (minutos de CPU); en un solo recorrido son milisegundos.
        String host = "a" + ".".repeat(2_000_000);
        assertThat(assertTimeoutPreemptively(Duration.ofSeconds(5), () -> HostNormalizer.normalize(host))).isEqualTo("a");
    }
}
