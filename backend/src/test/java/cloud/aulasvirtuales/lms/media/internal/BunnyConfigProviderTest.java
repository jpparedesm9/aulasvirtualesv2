package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;

class BunnyConfigProviderTest {

    @Test
    void databaseFailuresMeanNotConfiguredAndLeaveOnlyTheExceptionClassInTheLog() {
        PlatformSettings settings = mock(PlatformSettings.class);
        when(settings.snapshot()).thenThrow(new DataAccessResourceFailureException("jdbc:postgresql://secreto/clave-super-secreta"));
        Logger logger = (Logger) LoggerFactory.getLogger(BunnyConfigProvider.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            BunnyConfigProvider provider = new BunnyConfigProvider(settings);
            assertThat(provider.current().isConfigured()).isFalse();
            assertThatThrownBy(provider::require).isInstanceOf(cloud.aulasvirtuales.lms.shared.error.DomainException.class);
            assertThat(appender.list).isNotEmpty().allSatisfy(e -> {
                assertThat(e.getLevel()).isEqualTo(Level.WARN);
                assertThat(e.getFormattedMessage()).contains("DataAccessResourceFailureException").doesNotContain("secreto");
                assertThat(e.getThrowableProxy()).isNull();
            });
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void otherErrorsAreNotSwallowed() {
        PlatformSettings settings = mock(PlatformSettings.class);
        when(settings.snapshot()).thenThrow(new IllegalStateException("bug"));
        assertThatThrownBy(() -> new BunnyConfigProvider(settings).current()).isInstanceOf(IllegalStateException.class);
    }
}
