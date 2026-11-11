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
import java.util.UUID;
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

    // ---- dos carriles: transaccional y masivo por tenant

    private static final UUID TENANT_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID TENANT_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID TENANT_C = UUID.fromString("00000000-0000-0000-0000-00000000000c");

    /** Proveedor cuyo primer envío («bloqueo@») retiene al trabajador hasta soltar {@code release}; el resto pasa de largo. */
    private static FakeProvider blocking(CountDownLatch started, CountDownLatch release) {
        return new FakeProvider(m -> {
            if (!m.to().startsWith("bloqueo")) return;
            started.countDown();
            awaitUninterruptibly(release);
        });
    }

    private List<String> discarded() {
        return warnings().stream().map(ILoggingEvent::getFormattedMessage).filter(m -> m.contains("descartado")).toList();
    }

    @Test
    void aBulkFloodNeverCausesATransactionalMailToBeDropped() {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FakeProvider provider = blocking(started, release);
        MailDispatcher d = dispatcher(1, 4, Duration.ofSeconds(10));
        d.submit(delivery(provider, "bloqueo@example.test"));
        await(started);

        for (int i = 0; i < 50; i++) d.submitBulk(TENANT_A, delivery(provider, "aviso" + i + "@example.test"));
        assertThat(discarded()).hasSize(46).allSatisfy(m -> assertThat(m).contains("cola de avisos llena").contains(TENANT_A.toString())
                .contains("a***@example.test").doesNotContainPattern("aviso\\d").doesNotContain("CUERPO-SECRETO"));
        for (int i = 0; i < 4; i++) d.submit(delivery(provider, "reset" + i + "@example.test"));
        assertThat(discarded()).hasSize(46);

        d.submit(delivery(provider, "sobra@example.test")); // el carril transaccional tiene su propio tope
        assertThat(discarded()).hasSize(47).last().asString().contains("s***@example.test").contains("cola llena");
        release.countDown();
        d.close();
        assertThat(provider.sent).containsExactly("bloqueo@example.test",
                "reset0@example.test", "reset1@example.test", "reset2@example.test", "reset3@example.test",
                "aviso0@example.test", "aviso1@example.test", "aviso2@example.test", "aviso3@example.test");
    }

    @Test
    void transactionalMailIsServedBeforeBulkMailAlreadyQueued() {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FakeProvider provider = blocking(started, release);
        MailDispatcher d = dispatcher(1, 10, Duration.ofSeconds(10));
        d.submit(delivery(provider, "bloqueo@example.test"));
        await(started);

        d.submitBulk(TENANT_A, delivery(provider, "aviso1@example.test"));
        d.submitBulk(TENANT_B, delivery(provider, "aviso2@example.test"));
        d.submit(delivery(provider, "reset@example.test"));
        release.countDown();
        d.close();

        assertThat(provider.sent).containsExactly("bloqueo@example.test", "reset@example.test", "aviso1@example.test", "aviso2@example.test");
        assertThat(warnings()).isEmpty();
    }

    @Test
    void bulkMailIsServedRoundRobinAcrossTenantsAndFifoWithinEach() {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FakeProvider provider = blocking(started, release);
        MailDispatcher d = dispatcher(1, 100, Duration.ofSeconds(10));
        d.submit(delivery(provider, "bloqueo@example.test"));
        await(started);

        for (int i = 0; i < 4; i++) d.submitBulk(TENANT_A, delivery(provider, "a" + i + "@example.test"));
        for (int i = 0; i < 2; i++) d.submitBulk(TENANT_B, delivery(provider, "b" + i + "@example.test"));
        d.submitBulk(TENANT_C, delivery(provider, "c0@example.test"));
        release.countDown();
        d.close();

        assertThat(provider.sent).containsExactly("bloqueo@example.test", "a0@example.test", "b0@example.test", "c0@example.test",
                "a1@example.test", "b1@example.test", "a2@example.test", "a3@example.test");
    }

    @Test
    void aTenantAloneCanQueueAFullCapacityBurstWithoutLoss() {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FakeProvider provider = blocking(started, release);
        MailDispatcher d = dispatcher(1, 2000, Duration.ofSeconds(20));
        d.submit(delivery(provider, "bloqueo@example.test"));
        await(started);

        for (int i = 0; i < 2000; i++) d.submitBulk(TENANT_A, delivery(provider, "u" + i + "@example.test"));
        assertThat(warnings()).isEmpty();
        release.countDown();
        d.close();

        assertThat(provider.sent).hasSize(2001).doesNotHaveDuplicates();
        assertThat(warnings()).isEmpty();
    }

    @Test
    void aFullBulkLaneDropsTheIncomingMailAndKeepsWhatItAlreadyAccepted() {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FakeProvider provider = blocking(started, release);
        MailDispatcher d = dispatcher(1, 8, Duration.ofSeconds(10));
        d.submit(delivery(provider, "bloqueo@example.test"));
        await(started);
        for (int i = 0; i < 8; i++) assertThat(d.submitBulk(TENANT_A, delivery(provider, "a" + i + "@example.test"))).isTrue();

        // no lanza, pero dice al llamador que no lo admitió
        assertThat(d.submitBulk(TENANT_B, delivery(provider, "nuevo@example.test"))).isFalse();

        assertThat(discarded()).singleElement().asString().contains("n***@example.test").contains(TENANT_B.toString())
                .contains("cola de avisos llena").doesNotContain("nuevo@example.test");
        release.countDown();
        d.close();
        assertThat(provider.sent).hasSize(9).doesNotContain("nuevo@example.test")
                .contains("a0@example.test", "a7@example.test");
    }

    @Test
    void withOtherTenantsWaitingATenantOverItsShareLeavesTheLastStretchOfTheLaneToThem() {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FakeProvider provider = blocking(started, release);
        MailDispatcher d = dispatcher(1, 8, Duration.ofSeconds(10)); // cuota 2; por encima de ella solo hasta 6 en espera
        d.submit(delivery(provider, "bloqueo@example.test"));
        await(started);

        assertThat(d.submitBulk(TENANT_B, delivery(provider, "b0@example.test"))).isTrue();
        List<Boolean> admittedA = new java.util.ArrayList<>();
        for (int i = 0; i < 7; i++) admittedA.add(d.submitBulk(TENANT_A, delivery(provider, "a" + i + "@example.test"))); // entran a0..a4
        assertThat(admittedA).containsExactly(true, true, true, true, true, false, false);
        assertThat(discarded()).hasSize(2).allSatisfy(m -> assertThat(m).contains("cupo del tenant").contains(TENANT_A.toString()));
        assertThat(d.submitBulk(TENANT_B, delivery(provider, "b1@example.test"))).isTrue(); // bajo su cuota: entra (7 en espera)
        assertThat(d.submitBulk(TENANT_C, delivery(provider, "c0@example.test"))).isTrue(); // bajo su cuota: entra (8 en espera)
        assertThat(discarded()).hasSize(2);
        assertThat(d.submitBulk(TENANT_C, delivery(provider, "c1@example.test"))).isFalse(); // carril lleno
        assertThat(discarded()).hasSize(3).last().asString().contains("cola de avisos llena");

        release.countDown();
        d.close();
        assertThat(provider.sent).containsExactly("bloqueo@example.test", "b0@example.test", "a0@example.test", "c0@example.test",
                "b1@example.test", "a1@example.test", "a2@example.test", "a3@example.test", "a4@example.test");
    }

    @Test
    void underConcurrencyEveryMailIsDeliveredOrDiscardedExactlyOnce() throws InterruptedException {
        FakeProvider provider = new FakeProvider(m -> Thread.yield());
        MailDispatcher d = dispatcher(4, 50, Duration.ofSeconds(20));
        UUID[] tenants = {TENANT_A, TENANT_B, TENANT_C};
        int threads = 8;
        int each = 500;
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> submitters = new java.util.ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int n = t;
            submitters.add(Thread.ofPlatform().start(() -> {
                awaitUninterruptibly(go);
                for (int i = 0; i < each; i++) {
                    Delivery mail = delivery(provider, "t" + n + "-" + i + "@example.test");
                    if (n % 4 == 0) d.submit(mail);
                    else d.submitBulk(tenants[n % 3], mail);
                }
            }));
        }
        go.countDown();
        for (Thread t : submitters) t.join();
        d.close();

        assertThat(provider.sent).doesNotHaveDuplicates();
        assertThat(warnings()).allSatisfy(e -> assertThat(e.getFormattedMessage()).contains("descartado"));
        assertThat(provider.sent.size() + discarded().size()).isEqualTo(threads * each);
        assertThat(provider.sent).isNotEmpty();
    }

    @Test
    void bulkMailAfterCloseIsDiscardedWithAWarning() {
        FakeProvider provider = new FakeProvider(m -> { });
        MailDispatcher d = dispatcher(1, 10, Duration.ofSeconds(10));
        d.close();

        assertThat(d.submitBulk(TENANT_A, delivery(provider, "ana@example.test"))).isFalse();

        assertThat(provider.sent).isEmpty();
        assertThat(discarded()).singleElement().asString().contains("a***@example.test").contains("apagando");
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
