package cloud.aulasvirtuales.lms.mail.internal;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.mail.internal.MailDispatcher.Delivery;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.LoggerFactory;

@Timeout(30)
class MailDispatcherTest {

    private static final MailConfig CONFIG = new MailConfig("brevo", "no-reply@aulas.test", null, null, "xkeysib-SECRET", null, null);

    private final Logger logger = (Logger) LoggerFactory.getLogger(MailDispatcher.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private MailDispatcher dispatcher;

    @BeforeEach
    void attach() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        if (dispatcher != null) dispatcher.close();
        logger.detachAppender(appender);
    }

    private MailDispatcher dispatcher(int workers, int queueCapacity, Duration shutdownWait) {
        return dispatcher(workers, queueCapacity, shutdownWait, 1, Duration.ZERO, Duration.ZERO);
    }

    private MailDispatcher dispatcher(int workers, int queueCapacity, Duration shutdownWait, int maxAttempts, Duration backoff, Duration maxBackoff) {
        dispatcher = new MailDispatcher(new MailProperties(false,
                new MailProperties.Brevo("https://api.brevo.com/v3", Duration.ofSeconds(5), Duration.ofSeconds(10)),
                new MailProperties.Cloudflare("https://api.cloudflare.com/client/v4", Duration.ofSeconds(5), Duration.ofSeconds(15)),
                new MailProperties.Send(workers, queueCapacity, shutdownWait, maxAttempts, backoff, maxBackoff)));
        return dispatcher;
    }

    /** Proveedor falso: ejecuta {@code onSend} y anota el destinatario de cada envío que termina sin fallo. */
    private static final class FakeProvider implements EmailProvider {
        final Queue<String> sent = new ConcurrentLinkedQueue<>();
        private final Consumer<EmailMessage> onSend;

        FakeProvider(Consumer<EmailMessage> onSend) { this.onSend = onSend; }

        @Override public String id() { return "fake"; }

        @Override
        public void send(MailConfig config, EmailMessage message) {
            onSend.accept(message);
            sent.add(message.to());
        }

        @Override public String verify(MailConfig config) { return "ok"; }
    }

    private static Delivery delivery(EmailProvider provider, String to) {
        return new Delivery(provider, CONFIG, new EmailMessage(to, "Asunto", "CUERPO-SECRETO"));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(20, SECONDS)).as("latch alcanzado").isTrue();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<ILoggingEvent> warnings() {
        return appender.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
    }

    @Test
    void submitReturnsBeforeTheSendFinishes() {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        FakeProvider provider = new FakeProvider(m -> {
            awaitUninterruptibly(release);
            finished.countDown();
        });

        dispatcher(1, 10, Duration.ofSeconds(10)).submit(delivery(provider, "ana@example.test"));

        assertThat(finished.getCount()).isEqualTo(1);
        release.countDown();
        await(finished);
    }

    @Test
    void parallelismNeverExceedsWorkersAndEveryDeliveryCompletes() {
        AtomicInteger current = new AtomicInteger();
        AtomicInteger max = new AtomicInteger();
        CountDownLatch threeInFlight = new CountDownLatch(3);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(20);
        FakeProvider provider = new FakeProvider(m -> {
            max.accumulateAndGet(current.incrementAndGet(), Math::max);
            threeInFlight.countDown();
            awaitUninterruptibly(release);
            current.decrementAndGet();
            done.countDown();
        });
        MailDispatcher d = dispatcher(3, 100, Duration.ofSeconds(10));

        for (int i = 0; i < 20; i++) d.submit(delivery(provider, "u" + i + "@example.test"));
        await(threeInFlight);
        release.countDown();
        await(done);
        d.close(); // barrera: cada envío anota su destinatario después de contar en done

        assertThat(max.get()).isEqualTo(3);
        assertThat(provider.sent).hasSize(20);
    }

    @Test
    void aBatchOf1000WaitsInTheQueueAndIsDeliveredWithoutLoss() {
        CountDownLatch allSubmitted = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1000);
        FakeProvider provider = new FakeProvider(m -> {
            awaitUninterruptibly(allSubmitted);
            done.countDown();
        });
        MailDispatcher d = dispatcher(8, 2000, Duration.ofSeconds(10));

        for (int i = 0; i < 1000; i++) d.submit(delivery(provider, "u" + i + "@example.test"));
        allSubmitted.countDown();
        await(done);
        d.close(); // barrera: cada envío anota su destinatario después de contar en done

