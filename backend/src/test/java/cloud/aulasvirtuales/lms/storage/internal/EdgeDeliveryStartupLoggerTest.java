package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class EdgeDeliveryStartupLoggerTest {

    private List<ILoggingEvent> captured(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(EdgeDeliveryStartupLogger.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list;
    }

    @Test
    void logsActiveWithTheBaseUrl() {
        var events = captured(() -> new EdgeDeliveryStartupLogger(new EdgeDeliveryProperties("https://media.test", "clave-secreta", null)).onReady());
        assertThat(events).singleElement().satisfies(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.INFO);
            assertThat(e.getFormattedMessage()).contains("activa").contains("https://media.test").doesNotContain("clave-secreta");
        });
    }

    @Test
    void logsInactiveWhenOff() {
        var events = captured(() -> new EdgeDeliveryStartupLogger(new EdgeDeliveryProperties("", "", null)).onReady());
        assertThat(events).singleElement().satisfies(e -> assertThat(e.getFormattedMessage()).contains("inactiva"));
    }
}
