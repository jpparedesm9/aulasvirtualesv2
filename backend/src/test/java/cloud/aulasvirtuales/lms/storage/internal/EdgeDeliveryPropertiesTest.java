package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class EdgeDeliveryPropertiesTest {

    @Test
    void disabledWhenEitherValueIsBlank() {
        assertThat(new EdgeDeliveryProperties("", "k", null).enabled()).isFalse();
        assertThat(new EdgeDeliveryProperties("https://m.test", "", null).enabled()).isFalse();
        assertThat(new EdgeDeliveryProperties(null, null, null).enabled()).isFalse();
        assertThat(new EdgeDeliveryProperties(null, null, null).ttl()).isEqualTo(Duration.ofHours(1));
        assertThat(new EdgeDeliveryProperties("https://m.test", "k", Duration.ofMinutes(5)).enabled()).isTrue();
    }

    @Test
    void rejectsNonHttpsOrPathOrUserinfo() {
        for (String bad : List.of("http://media.test", "https://media.test/v", "https://u:p@media.test", "media.test", "https://media.test?x=1")) {
            assertThatThrownBy(() -> new EdgeDeliveryProperties(bad, "k", null)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(new EdgeDeliveryProperties("http://localhost:8787", "k", null).enabled()).isTrue();
        assertThat(new EdgeDeliveryProperties("https://media.test", "k", null).toString()).doesNotContain("k\"").doesNotContain("signingKey=k");
    }
}
