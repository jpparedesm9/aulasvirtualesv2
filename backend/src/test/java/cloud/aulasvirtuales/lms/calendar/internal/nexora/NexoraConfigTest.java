package cloud.aulasvirtuales.lms.calendar.internal.nexora;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Nexora settings value object and its properties: masking, "configured" rules and the https-or-local check. */
class NexoraConfigTest {

    private static final String KEY = "nx_key_AAAAAAAAAAAA";
    private static final String SECRET = "whsec-BBBBBBBBBBBB";

    @Test
    void toStringMasksSecrets() {
        NexoraConfig c = new NexoraConfig(KEY, "https://nexora.example.com", SECRET);

        assertThat(c.toString()).doesNotContain(KEY).doesNotContain(SECRET).contains("https://nexora.example.com").contains("****");
        assertThat(new NexoraConfig("", "https://nexora.example.com", "").toString()).contains("apiKey=-").contains("webhookSecret=-");
    }

    @Test
    void unconfiguredWithoutKey() {
        assertThat(new NexoraConfig("", "https://nexora.example.com", SECRET).isConfigured()).isFalse();
        assertThat(new NexoraConfig("   ", "https://nexora.example.com", SECRET).isConfigured()).isFalse();
        assertThat(new NexoraConfig(null, "https://nexora.example.com", null).isConfigured()).isFalse();
        assertThat(new NexoraConfig(KEY, "", SECRET).isConfigured()).isFalse();
        // the webhook secret is collected later by "connect": the key and the base URL are enough to create meetings
        assertThat(new NexoraConfig(KEY, "https://nexora.example.com", null).isConfigured()).isTrue();
    }

    @Test
    void connectedNeedsKeyBaseUrlAndWebhookSecret() {
        assertThat(new NexoraConfig(KEY, "https://nexora.example.com", SECRET).isConnected()).isTrue();
        // the key alone: meetings could be created, but no webhook would ever arrive (nothing goes live, nothing is metered)
        assertThat(new NexoraConfig(KEY, "https://nexora.example.com", null).isConnected()).isFalse();
        assertThat(new NexoraConfig(KEY, "https://nexora.example.com", "  ").isConnected()).isFalse();
        assertThat(new NexoraConfig("", "https://nexora.example.com", SECRET).isConnected()).isFalse();
        assertThat(new NexoraConfig(KEY, "http://nexora.example.com", SECRET).isConnected()).isFalse();
    }

    @Test
    void insecureBaseUrlRejectedExceptLocalhost() {
        assertThat(new NexoraConfig(KEY, "http://nexora.example.com", "").isConfigured()).isFalse();
        assertThat(new NexoraConfig(KEY, "ftp://nexora.example.com", "").isConfigured()).isFalse();
        assertThat(new NexoraConfig(KEY, "not a url", "").isConfigured()).isFalse();
        assertThat(new NexoraConfig(KEY, "https://user:pass@nexora.example.com", "").isConfigured()).isFalse();
        assertThat(new NexoraConfig(KEY, "https://nexora.example.com", "").isConfigured()).isTrue();
        assertThat(new NexoraConfig(KEY, "http://localhost:8794", "").isConfigured()).isTrue();
        assertThat(new NexoraConfig(KEY, "http://127.0.0.1:8794", "").isConfigured()).isTrue();
        assertThat(new NexoraConfig(KEY, "http://localhost.evil.com", "").isConfigured()).isFalse();
    }

    @Test
    void propertiesRejectInsecureDefaultBaseUrlExceptLocalhost() {
        Duration five = Duration.ofSeconds(5);
        assertThat(new NexoraProperties("", five, five, "").defaultBaseUrl()).isEmpty();
        assertThat(new NexoraProperties("https://nexora.example.com", five, five, "").defaultBaseUrl()).isEqualTo("https://nexora.example.com");
        assertThat(new NexoraProperties("http://127.0.0.1:8794", five, five, "").defaultBaseUrl()).isEqualTo("http://127.0.0.1:8794");
        assertThatThrownBy(() -> new NexoraProperties("http://nexora.example.com", five, five, "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NexoraProperties("", Duration.ZERO, five, "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NexoraProperties("", five, Duration.ofSeconds(-1), "")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void propertiesAcceptOnlyNexoraMediaProfilesOrNone() {
        Duration five = Duration.ofSeconds(5);
        for (String name : new String[] {"legacy", "eco", "standard", "premium", "classroom"}) {
            assertThat(new NexoraProperties("", five, five, name).mediaProfile()).isEqualTo(name);
        }
        // blank means "send no profile": Nexora applies its own default
        assertThat(new NexoraProperties("", five, five, "").mediaProfile()).isEmpty();
        assertThat(new NexoraProperties("", five, five, "  classroom ").mediaProfile()).isEqualTo("classroom");
        assertThat(new NexoraProperties("", five, five, null).mediaProfile()).isEmpty();
        assertThatThrownBy(() -> new NexoraProperties("", five, five, "Classroom")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NexoraProperties("", five, five, "hd")).isInstanceOf(IllegalArgumentException.class);
    }
}
