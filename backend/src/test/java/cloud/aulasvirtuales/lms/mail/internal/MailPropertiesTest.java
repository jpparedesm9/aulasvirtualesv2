package cloud.aulasvirtuales.lms.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class MailPropertiesTest {

    private static MailProperties.Brevo brevo(String url) {
        return new MailProperties.Brevo(url, Duration.ofSeconds(5), Duration.ofSeconds(10));
    }

    @Test
    void defaultsMatchTheDesign() {
        // @DefaultValue solo se aplica al enlazar, no con new: por eso se usa el Binder
        MailProperties p = new Binder(new MapConfigurationPropertySource(Map.of())).bindOrCreate("app.mail", MailProperties.class);

        assertThat(p.brevo().apiBaseUrl()).isEqualTo("https://api.brevo.com/v3");
        assertThat(p.brevo().connectTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(p.brevo().requestTimeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(p.send().workers()).isEqualTo(8);
        assertThat(p.send().queueCapacity()).isEqualTo(2000);
        assertThat(p.send().shutdownWait()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void localHttpServersAreAllowedForTestsAndDevelopment() {
        assertThat(brevo("http://127.0.0.1:1234/v3").apiBaseUrl()).isEqualTo("http://127.0.0.1:1234/v3");
        assertThat(brevo("http://localhost/v3").apiBaseUrl()).isEqualTo("http://localhost/v3");
    }

    @Test
    void plainHttpToARemoteHostIsRejectedBecauseTheKeyTravelsInEveryRequest() {
        assertThatThrownBy(() -> brevo("http://api.brevo.com/v3")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sendPoolMustHaveAtLeastOneWorkerAndOneSlot() {
        assertThatThrownBy(() -> new MailProperties.Send(0, 10, Duration.ofSeconds(1), 1, Duration.ZERO, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MailProperties.Send(1, 0, Duration.ofSeconds(1), 1, Duration.ZERO, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void brevoTimeoutsMustBePositiveWithAClearStartupMessage() {
        String url = "https://api.brevo.com/v3";
        assertThatThrownBy(() -> new MailProperties.Brevo(url, Duration.ZERO, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("app.mail.brevo.connect-timeout");
        assertThatThrownBy(() -> new MailProperties.Brevo(url, Duration.ofSeconds(1), Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("app.mail.brevo.request-timeout");
        assertThatThrownBy(() -> new MailProperties.Brevo(url, Duration.ofSeconds(1), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("app.mail.brevo.request-timeout");
    }

    @Test
    void shutdownWaitCannotBeNegativeButZeroIsAllowed() {
        assertThatThrownBy(() -> new MailProperties.Send(1, 1, Duration.ofSeconds(-1), 1, Duration.ZERO, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("app.mail.send.shutdown-wait");
        assertThat(new MailProperties.Send(1, 1, Duration.ZERO, 1, Duration.ZERO, Duration.ZERO).shutdownWait()).isEqualTo(Duration.ZERO);
    }
}
