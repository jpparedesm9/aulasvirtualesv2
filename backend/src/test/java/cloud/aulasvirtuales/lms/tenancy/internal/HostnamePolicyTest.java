package cloud.aulasvirtuales.lms.tenancy.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HostnamePolicyTest {

    private final HostnamePolicy policy = new HostnamePolicy();

    @ParameterizedTest
    @ValueSource(strings = {"campus.colegio.edu", "a-b.c1.example.org", "x.io", "xn--bcher-kva.example"})
    void acceptsValidHostnames(String host) {
        assertThat(policy.isValid(host)).as(host).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"evil.com/path", "a..b", "10.0.0.1", "under_score.com", "localhost", "-a.com", "a-.com",
            "with space.com", "a.b:8080", ""})
    void rejectsInvalidHostnames(String host) {
        assertThat(policy.isValid(host)).as(host).isFalse();
    }

    @ParameterizedTest
    @ValueSource(ints = {64, 300})
    void rejectsOverlongLabelsAndNames(int n) {
        assertThat(policy.isValid("a".repeat(n) + ".com")).isFalse();
    }
}
