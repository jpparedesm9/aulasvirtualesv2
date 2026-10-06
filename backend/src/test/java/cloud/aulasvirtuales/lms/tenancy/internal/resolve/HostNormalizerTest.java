package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import static org.assertj.core.api.Assertions.assertThat;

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
}
