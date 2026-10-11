package cloud.aulasvirtuales.lms.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;

class MailConfigProviderTest {

    @Test
    void readsTheFiveStoredValues() {
        PlatformSettings settings = mock(PlatformSettings.class);
        when(settings.snapshot()).thenReturn(new PlatformSettings.Snapshot(1, Map.of(
                SettingKeys.MAIL_PROVIDER, "brevo",
                SettingKeys.MAIL_FROM_ADDRESS, "no-reply@aulasvirtuales.cloud",
                SettingKeys.MAIL_FROM_NAME, "Aulas Virtuales",
                SettingKeys.MAIL_REPLY_TO, "ayuda@aulasvirtuales.cloud",
                SettingKeys.MAIL_BREVO_API_KEY, "xkeysib-clave-secreta-1234567890")));

        MailConfig c = new MailConfigProvider(settings).current();

        assertThat(c.provider()).isEqualTo("brevo");
        assertThat(c.fromAddress()).isEqualTo("no-reply@aulasvirtuales.cloud");
        assertThat(c.fromName()).isEqualTo("Aulas Virtuales");
        assertThat(c.replyTo()).isEqualTo("ayuda@aulasvirtuales.cloud");
        assertThat(c.brevoApiKey()).isEqualTo("xkeysib-clave-secreta-1234567890");
        assertThat(c.isConfigured()).isTrue();
    }

    @Test
    void databaseFailuresFallBackToLogAndLeaveOnlyTheExceptionClassInTheLog() {
        PlatformSettings settings = mock(PlatformSettings.class);
        when(settings.snapshot()).thenThrow(new DataAccessResourceFailureException("jdbc:postgresql://secreto/clave-super-secreta"));
        Logger logger = (Logger) LoggerFactory.getLogger(MailConfigProvider.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThat(new MailConfigProvider(settings).current().effectiveProvider()).isEqualTo("log");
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
    void freshReadsTheUncachedValuesAndNeverTheCachedSnapshot() {
        PlatformSettings settings = mock(PlatformSettings.class);
        when(settings.snapshot()).thenReturn(new PlatformSettings.Snapshot(1, Map.of(SettingKeys.MAIL_PROVIDER, "log")));
        when(settings.fresh()).thenReturn(new PlatformSettings.Snapshot(2, Map.of(
                SettingKeys.MAIL_PROVIDER, "brevo", SettingKeys.MAIL_FROM_ADDRESS, "no-reply@aulasvirtuales.cloud",
                SettingKeys.MAIL_BREVO_API_KEY, "xkeysib-clave-secreta-1234567890")));

        MailConfig c = new MailConfigProvider(settings).fresh();

        assertThat(c.provider()).isEqualTo("brevo");
        assertThat(c.fromAddress()).isEqualTo("no-reply@aulasvirtuales.cloud");
        assertThat(c.isConfigured()).isTrue();
    }

    @Test
    void freshAlsoFallsBackToLogOnDatabaseFailures() {
        PlatformSettings settings = mock(PlatformSettings.class);
        when(settings.fresh()).thenThrow(new DataAccessResourceFailureException("jdbc:postgresql://secreto/clave"));

        assertThat(new MailConfigProvider(settings).fresh().effectiveProvider()).isEqualTo("log");
    }
}
