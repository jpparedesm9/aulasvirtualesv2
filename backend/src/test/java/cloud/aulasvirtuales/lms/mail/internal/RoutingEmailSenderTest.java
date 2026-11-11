package cloud.aulasvirtuales.lms.mail.internal;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.LoggerFactory;

@Timeout(30)
class RoutingEmailSenderTest {

    private static final EmailMessage MAIL = new EmailMessage("ana@example.test", "Asunto", "CUERPO");
    private static final MailConfig LOG_ONLY = new MailConfig(null, null, null, null, null, null, null);
    private static final MailConfig BREVO = new MailConfig("brevo", "no-reply@aulas.test", null, null, "xkeysib-ORIGINAL", null, null);

    private final Logger logger = (Logger) LoggerFactory.getLogger(RoutingEmailSender.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final AtomicReference<MailConfig> current = new AtomicReference<>(LOG_ONLY);
    private final RecordingProvider log = new RecordingProvider(MailConfig.LOG);
    private final RecordingProvider brevo = new RecordingProvider(MailConfig.BREVO);
    private MailDispatcher dispatcher;
    private RoutingEmailSender sender;

    @BeforeEach
    void setUp() {
        appender.start();
        logger.addAppender(appender);
        MailConfigProvider config = mock(MailConfigProvider.class);
        when(config.current()).thenAnswer(i -> current.get());
        dispatcher = new MailDispatcher(new MailProperties(false,
                new MailProperties.Brevo("https://api.brevo.com/v3", Duration.ofSeconds(5), Duration.ofSeconds(10)),
                new MailProperties.Cloudflare("https://api.cloudflare.com/client/v4", Duration.ofSeconds(5), Duration.ofSeconds(15)),
                new MailProperties.Send(1, 10, Duration.ofSeconds(10), 1, Duration.ZERO, Duration.ZERO)));
        sender = new RoutingEmailSender(config, List.of(log, brevo), dispatcher);
    }

    @AfterEach
    void tearDown() {
        dispatcher.close();
        logger.detachAppender(appender);
    }

    /** Proveedor falso: anota (configuración, mensaje) de cada envío y, si se le pide, se queda esperando una señal. */
    private static final class RecordingProvider implements EmailProvider {
        final String id;
        final Queue<MailConfig> configs = new ConcurrentLinkedQueue<>();
        final Queue<EmailMessage> messages = new ConcurrentLinkedQueue<>();
        volatile CountDownLatch gate = new CountDownLatch(0);

        RecordingProvider(String id) { this.id = id; }

        @Override public String id() { return id; }

        @Override
        public void send(MailConfig config, EmailMessage message) {
            try {
                gate.await();
            } catch (InterruptedException e) {
                throw new MailException(0, "interrumpido");
            }
            configs.add(config);
            messages.add(message);
        }

        @Override public String verify(MailConfig config) { return "ok"; }
    }

    private List<ILoggingEvent> events() { return List.copyOf(appender.list); }

    @Test
    void withoutSettingsTheMailGoesToTheLogProvider() {
        sender.send(MAIL);
        dispatcher.close();

        assertThat(log.messages).containsExactly(MAIL);
        assertThat(brevo.messages).isEmpty();
    }

    @Test
    void routesToBrevoWhenCompleteAndBackToLogWhenSettingsChange() {
        current.set(BREVO);
        sender.send(MAIL);
        current.set(LOG_ONLY);
        sender.send(MAIL);
        dispatcher.close();

        assertThat(brevo.messages).containsExactly(MAIL);
        assertThat(brevo.configs).containsExactly(BREVO);
        assertThat(log.messages).containsExactly(MAIL);
    }

    @Test
    void anIncompleteProviderFailsImmediatelyNamingWhatIsMissingAndNeverFallsBackToLog() {
        current.set(new MailConfig("brevo", "", null, null, "", null, null));

        assertThatThrownBy(() -> sender.send(MAIL)).isInstanceOf(MailException.class)
                .hasMessageContaining("mail.from_address").hasMessageContaining("mail.brevo.api_key");
        dispatcher.close();

        assertThat(log.messages).isEmpty();
        assertThat(brevo.messages).isEmpty();
    }

    @Test
    void anUnknownProviderFailsImmediatelyNamingIt() {
        current.set(new MailConfig("ses", "no-reply@aulas.test", null, null, null, null, null));

        assertThatThrownBy(() -> sender.send(MAIL)).isInstanceOf(MailException.class).hasMessageContaining("ses");
        dispatcher.close();

        assertThat(log.messages).isEmpty();
    }

    @Test
    void aBlankRecipientFailsImmediately() {
        assertThatThrownBy(() -> sender.send(new EmailMessage(" ", "Asunto", "CUERPO"))).isInstanceOf(MailException.class);
        assertThatThrownBy(() -> sender.send(new EmailMessage(null, "Asunto", "CUERPO"))).isInstanceOf(MailException.class);
        dispatcher.close();

        assertThat(log.messages).isEmpty();
    }

    @Test
    void sendReturnsBeforeTheProviderFinishesAndKeepsTheSettingsReadWhenQueued() {
        current.set(BREVO);
        brevo.gate = new CountDownLatch(1);

        assertThatCode(() -> sender.send(MAIL)).doesNotThrowAnyException();
        assertThat(brevo.messages).isEmpty(); // el proveedor sigue bloqueado: send no esperó

        current.set(new MailConfig("brevo", "no-reply@aulas.test", null, null, "", null, null)); // se borra la clave con el correo en cola
        brevo.gate.countDown();
        dispatcher.close();

        assertThat(brevo.configs).singleElement().satisfies(c -> assertThat(c.brevoApiKey()).isEqualTo("xkeysib-ORIGINAL"));
        assertThat(events()).filteredOn(e -> e.getLevel() == Level.WARN).isEmpty();
    }

    @Test
    void bulkMailIsRoutedWithTheSameChecksAsTransactionalMail() {
        UUID tenant = UUID.randomUUID();
        current.set(BREVO);
        sender.sendBulk(tenant, MAIL);
        assertThatThrownBy(() -> sender.sendBulk(tenant, new EmailMessage(" ", "Asunto", "CUERPO"))).isInstanceOf(MailException.class);
        assertThatThrownBy(() -> sender.sendBulk(null, MAIL)).isInstanceOf(NullPointerException.class);
        current.set(new MailConfig("brevo", "", null, null, "", null, null));
        assertThatThrownBy(() -> sender.sendBulk(tenant, MAIL)).isInstanceOf(MailException.class).hasMessageContaining("mail.brevo.api_key");
        current.set(new MailConfig("ses", "no-reply@aulas.test", null, null, null, null, null));
        assertThatThrownBy(() -> sender.sendBulk(tenant, MAIL)).isInstanceOf(MailException.class).hasMessageContaining("ses");
        dispatcher.close();

        assertThat(brevo.messages).containsExactly(MAIL);
        assertThat(brevo.configs).containsExactly(BREVO);
        assertThat(log.messages).isEmpty();
    }

    @Test
    void aBulkMailTheLaneDoesNotAdmitIsReportedToTheCaller() {
        UUID tenant = UUID.randomUUID();
        EmailMessage notice = new EmailMessage("luis@example.test", "Aviso", "CUERPO");
        current.set(BREVO);
        brevo.gate = new CountDownLatch(1);
        sender.send(MAIL); // el trabajador único queda retenido: los avisos esperan en el carril masivo (capacidad 10)
        for (int i = 0; i < 10; i++) sender.sendBulk(tenant, notice);

        // carril lleno: el correo no se admite y quien lo envía lo sabe (el transaccional sigue sin lanzar nunca)
        assertThatThrownBy(() -> sender.sendBulk(tenant, new EmailMessage("eva@example.test", "Aviso", "CUERPO")))
                .isInstanceOf(cloud.aulasvirtuales.lms.shared.mail.MailRejectedException.class);
        assertThatCode(() -> sender.send(MAIL)).doesNotThrowAnyException();
        brevo.gate.countDown();
        dispatcher.close();

        assertThat(brevo.messages).filteredOn(m -> m.to().equals("eva@example.test")).isEmpty();
        assertThat(brevo.messages).filteredOn(notice::equals).hasSize(10);
    }

    @Test
    void aFloodOfBulkMailDoesNotDropTransactionalMail() {
        EmailMessage notice = new EmailMessage("luis@example.test", "Aviso", "CUERPO");
        current.set(BREVO);
        brevo.gate = new CountDownLatch(1);
        sender.send(MAIL); // en vuelo o el primero de la cola: el trabajador único queda retenido

        int rejected = 0;
        for (int i = 0; i < 100; i++) {
            try {
                sender.sendBulk(UUID.randomUUID(), notice);
            } catch (cloud.aulasvirtuales.lms.shared.mail.MailRejectedException e) {
                rejected++;   // el carril masivo se llena: se avisa al llamador, el transaccional no se toca
            }
        }
        assertThat(rejected).isBetween(89, 90);
        for (int i = 0; i < 10; i++) sender.send(MAIL);
        brevo.gate.countDown();
        dispatcher.close();

        List<EmailMessage> delivered = List.copyOf(brevo.messages);
        assertThat(delivered).filteredOn(MAIL::equals).hasSize(11);
        assertThat(delivered.subList(0, 11)).containsOnly(MAIL); // y salen antes que los avisos ya encolados
        assertThat(delivered).filteredOn(notice::equals).hasSizeBetween(10, 11);
    }

    @Test
    void startupWarnsThatMailIsLogOnly() throws Exception {
        sender.run(null);

        assertThat(events()).singleElement().satisfies(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.WARN);
            assertThat(e.getFormattedMessage()).contains("No hay proveedor de correo real configurado");
        });
    }

    @Test
    void startupWarnsWhenTheChosenProviderIsIncomplete() throws Exception {
        current.set(new MailConfig("brevo", "", null, null, "", null, null));

        sender.run(null);

        assertThat(events()).singleElement().satisfies(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.WARN);
            assertThat(e.getFormattedMessage()).contains("mail.from_address").contains("mail.brevo.api_key");
        });
    }

    @Test
    void startupReportsTheProviderAndSenderInUse() throws Exception {
        current.set(BREVO);

        sender.run(null);

        assertThat(events()).singleElement().satisfies(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.INFO);
            assertThat(e.getFormattedMessage()).contains("enviando por brevo desde no-reply@aulas.test").doesNotContain("ORIGINAL");
        });
    }
}
