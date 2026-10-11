package cloud.aulasvirtuales.lms.platform.internal;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class LoggingEmailSenderTest {

    private static final EmailMessage MAIL =
            new EmailMessage("ana@example.test", "Restablecer contraseña", "https://x.test/reset?token=SECRET-TOKEN");

    private final Logger logger = (Logger) LoggerFactory.getLogger(LoggingEmailSender.class);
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

    private List<String> logged() {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void bodyIsNotLoggedWhenLogBodyIsFalse() {
        new LoggingEmailSender(false).send(MAIL);

        assertThat(logged()).singleElement().satisfies(m -> {
            assertThat(m).contains("ana@example.test").contains("Restablecer contraseña");
            assertThat(m).doesNotContain("SECRET-TOKEN").doesNotContain("https://x.test");
        });
        // el argumento del cuerpo tampoco viaja al logger
        assertThat(appender.list.get(0).getArgumentArray()).doesNotContain(MAIL.body());
    }

    @Test
    void bodyIsLoggedWhenLogBodyIsTrue() {
        new LoggingEmailSender(true).send(MAIL);

        assertThat(logged()).singleElement().satisfies(m -> assertThat(m).contains("SECRET-TOKEN"));
    }

    @Test
    void startupWarnsThatMailIsLogOnly() throws Exception {
        new LoggingEmailSender(false).run(null);

        assertThat(appender.list).singleElement().satisfies(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.WARN);
            assertThat(e.getFormattedMessage()).contains("No hay proveedor de correo real configurado");
        });
    }
}