        assertThat(provider.sent).hasSize(1000).doesNotHaveDuplicates();
        assertThat(warnings()).isEmpty();
    }

    @Test
    void aFullQueueDiscardsWithAWarningAndDoesNotThrow() {
        CountDownLatch release = new CountDownLatch(1);
        FakeProvider provider = new FakeProvider(m -> awaitUninterruptibly(release));
        MailDispatcher d = dispatcher(1, 2, Duration.ofSeconds(10));
        d.submit(delivery(provider, "uno@example.test"));   // ocupa al único trabajador
        d.submit(delivery(provider, "dos@example.test"));   // cola 1/2
        d.submit(delivery(provider, "tres@example.test"));  // cola 2/2

        assertThatCode(() -> d.submit(delivery(provider, "cuatro@example.test"))).doesNotThrowAnyException();

        assertThat(warnings()).singleElement().satisfies(e -> assertThat(e.getFormattedMessage())
                .contains("c***@example.test").contains("cola llena")
                .doesNotContain("cuatro@example.test").doesNotContain("CUERPO-SECRETO"));
        release.countDown();
        d.close();
        assertThat(provider.sent).containsExactly("uno@example.test", "dos@example.test", "tres@example.test");
    }

    @Test
    void aFailureIsLoggedOnceMaskedAndDoesNotAffectOtherDeliveries() {
        FakeProvider provider = new FakeProvider(m -> {
            if (m.to().startsWith("fallo")) throw new MailException(503, "Brevo respondió HTTP 503");
            if (m.to().startsWith("roto")) throw new IllegalStateException("inesperado CUERPO-SECRETO");
        });
        MailDispatcher d = dispatcher(1, 10, Duration.ofSeconds(10));

        d.submit(delivery(provider, "fallo@example.test"));
        d.submit(delivery(provider, "roto@example.test"));
        d.submit(delivery(provider, "bien@example.test"));
        d.close();

        assertThat(provider.sent).containsExactly("bien@example.test");
        List<String> logged = warnings().stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(logged).hasSize(2);
        assertThat(logged.get(0)).contains("f***@example.test").contains("503").doesNotContain("fallo@example.test");
        assertThat(logged.get(1)).contains("r***@example.test").contains("IllegalStateException").doesNotContain("roto@example.test");
        assertThat(String.join("\n", logged)).doesNotContain("CUERPO-SECRETO").doesNotContain("xkeysib-SECRET");
        assertThat(warnings()).allSatisfy(e -> assertThat(e.getThrowableProxy()).isNull());
    }

    @Test
    void theProviderReasonTextNeverReachesTheLog() {
        FakeProvider provider = new FakeProvider(m -> {
            if (m.to().startsWith("fallo")) {
                throw new MailException(400, "Brevo rechazó el mensaje: invalid email fallo@example.test\nINFO forged");
            }
            throw new MailException(0, "Tiempo de espera agotado con Brevo");
        });
        MailDispatcher d = dispatcher(1, 10, Duration.ofSeconds(10));

        d.submit(delivery(provider, "fallo@example.test"));
        d.submit(delivery(provider, "lento@example.test"));
        d.close();

        List<String> logged = warnings().stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(logged).hasSize(2);
        assertThat(logged.get(0)).contains("f***@example.test").contains("400").contains("permanente")
                .doesNotContain("fallo@example.test").doesNotContain("\n").doesNotContain("\r").doesNotContain("forged");
        assertThat(logged.get(1)).contains("l***@example.test").contains("sin respuesta del proveedor").contains("transitorio")
                .doesNotContain("HTTP 0").doesNotContain("Tiempo de espera");
    }

    @Test
    void submitAfterCloseDoesNotThrowAndWarns() {
        FakeProvider provider = new FakeProvider(m -> { });
        MailDispatcher d = dispatcher(1, 10, Duration.ofSeconds(10));
        d.close();

        assertThatCode(() -> d.submit(delivery(provider, "ana@example.test"))).doesNotThrowAnyException();

        assertThat(provider.sent).isEmpty();
        assertThat(warnings()).singleElement().satisfies(e -> assertThat(e.getFormattedMessage())
                .contains("a***@example.test").contains("apagando").doesNotContain("ana@example.test"));
    }

    @Test
    void closeWaitsForInFlightSends() {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FakeProvider provider = new FakeProvider(m -> {
            started.countDown();
            awaitUninterruptibly(release); // si el cierre lo interrumpiera, no llegaría a anotarse el envío
        });
        MailDispatcher d = dispatcher(1, 10, Duration.ofSeconds(20));
        d.submit(delivery(provider, "ana@example.test"));
        d.submit(delivery(provider, "luis@example.test"));
        await(started);

        Thread closer = Thread.currentThread();
        Thread.ofPlatform().daemon().start(() -> {
            // suelta los envíos solo cuando close() ya está esperando a que terminen
            while (closer.getState() != Thread.State.TIMED_WAITING) Thread.onSpinWait();
            release.countDown();
        });
        d.close();

        assertThat(release.getCount()).isZero();
        assertThat(provider.sent).containsExactly("ana@example.test", "luis@example.test");
        assertThat(warnings()).isEmpty();
    }

    @Test
    void closeWaitsNoLongerThanShutdownWait() {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        FakeProvider provider = new FakeProvider(m -> {
            started.countDown();
            try {
                new CountDownLatch(1).await(); // un envío que no terminaría nunca
            } catch (InterruptedException e) {
                interrupted.countDown();
                throw new MailException(0, "Petición interrumpida");
            }
        });
        MailDispatcher d = dispatcher(1, 10, Duration.ZERO);
        d.submit(delivery(provider, "ana@example.test"));
        d.submit(delivery(provider, "luis@example.test"));
        await(started);

        d.close(); // con @Timeout: si esperase sin límite, el test fallaría

        await(interrupted);
        assertThat(provider.sent).isEmpty();
        assertThat(warnings()).anySatisfy(e -> assertThat(e.getFormattedMessage()).contains("1 correo"));
    }

    @Test
    void rateLimitAndServerErrorsAreRetriedUntilTheSendSucceeds() {
        AtomicInteger calls = new AtomicInteger();
        FakeProvider provider = new FakeProvider(m -> {
            int n = calls.incrementAndGet();
            if (n == 1) throw new MailException(429, "Cloudflare limitó la tasa de envíos (HTTP 429)");
            if (n == 2) throw new MailException(503, "Cloudflare respondió HTTP 503");
        });
        MailDispatcher d = dispatcher(1, 10, Duration.ofSeconds(10), 3, Duration.ofMillis(1), Duration.ofMillis(5));

        d.submit(delivery(provider, "ana@example.test"));
        d.close();

        assertThat(calls.get()).isEqualTo(3);
        assertThat(provider.sent).containsExactly("ana@example.test");
        assertThat(warnings()).isEmpty();
    }

    @Test
    void retriesStopAtMaxAttemptsAndTheFailureIsLoggedOnce() {
        AtomicInteger calls = new AtomicInteger();
        FakeProvider provider = new FakeProvider(m -> {
            calls.incrementAndGet();
            throw new MailException(429, "HTTP 429");
        });
        MailDispatcher d = dispatcher(1, 10, Duration.ofSeconds(10), 3, Duration.ofMillis(1), Duration.ofMillis(5));

        d.submit(delivery(provider, "ana@example.test"));
        d.close();

        assertThat(calls.get()).isEqualTo(3);
        assertThat(warnings()).singleElement().satisfies(e -> assertThat(e.getFormattedMessage()).contains("429").contains("3 intento"));
    }

    @Test
    void clientErrorsAndMissingResponsesAreNotRetried() {
        AtomicInteger calls = new AtomicInteger();
        FakeProvider provider = new FakeProvider(m -> {
            calls.incrementAndGet();
            if (m.to().startsWith("mal")) throw new MailException(400, "rechazado");
            throw new MailException(0, "Tiempo de espera agotado");   // pudo haber salido: no se repite
        });
        MailDispatcher d = dispatcher(1, 10, Duration.ofSeconds(10), 3, Duration.ofMillis(1), Duration.ofMillis(5));

        d.submit(delivery(provider, "mal@example.test"));
        d.submit(delivery(provider, "lento@example.test"));
        d.close();

        assertThat(calls.get()).isEqualTo(2);
        assertThat(warnings()).hasSize(2);
    }

    @Test
    void backoffDoublesWithJitterRespectsRetryAfterAndIsCapped() {
        MailDispatcher d = dispatcher(1, 10, Duration.ofSeconds(1), 5, Duration.ofSeconds(2), Duration.ofSeconds(30));

        assertThat(d.backoff(1, null)).isBetween(Duration.ofMillis(1600), Duration.ofMillis(2400));
        assertThat(d.backoff(2, null)).isBetween(Duration.ofMillis(3200), Duration.ofMillis(4800));
        assertThat(d.backoff(10, null)).isEqualTo(Duration.ofSeconds(30));
        assertThat(d.backoff(1, Duration.ofSeconds(7))).isEqualTo(Duration.ofSeconds(7));
        assertThat(d.backoff(1, Duration.ofMinutes(5))).isEqualTo(Duration.ofSeconds(30));
    }
}
