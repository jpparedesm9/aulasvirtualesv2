package cloud.aulasvirtuales.lms.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class LogEmailProviderTest {

    private static final EmailMessage MAIL =
            new EmailMessage("ana@example.test", "Restablecer contraseña", "https://x.test/reset?token=SECRET-TOKEN");
    private static final MailConfig EMPTY = new MailConfig(null, null, null, null, null, null, null);

    private final Logger logger = (Logger) LoggerFactory.getLogger(LogEmailProvider.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @BeforeEach
    void attach() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
    }

    private static LogEmailProvider provider(boolean logBody) {
        return new LogEmailProvider(new MailProperties(logBody,
                new MailProperties.Brevo("https://api.brevo.com/v3", Duration.ofSeconds(5), Duration.ofSeconds(10)),
                new MailProperties.Cloudflare("https://api.cloudflare.com/client/v4", Duration.ofSeconds(5), Duration.ofSeconds(15)),
                new MailProperties.Send(8, 2000, Duration.ofSeconds(10), 1, Duration.ZERO, Duration.ZERO)));
    }

    private List<String> logged() {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void idIsLog() {
        assertThat(provider(true).id()).isEqualTo("log");
    }

    @Test
    void bodyIsNotLoggedWhenLogBodyIsFalse() {
        provider(false).send(EMPTY, MAIL);

        assertThat(logged()).singleElement().satisfies(m -> {
            assertThat(m).contains("ana@example.test").contains("Restablecer contraseña");
            assertThat(m).doesNotContain("SECRET-TOKEN").doesNotContain("https://x.test");
        });
        // el argumento del cuerpo tampoco viaja al logger
        assertThat(appender.list.get(0).getArgumentArray()).doesNotContain(MAIL.body());
    }

    @Test
    void bodyIsLoggedWhenLogBodyIsTrue() {
        provider(true).send(EMPTY, MAIL);

        assertThat(logged()).singleElement().satisfies(m -> assertThat(m).contains("SECRET-TOKEN"));
    }

    @Test
    void verifyNeedsNoConnection() {
        assertThat(provider(false).verify(EMPTY)).isNotBlank();
    }
}
