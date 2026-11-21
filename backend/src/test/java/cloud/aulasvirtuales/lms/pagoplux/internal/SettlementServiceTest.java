package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.pagoplux.EcuadorId;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.PaidIntent;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.IntentView;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.AnnulOutcome;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Annulment;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Event;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Reason;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.RegisterOutcome;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Registration;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.Intent;
import cloud.aulasvirtuales.lms.pagoplux.internal.SettlementService.Settlement;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.FakePagoPlux;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.RecordingPurposeHandler;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Liquidación de PagoPlux (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.4 y §4.5): el reclamo del navegador y el aviso del
 * procesador llegan en cualquier orden y liquida el segundo, una sola vez; los desajustes van a revisión sin conceder nada; el casado sin
 * reclamo exige un único candidato; un {@code fulfill} caído deja el pedido {@code SETTLING} y el reintento lo completa. Los pedidos son
 * de la institución {@link #t} (caen con ella); los avisos son globales y se borran por el prefijo de su {@code id_transaccion}. Cada
 * prueba usa su propia identificación de pagador: los candidatos se buscan en una tabla global.
 */
class SettlementServiceTest extends BillingTestSupport {

    private static final String TX_PREFIX = "settlement-test-";
    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss");
    private static final ZoneId GUAYAQUIL = ZoneId.of("America/Guayaquil");

    @Autowired SettlementService settlement;
    @Autowired WebhookService webhook;
    @Autowired PaymentIntentStore intents;
    @Autowired PagoPluxEventStore events;
    @Autowired IdentificationHasher hasher;
    @Autowired RecordingPurposeHandler handler;
    @Autowired ObjectProvider<PaymentPurposeHandler> handlers;
    @Autowired PagoPluxProperties realProps;
    @Autowired JdbcTemplate jdbcTemplate;

    /** La identificación del pagador de esta prueba (diez dígitos al azar: el HMAC no exige una cédula válida). */
    private final String payerId = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L));

    @BeforeEach
    void setUpPagoPlux() {
        PagoPluxTestSettings.configure(settings, rootId);
        handler.reset();
        handler.arm("PLAN", 700);
    }

    /** Filas de cuarentena de la prueba (tabla global): se borran por id al terminar. */
    private final List<UUID> quarantined = new ArrayList<>();

    @AfterEach
    void tearDownPagoPlux() {
        handler.reset();
        PagoPluxTestSettings.clear(settings, rootId);
        superuser("DELETE FROM pagoplux_event WHERE transaction_id LIKE '" + TX_PREFIX + "%'");
        for (UUID id : quarantined) superuser("DELETE FROM pagoplux_rejected_notice WHERE id = '" + id + "'");
    }

    private static String tx() { return TX_PREFIX + UUID.randomUUID(); }

    private String payerHash() { return hasher.hash(EcuadorId.normalize(payerId)); }

    /** Un pedido de 7,00 de este pagador creado hace cinco minutos (antes de cualquier aviso de la prueba). */
    private Intent intent(String status) { return intent(status, 700, payerHash()); }

    private Intent intent(String status, int amountCents, String hash) {
        Instant created = Instant.now().minus(Duration.ofMinutes(5)).truncatedTo(ChronoUnit.MICROS);
        Intent i = new Intent(UUID.randomUUID(), t.tenantId(), t.adminUserId(), "PLAN", "BASIC:MONTHLY", amountCents, amountCents, 0, "Plan Básico", hash, status,
                null, null, created.plus(Duration.ofHours(2)), null, null, created, created, null);
        intents.insert(i);
        return i;
    }

    private Intent reload(Intent i) { return intents.byId(i.id()).orElseThrow(); }

    private static String fechaNow() { return LocalDateTime.now(GUAYAQUIL).format(FECHA); }

    /** Aviso por el webhook real (Basic Auth del portal de prueba): devuelve su código HTTP. */
    private int notice(String tx, String state, double amount, String clientId, String fecha) {
        byte[] body = FakePagoPlux.body(tx, state, amount, clientId, fecha).getBytes(StandardCharsets.UTF_8);
        return webhook.handle(Map.of("authorization", FakePagoPlux.basic(FakePagoPlux.CLIENT_ID, FakePagoPlux.CLIENT_SECRET)), body);
    }

    private int paidNotice(String tx) { return notice(tx, "PAGADO", 7.00, payerId, fechaNow()); }

    private Event event(String tx) { return events.byTransaction(tx, "PAGADO").orElseThrow(); }

    private List<PaidIntent> fulfilledFor(String tx) { return handler.fulfilled().stream().filter(p -> p.transactionId().equals(tx)).toList(); }

    private static ErrorCode code(Throwable e) { return ((DomainException) e).code(); }

    private SettlementService withIdentificationMatch(boolean required) {
        PagoPluxProperties props = new PagoPluxProperties("test-pepper", required, Duration.ofHours(2), Duration.ofMinutes(2), 10, 200, 5, Duration.ofMinutes(15), Duration.ofMinutes(30));
        return new SettlementService(intents, events, handlers, props);
    }

    /** Lo deja como lo vería el reintento: sin movimiento desde hace diez minutos. */
    private void age(Intent i) { superuser("UPDATE payment_intent SET updated_at = now() - interval '10 minutes' WHERE id = '" + i.id() + "'"); }

    @Test
    void claimThenWebhookSettlesOnce() {
        Intent i = intent("PENDING");
        String tx = tx();

        IntentView claimed = settlement.claim(t.tenantId(), i.id(), tx);

        assertThat(claimed.status()).isEqualTo("CLAIMED");
        assertThat(handler.fulfilled()).isEmpty();   // el navegador nunca concede acceso

        assertThat(paidNotice(tx)).isEqualTo(200);

        Intent paid = reload(i);
        assertThat(paid.status()).isEqualTo("PAID");
        assertThat(paid.paymentRef()).isNotNull();
        assertThat(paid.paidAt()).isNotNull();
        List<PaidIntent> done = fulfilledFor(tx);
        assertThat(done).hasSize(1);
        PaidIntent p = done.get(0);
        assertThat(p.intentId()).isEqualTo(i.id());
        assertThat(p.tenantId()).isEqualTo(t.tenantId());
        assertThat(p.payerUserId()).isEqualTo(t.adminUserId());
        assertThat(p.purpose()).isEqualTo("PLAN");
        assertThat(p.ref()).isEqualTo("BASIC:MONTHLY");
        assertThat(p.amountCents()).isEqualTo(700);
        assertThat(p.voucher()).isEqualTo("088021-200826-000019");
        Event e = event(tx);
        assertThat(e.intentId()).isEqualTo(i.id());
        assertThat(e.processedAt()).isNotNull();

        // el aviso repetido y el reclamo repetido no vuelven a liquidar
        assertThat(paidNotice(tx)).isEqualTo(200);
        assertThat(settlement.claim(t.tenantId(), i.id(), tx).status()).isEqualTo("PAID");
        assertThat(fulfilledFor(tx)).hasSize(1);
    }

    @Test
    void webhookThenClaimSettlesOnce() {
        // dos pedidos iguales del mismo pagador: el aviso no se puede casar solo y espera al reclamo
        Intent i = intent("PENDING");
        Intent twin = intent("PENDING");
        String tx = tx();

        assertThat(paidNotice(tx)).isEqualTo(200);

        assertThat(reload(i).status()).isEqualTo("PENDING");
        assertThat(event(tx).intentId()).isNull();
        assertThat(handler.fulfilled()).isEmpty();

        IntentView view = settlement.claim(t.tenantId(), i.id(), tx);

        assertThat(view.status()).isEqualTo("PAID");
        assertThat(reload(i).paymentRef()).isNotNull();
        assertThat(reload(twin).status()).isEqualTo("PENDING");
        assertThat(event(tx).intentId()).isEqualTo(i.id());
        assertThat(event(tx).processedAt()).isNotNull();
        assertThat(fulfilledFor(tx)).hasSize(1);

        assertThat(settlement.claim(t.tenantId(), i.id(), tx).status()).isEqualTo("PAID");
        assertThat(paidNotice(tx)).isEqualTo(200);
        assertThat(fulfilledFor(tx)).hasSize(1);
    }

    @Test
    void amountMismatchGoesToReviewWithoutFulfilling() {
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);

        assertThat(notice(tx, "PAGADO", 6.99, payerId, fechaNow())).isEqualTo(200);

        Intent review = reload(i);
        assertThat(review.status()).isEqualTo("REVIEW");
        assertThat(review.note()).containsIgnoringCase("monto");
        assertThat(review.paymentRef()).isNull();
        assertThat(handler.fulfilled()).isEmpty();
        assertThat(event(tx).processedAt()).isNotNull();
        // ni el reclamo repetido ni el reintento lo liquidan
        assertThat(settlement.claim(t.tenantId(), i.id(), tx).status()).isEqualTo("REVIEW");
        settlement.retryStuck();
        assertThat(handler.fulfilled()).isEmpty();
    }

    @Test
    void identificationMismatchGoesToReviewWhenRequired() {
        SettlementService strict = withIdentificationMatch(true);
        Intent i = intent("PENDING", 700, hasher.hash("0999999999"));
        String tx = tx();
        strict.claim(t.tenantId(), i.id(), tx);
        Event e = new Event(UUID.randomUUID(), tx, "PAGADO", 700, payerHash(), null, null, null, "v-1", Instant.now(), null, null, null, null);
        events.insertIfAbsent(e);

        strict.onEvent(e.id());

        assertThat(reload(i).status()).isEqualTo("REVIEW");
        assertThat(reload(i).note()).containsIgnoringCase("identificaci");
        assertThat(handler.fulfilled()).isEmpty();
    }

    @Test
    void identificationMismatchSettlesWhenNotRequired() {
        SettlementService lenient = withIdentificationMatch(false);
        Intent i = intent("PENDING", 700, hasher.hash("0999999999"));
        String tx = tx();
        lenient.claim(t.tenantId(), i.id(), tx);
        Event e = new Event(UUID.randomUUID(), tx, "PAGADO", 700, payerHash(), null, null, null, "v-1", Instant.now(), null, null, null, null);
        events.insertIfAbsent(e);

        lenient.onEvent(e.id());

        assertThat(reload(i).status()).isEqualTo("PAID");
        assertThat(fulfilledFor(tx)).hasSize(1);
    }

    @Test
    void unknownStateDoesNotSettle() {
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);

        assertThat(notice(tx, "ANULADO", 7.00, payerId, fechaNow())).isEqualTo(200);

        assertThat(reload(i).status()).isEqualTo("CLAIMED");
        assertThat(handler.fulfilled()).isEmpty();
        Event e = events.byTransaction(tx, "ANULADO").orElseThrow();
        assertThat(e.processedAt()).isNotNull();
        assertThat(e.note()).contains("ANULADO");
        // y un reclamo posterior tampoco lo liquida con ese aviso
        assertThat(settlement.claim(t.tenantId(), i.id(), tx).status()).isEqualTo("CLAIMED");
        assertThat(handler.fulfilled()).isEmpty();
    }

    /** Los WARN de la liquidación mientras corre la acción. */
    private static List<String> warnings(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(SettlementService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream().filter(e -> e.getLevel() == Level.WARN).map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void theSuccessStateSettlesWhateverItsCaseOrSurroundingSpaces() {
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);

        assertThat(notice(tx, " pagado ", 7.00, payerId, fechaNow())).isEqualTo(200);

        assertThat(reload(i).status()).isEqualTo("PAID");
        assertThat(fulfilledFor(tx)).hasSize(1);
        // y un aviso ya guardado con otras mayúsculas (no pasó por el webhook) también liquida
        Intent j = intent("PENDING");
        String other = tx();
        settlement.claim(t.tenantId(), j.id(), other);
        Event stored = new Event(UUID.randomUUID(), other, "Pagado", 700, payerHash(), null, null, null, null, Instant.now(), Instant.now(), null, null, null);
        events.insertIfAbsent(stored);
        settlement.onEvent(stored.id());
        assertThat(reload(j).status()).isEqualTo("PAID");
    }

    @Test
    void anUnknownStateIsLoggedSanitisedAndStillDoesNotSettle() {
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);
        String state = "EN PROCESO; <b>revisar</b> y esperar a que el banco confirme";

        List<String> logged = warnings(() -> assertThat(notice(tx, state, 7.00, payerId, fechaNow())).isEqualTo(200));

        assertThat(reload(i).status()).isEqualTo("CLAIMED");
        assertThat(handler.fulfilled()).isEmpty();
        assertThat(events.byTransaction(tx, state).orElseThrow().processedAt()).isNotNull();
        String expected = "EN PROCESO brevisarb y esperar a";   // solo [A-Za-z0-9_ -] y a lo sumo 32 caracteres
        assertThat(expected).hasSize(32);
        assertThat(logged).anySatisfy(m -> assertThat(m).contains("«" + expected + "»").doesNotContain(";").doesNotContain("<").doesNotContain("banco"));
    }

    @Test
    void secondIntentClaimingSameTransactionGoesToReview() {
        Intent first = intent("PENDING");
        Intent second = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), first.id(), tx);

        assertThatThrownBy(() -> settlement.claim(t.tenantId(), second.id(), tx)).isInstanceOf(DomainException.class)
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.CONFLICT));

        assertThat(reload(second).status()).isEqualTo("REVIEW");
        assertThat(reload(second).note()).isNotBlank();
        assertThat(reload(second).transactionId()).isNull();
        assertThat(reload(first).status()).isEqualTo("CLAIMED");

        assertThat(paidNotice(tx)).isEqualTo(200);

        assertThat(reload(first).status()).isEqualTo("PAID");
        assertThat(reload(second).status()).isEqualTo("REVIEW");
        assertThat(fulfilledFor(tx)).extracting(PaidIntent::intentId).containsExactly(first.id());
    }

    @Test
    void unmatchedWebhookAutoMatchesSingleCandidate() {
        // pestaña cerrada tras pagar: un único pedido abierto del mismo monto e identificación, creado antes del pago
        Intent i = intent("PENDING");
        intent("PENDING", 800, payerHash());          // otro monto
        intent("PENDING", 700, hasher.hash("0999999999"));   // otra identificación
        String tx = tx();

        assertThat(paidNotice(tx)).isEqualTo(200);

        Intent paid = reload(i);
        assertThat(paid.status()).isEqualTo("PAID");
        assertThat(paid.transactionId()).isEqualTo(tx);
        assertThat(event(tx).intentId()).isEqualTo(i.id());
        assertThat(fulfilledFor(tx)).hasSize(1);
        // el reclamo tardío del navegador es el mismo y no repite nada
        assertThat(settlement.claim(t.tenantId(), i.id(), tx).status()).isEqualTo("PAID");
        assertThat(fulfilledFor(tx)).hasSize(1);
    }

    @Test
    void ambiguousCandidatesStayUnmatched() {
        Intent a = intent("PENDING");
        Intent b = intent("PENDING");
        String tx = tx();

        assertThat(paidNotice(tx)).isEqualTo(200);

        assertThat(reload(a).status()).isEqualTo("PENDING");
        assertThat(reload(b).status()).isEqualTo("PENDING");
        assertThat(reload(a).transactionId()).isNull();
        assertThat(reload(b).transactionId()).isNull();
        Event e = event(tx);
        assertThat(e.intentId()).isNull();
        assertThat(e.processedAt()).isNull();
        assertThat(events.unmatched(1000)).extracting(Event::id).contains(e.id());
        assertThat(handler.fulfilled()).isEmpty();
    }

    @Test
    void expiredIntentStillSettlesOnValidClaim() {
        Intent i = intent("EXPIRED");
        String tx = tx();

        assertThat(settlement.claim(t.tenantId(), i.id(), tx).status()).isEqualTo("CLAIMED");
        assertThat(paidNotice(tx)).isEqualTo(200);

        assertThat(reload(i).status()).isEqualTo("PAID");
        assertThat(fulfilledFor(tx)).hasSize(1);
    }

    @Test
    void fulfillFailureLeavesSettlingAndWebhookReturns500() {
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);
        handler.failNextFulfillWith(new IllegalStateException("consumidor caído: datos que no deben guardarse"));

        assertThat(paidNotice(tx)).isEqualTo(500);

        Intent stuck = reload(i);
        assertThat(stuck.status()).isEqualTo("SETTLING");
        assertThat(stuck.note()).isEqualTo(IllegalStateException.class.getName());   // solo la clase, nunca el mensaje
        assertThat(stuck.paymentRef()).isNull();
        assertThat(event(tx).processedAt()).isNull();
        assertThat(handler.fulfilled()).isEmpty();
        // la entrega repetida mientras otro (o nadie) liquida no lo duplica ni lo deshace
        assertThat(paidNotice(tx)).isEqualTo(200);
        assertThat(reload(i).status()).isEqualTo("SETTLING");
        assertThat(handler.fulfilled()).isEmpty();
    }

    @Test
    void retryStuckCompletesIt() {
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);
        handler.failNextFulfillWith(new IllegalStateException("consumidor caído"));
        assertThat(paidNotice(tx)).isEqualTo(500);
        assertThat(reload(i).status()).isEqualTo("SETTLING");

        // antes de la espera (settling-retry-after) no se toca: la liquidación original podría seguir en curso
        settlement.retryStuck();
        assertThat(reload(i).status()).isEqualTo("SETTLING");
        assertThat(handler.fulfilled()).isEmpty();

        age(i);
        settlement.retryStuck();

        Intent paid = reload(i);
        assertThat(paid.status()).isEqualTo("PAID");
        assertThat(paid.paymentRef()).isNotNull();
        assertThat(event(tx).processedAt()).isNotNull();
        assertThat(fulfilledFor(tx)).hasSize(1);
        settlement.retryStuck();
        assertThat(fulfilledFor(tx)).hasSize(1);
    }

    @Test
    void retryStuckSettlesAStoredNoticeThatWasNeverProcessed() {
        // la réplica cayó entre guardar el aviso y liquidarlo; además el aviso no trae una «fecha» legible: rige la hora de recepción
        Intent i = intent("PENDING");
        String tx = tx();
        Instant received = Instant.now().minus(Duration.ofMinutes(3)).truncatedTo(ChronoUnit.MICROS);
        Event e = new Event(UUID.randomUUID(), tx, "PAGADO", 700, payerHash(), null, null, null, "v-9", null, received, null, null, null);
        events.insertIfAbsent(e);

        settlement.retryStuck();

        assertThat(reload(i).status()).isEqualTo("PAID");
        assertThat(reload(i).paidAt()).isEqualTo(received);
        assertThat(fulfilledFor(tx)).singleElement().satisfies(p -> assertThat(p.paidAt()).isEqualTo(received));
        assertThat(event(tx).processedAt()).isNotNull();
    }

    @Test
    void aRepeatedDeliveryOfAStoredButUnprocessedNoticeSettlesIt() {
        // como el webhook de PayPal: un aviso repetido cuya primera entrega no se llegó a procesar se vuelve a procesar
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);
        Event e = new Event(UUID.randomUUID(), tx, "PAGADO", 700, payerHash(), null, null, null, "v-2", Instant.now(), null, null, null, null);
        events.insertIfAbsent(e);
        assertThat(reload(i).status()).isEqualTo("CLAIMED");

        assertThat(paidNotice(tx)).isEqualTo(200);

        assertThat(reload(i).status()).isEqualTo("PAID");
        assertThat(fulfilledFor(tx)).hasSize(1);
        assertThat(event(tx).id()).isEqualTo(e.id());
    }

    @Test
    void concurrentClaimAndWebhookSettleExactlyOnce() throws Exception {
        // el reclamo y el aviso a la vez, en los dos órdenes: con el aviso casable solo (mismo pagador, fecha posterior) y sin él (fecha
        // anterior al pedido: ningún candidato, el aviso depende del reclamo). Un retraso alterno fuerza cada orden; fulfill lento abre
        // la ventana en la que el segundo llega con el primero aún liquidando.
        handler.slowFulfill(Duration.ofMillis(40));
        String before = LocalDateTime.now(GUAYAQUIL).minusHours(1).format(FECHA);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Integer> settledByClaim = new ArrayList<>();
        List<Integer> settledByWebhook = new ArrayList<>();
        try {
            for (int round = 0; round < 24; round++) {
                boolean matchable = round % 2 == 0;
                long claimDelay = round % 3 == 0 ? 60 : 0;
                long webhookDelay = round % 3 == 1 ? 60 : 0;
                Intent i = intent("PENDING");
                String tx = tx();
                String fecha = matchable ? fechaNow() : before;
                CountDownLatch go = new CountDownLatch(1);
                AtomicReference<String> claimThread = new AtomicReference<>();
                Future<IntentView> claim = pool.submit(() -> {
                    claimThread.set(Thread.currentThread().getName());
                    go.await();
                    Thread.sleep(claimDelay);
                    return settlement.claim(t.tenantId(), i.id(), tx);
                });
                Future<Integer> notice = pool.submit(() -> {
                    go.await();
                    Thread.sleep(webhookDelay);
                    return notice(tx, "PAGADO", 7.00, payerId, fecha);
                });
                go.countDown();

                IntentView view = claim.get(60, TimeUnit.SECONDS);
                assertThat(notice.get(60, TimeUnit.SECONDS)).as("ronda %d", round).isEqualTo(200);
                assertThat(view.status()).as("ronda %d", round).isIn("CLAIMED", "SETTLING", "PAID");
                assertThat(reload(i).status()).as("ronda %d", round).isEqualTo("PAID");
                assertThat(fulfilledFor(tx)).as("ronda %d", round).hasSize(1);
                assertThat(event(tx).processedAt()).as("ronda %d", round).isNotNull();
                // quién liquidó esta ronda: el hilo del reclamo o el del aviso
                String settler = handler.fulfillThreads().get(handler.fulfilled().indexOf(fulfilledFor(tx).get(0)));
                (settler.equals(claimThread.get()) ? settledByClaim : settledByWebhook).add(round);
            }
        } finally {
            pool.shutdownNow();
        }
        // los dos órdenes ocurrieron de verdad: unas rondas liquidó el reclamo y otras el aviso
        assertThat(settledByClaim).isNotEmpty();
        assertThat(settledByWebhook).isNotEmpty();
        assertThat(handler.fulfilled()).hasSize(24);
    }

    /** Caduca el pedido como lo haría la tarea programada: plazo vencido y {@code expireOlderThan}. */
    private void expire(Intent i) {
        superuser("UPDATE payment_intent SET expires_at = now() - interval '1 minute' WHERE id = '" + i.id() + "'");
        intents.expireOlderThan(Instant.now());
        assertThat(reload(i).status()).isEqualTo("EXPIRED");
    }

    /** Lo deja como lo vería el reintento: recibido hace tres minutos (más que settling-retry-after). */
    private void ageNotice(String tx) {
        superuser("UPDATE pagoplux_event SET received_at = now() - interval '3 minutes' WHERE transaction_id = '" + tx + "'");
    }

    @Test
    void expiryOfOneAmbiguousCandidateNeverMakesTheNoticeMatchable() {
        // mismo pagador e importe, A y B antes del pago, pestaña cerrada: el aviso es ambiguo y va a la bandeja
        Intent a = intent("PENDING");
        Intent b = intent("PENDING");
        String tx = tx();
        assertThat(paidNotice(tx)).isEqualTo(200);
        assertThat(event(tx).intentId()).isNull();

        // A caduca: eso no dice qué pedido se pagó; ni el reintento ni una repetición de PagoPlux pueden casarlo con B
        expire(a);
        ageNotice(tx);
        settlement.retryStuck();
        assertThat(paidNotice(tx)).isEqualTo(200);

        assertThat(reload(a).status()).isEqualTo("EXPIRED");
        assertThat(reload(b).status()).isEqualTo("PENDING");
        assertThat(reload(a).transactionId()).isNull();
        assertThat(reload(b).transactionId()).isNull();
        Event e = event(tx);
        assertThat(e.intentId()).isNull();
        assertThat(e.processedAt()).isNull();
        assertThat(events.unmatched(1000)).extracting(Event::id).contains(e.id());
        assertThat(handler.fulfilled()).isEmpty();
    }

    @Test
    void aSingleCandidateStillAutoMatchesOnFirstProcessing() {
        Intent i = intent("PENDING");
        String tx = tx();

        assertThat(paidNotice(tx)).isEqualTo(200);

        assertThat(reload(i).status()).isEqualTo("PAID");
        assertThat(reload(i).transactionId()).isEqualTo(tx);
        assertThat(event(tx).intentId()).isEqualTo(i.id());
        assertThat(fulfilledFor(tx)).hasSize(1);
    }

    @Test
    void anExpiredSingleCandidateStillAutoMatches() {
        // el dinero recibido siempre se asienta: el único candidato caducó antes de que llegara el aviso
        Intent i = intent("PENDING");
        expire(i);
        String tx = tx();

        assertThat(paidNotice(tx)).isEqualTo(200);

        assertThat(reload(i).status()).isEqualTo("PAID");
        assertThat(reload(i).transactionId()).isEqualTo(tx);
        assertThat(fulfilledFor(tx)).extracting(PaidIntent::intentId).containsExactly(i.id());
    }

    @Test
    void aCandidateThatTookAnotherTransactionLeavesTheSet() {
        // ambiguo {A, B}; después A reclama y cobra OTRA transacción: ese pago era el de A, así que el aviso pendiente solo puede ser de B
        Intent a = intent("PENDING");
        Intent b = intent("PENDING");
        String tx = tx();
        assertThat(paidNotice(tx)).isEqualTo(200);
        assertThat(event(tx).intentId()).isNull();
        String otherTx = tx();
        settlement.claim(t.tenantId(), a.id(), otherTx);
        assertThat(paidNotice(otherTx)).isEqualTo(200);
        assertThat(reload(a).status()).isEqualTo("PAID");

        ageNotice(tx);
        settlement.retryStuck();

        assertThat(reload(b).status()).isEqualTo("PAID");
        assertThat(reload(b).transactionId()).isEqualTo(tx);
        assertThat(reload(a).transactionId()).isEqualTo(otherTx);
        assertThat(fulfilledFor(tx)).extracting(PaidIntent::intentId).containsExactly(b.id());
        assertThat(fulfilledFor(otherTx)).extracting(PaidIntent::intentId).containsExactly(a.id());
    }

    @Test
    void concurrentDuplicateWebhookDeliveriesSettleExactlyOnce() throws Exception {
        // la misma (transacción, PAGADO) entregada dos veces a la vez: una fila de aviso, un fulfill, un pago. Rondas alternas con el
        // pedido ya reclamado (dueño por transacción) y sin reclamar (casado sin reclamo); fulfill lento para que la repetición llegue con
        // la primera liquidación en curso (puede responder 200 antes de que termine).
        handler.slowFulfill(Duration.ofMillis(60));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 12; round++) {
                Intent i = intent("PENDING");
                String tx = tx();
                if (round % 2 == 0) settlement.claim(t.tenantId(), i.id(), tx);
                CountDownLatch go = new CountDownLatch(1);
                List<Future<Integer>> deliveries = new ArrayList<>();
                for (int n = 0; n < 2; n++) {
                    deliveries.add(pool.submit(() -> {
                        go.await();
                        return paidNotice(tx);
                    }));
                }
                go.countDown();

                for (Future<Integer> f : deliveries) assertThat(f.get(60, TimeUnit.SECONDS)).as("ronda %d", round).isEqualTo(200);
                assertThat(reload(i).status()).as("ronda %d", round).isEqualTo("PAID");
                assertThat(fulfilledFor(tx)).as("ronda %d", round).hasSize(1);
                assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE provider = 'PAGOPLUX' AND external_ref = '" + tx + "'"))
                        .as("ronda %d", round).isEqualTo(1);
                assertThat(superuserCount("SELECT count(*) FROM pagoplux_event WHERE transaction_id = '" + tx + "'")).as("ronda %d", round).isEqualTo(1);
                assertThat(event(tx).processedAt()).as("ronda %d", round).isNotNull();
                assertThat(reload(i).paymentRef()).as("ronda %d", round).isNotNull();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private List<PaidIntent> attemptsFor(String tx) { return handler.attempts().stream().filter(p -> p.transactionId().equals(tx)).toList(); }

    @Test
    void permanentConflictFromFulfillMovesTheIntentToReviewAndClosesTheNotice() {
        // el consumidor rechaza el efecto con un 409 (p. ej. una suscripción PayPal aprobada entre la cotización y la liquidación)
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);
        handler.failNextFulfillWith(new DomainException(ErrorCode.BILLING_STATE, "dato-que-no-debe-guardarse"));

        assertThat(paidNotice(tx)).isEqualTo(200);   // el aviso quedó registrado: PagoPlux no debe reintentarlo

        Intent review = reload(i);
        assertThat(review.status()).isEqualTo("REVIEW");
        assertThat(review.note()).isEqualTo("BILLING_STATE");   // solo el código
        assertThat(review.transactionId()).isEqualTo(tx);
        assertThat(review.paymentRef()).isNull();
        Event e = event(tx);
        assertThat(e.processedAt()).isNotNull();
        assertThat(e.note()).contains("BILLING_STATE").doesNotContain("dato-que-no-debe-guardarse");
        assertThat(attemptsFor(tx)).hasSize(1);
        assertThat(handler.fulfilled()).isEmpty();

        // sin más reintentos: ni la tarea programada ni una repetición del aviso ni el reclamo repetido
        age(i);
        settlement.retryStuck();
        assertThat(paidNotice(tx)).isEqualTo(200);
        assertThat(settlement.claim(t.tenantId(), i.id(), tx).status()).isEqualTo("REVIEW");
        assertThat(attemptsFor(tx)).hasSize(1);
        assertThat(reload(i).status()).isEqualTo("REVIEW");
    }

    @Test
    void transientFailureFromFulfillStillStaysSettlingAndAnswers500() {
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);
        handler.failNextFulfillWith(new DataAccessResourceFailureException("base caída"));

        assertThat(paidNotice(tx)).isEqualTo(500);

        assertThat(reload(i).status()).isEqualTo("SETTLING");
        assertThat(reload(i).note()).isEqualTo(DataAccessResourceFailureException.class.getName());
        assertThat(event(tx).processedAt()).isNull();

        age(i);
        settlement.retryStuck();
        assertThat(reload(i).status()).isEqualTo("PAID");
        assertThat(attemptsFor(tx)).hasSize(2);
        assertThat(fulfilledFor(tx)).hasSize(1);
    }

    @Test
    void serverErrorDomainExceptionIsTransient() {
        // un DomainException 5xx (p. ej. 503) no es un conflicto de negocio: se reintenta
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);
        handler.failNextFulfillWith(new DomainException(ErrorCode.PAGOPLUX_NOT_CONFIGURED));

        assertThat(paidNotice(tx)).isEqualTo(500);

        assertThat(reload(i).status()).isEqualTo("SETTLING");
        assertThat(reload(i).note()).isEqualTo(DomainException.class.getName());
        assertThat(event(tx).processedAt()).isNull();

        age(i);
        settlement.retryStuck();
        assertThat(reload(i).status()).isEqualTo("PAID");
        assertThat(fulfilledFor(tx)).hasSize(1);
    }

    @Test
    void reviewedConflictIsListedInTheInbox() {
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);
        handler.failNextFulfillWith(new DomainException(ErrorCode.VALIDATION, "ref"));   // 422: plan desconocido

        assertThat(paidNotice(tx)).isEqualTo(200);

        assertThat(intents.inReview(1000)).filteredOn(x -> x.id().equals(i.id())).singleElement().satisfies(x -> {
            assertThat(x.transactionId()).isEqualTo(tx);
            assertThat(x.note()).isEqualTo("VALIDATION");
        });
    }

    @Test
    void conflictThroughTheClaimPathAlsoGoesToReview() {
        // el aviso llega primero y queda sin casar (dos pedidos iguales); el reclamo liquida y el consumidor responde 409
        Intent i = intent("PENDING");
        intent("PENDING");
        String tx = tx();
        assertThat(paidNotice(tx)).isEqualTo(200);
        assertThat(event(tx).intentId()).isNull();
        handler.failNextFulfillWith(new DomainException(ErrorCode.BILLING_STATE));

        IntentView view = settlement.claim(t.tenantId(), i.id(), tx);

        assertThat(view.status()).isEqualTo("REVIEW");
        assertThat(view.note()).isEqualTo("BILLING_STATE");
        assertThat(event(tx).processedAt()).isNotNull();
        assertThat(attemptsFor(tx)).hasSize(1);
        age(i);
        settlement.retryStuck();
        assertThat(attemptsFor(tx)).hasSize(1);
    }

    @Test
    void aSuccessfulSettlementIsUnchangedByTheConflictRule() {
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);

        assertThat(paidNotice(tx)).isEqualTo(200);

        Intent paid = reload(i);
        assertThat(paid.status()).isEqualTo("PAID");
        assertThat(paid.note()).isNull();
        assertThat(paid.paymentRef()).isNotNull();
        assertThat(event(tx).processedAt()).isNotNull();
        assertThat(event(tx).note()).isNull();
        assertThat(attemptsFor(tx)).hasSize(1);
    }

    @Test
    void claimFromAnotherTenantIsRejected() {
        Intent i = intent("PENDING");
        var other = provision("otro");
        String tx = tx();

        assertThatThrownBy(() -> settlement.claim(other.tenantId(), i.id(), tx)).isInstanceOf(DomainException.class)
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.NOT_FOUND));
        assertThatThrownBy(() -> settlement.claim(t.tenantId(), UUID.randomUUID(), tx)).isInstanceOf(DomainException.class)
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.NOT_FOUND));

        assertThat(reload(i).status()).isEqualTo("PENDING");
        assertThat(reload(i).transactionId()).isNull();
        assertThat(intents.byTransactionId(tx)).isEmpty();
    }

    @Test
    void claimWithoutTransactionIsAValidationError() {
        Intent i = intent("PENDING");

        for (String blank : new String[] {null, "", "  ", "t".repeat(TransactionIds.MAX + 1)}) {
            assertThatThrownBy(() -> settlement.claim(t.tenantId(), i.id(), blank)).isInstanceOf(DomainException.class)
                    .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.VALIDATION));
        }
        assertThat(reload(i).status()).isEqualTo("PENDING");
    }

    @Test
    void linkFromInboxSettlesAnUnmatchedNoticeAndRevalidatesTheAmount() {
        Intent a = intent("PENDING");
        Intent b = intent("PENDING");
        Intent cheaper = intent("REVIEW", 500, payerHash());
        String tx = tx();
        assertThat(paidNotice(tx)).isEqualTo(200);   // ambiguo: queda en la bandeja
        Event e = event(tx);
        UUID actor = UUID.randomUUID();

        // otro monto: 409 y nada cambia
        assertThatThrownBy(() -> settlement.linkFromInbox(e.id(), cheaper.id(), actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.CONFLICT));
        assertThat(reload(cheaper).status()).isEqualTo("REVIEW");
        assertThat(event(tx).intentId()).isNull();
        assertThatThrownBy(() -> settlement.linkFromInbox(UUID.randomUUID(), a.id(), actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.NOT_FOUND));

        Settlement s = settlement.linkFromInbox(e.id(), a.id(), actor);

        assertThat(s.intentId()).isEqualTo(a.id());
        assertThat(s.eventId()).isEqualTo(e.id());
        assertThat(s.status()).isEqualTo("PAID");
        assertThat(reload(a).transactionId()).isEqualTo(tx);
        assertThat(reload(b).status()).isEqualTo("PENDING");
        assertThat(event(tx).intentId()).isEqualTo(a.id());
        assertThat(fulfilledFor(tx)).hasSize(1);
        // ya casado: vincularlo a otro pedido es un conflicto
        assertThatThrownBy(() -> settlement.linkFromInbox(e.id(), b.id(), actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.CONFLICT));
        assertThat(fulfilledFor(tx)).hasSize(1);
    }

    /** Un aviso registrado a mano y la fila de cuarentena de la que salió (la que «Anular registro» reabre). */
    private record Registered(UUID row, Event event) { }

    /** «Registrar aviso» (ola 2): una fila de cuarentena PAGADO se convierte en un aviso abierto y sin casar. */
    private Registered registeredFrom(String tx, int amountCents) {
        UUID row = events.quarantine(Reason.INVALID_FIELDS, List.of("id_transaccion", "amount"), null, "PAGADO", null, 280);
        quarantined.add(row);
        Registration r = settlement.registerFromQuarantine(row, tx, amountCents, "Confirmado en el panel de PagoPlux", UUID.randomUUID());
        assertThat(r.outcome()).isEqualTo(RegisterOutcome.REGISTERED);
        return new Registered(row, events.byId(r.eventId()).orElseThrow());
    }

    /** Lo mismo, y devuelve solo el aviso. */
    private Event registered(String tx, int amountCents) { return registeredFrom(tx, amountCents).event(); }

    @Test
    void registerFromQuarantineMapsTheOutcomeToNotFoundOrConflict() {
        UUID notPaid = events.quarantine(Reason.INVALID_FIELDS, List.of("amount"), null, "ANULADO", null, 280);
        quarantined.add(notPaid);
        UUID actor = UUID.randomUUID();

        assertThatThrownBy(() -> settlement.registerFromQuarantine(UUID.randomUUID(), tx(), 700, "x", actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.NOT_FOUND));
        assertThatThrownBy(() -> settlement.registerFromQuarantine(notPaid, tx(), 700, "x", actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.CONFLICT));
    }

    @Test
    void aRegisteredNoticeIsNeverProcessedAutomatically() {
        // R1: el pedido ya reclamó la transacción y el importe coincide, pero el aviso registrado no trae clientID: nada lo liquida solo
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);
        Event e = registered(tx, 700);
        assertThat(reload(i).status()).isEqualTo("CLAIMED");

        // el aviso entero: ni onEvent...
        settlement.onEvent(e.id());
        assertThat(reload(i).status()).isEqualTo("CLAIMED");
        // ...ni el reintento programado (el aviso es lo bastante antiguo para que lo recoja)...
        ageNotice(tx);
        assertThat(events.unprocessed(Instant.now().minus(Duration.ofMinutes(2)), Instant.now().minus(Duration.ofHours(24)), 1000)).extracting(Event::id).contains(e.id());
        settlement.retryStuck();
        assertThat(reload(i).status()).isEqualTo("CLAIMED");
        // ...ni un reclamo repetido
        assertThat(settlement.claim(t.tenantId(), i.id(), tx).status()).isEqualTo("CLAIMED");

        assertThat(handler.fulfilled()).isEmpty();
        Event still = event(tx);
        assertThat(still.processedAt()).isNull();
        assertThat(still.intentId()).isNull();
        assertThat(still.note()).startsWith(PagoPluxEventStore.REGISTERED_PREFIX);
        assertThat(reload(i).note()).isNull();   // ni siquiera a revisión
    }

    /** Un pedido reclamado hace 20 minutos (más que {@code app.pagoplux.stuck-claimed-after}, 15): el que la bandeja lista como atascado. */
    private Intent stuckClaimed(String tx) {
        Intent i = intent("PENDING");
        settlement.claim(t.tenantId(), i.id(), tx);
        superuser("UPDATE payment_intent SET claimed_at = now() - interval '20 minutes' WHERE id = '" + i.id() + "'");
        assertThat(reload(i).status()).isEqualTo("CLAIMED");
        return i;
    }

    @Test
    void aLaterPaidNoticeStillSettlesAnOrderSentToReview() {
        // R6: «Enviar a revisión» conserva la transacción y no cierra nada: si el aviso PAGADO llega después, liquida el pedido como siempre
        String tx = tx();
        Intent i = stuckClaimed(tx);

        settlement.sendToReviewFromInbox(i.id(), "El pagador dice que ya pagó", UUID.randomUUID());

        Intent review = reload(i);
        assertThat(review.status()).isEqualTo("REVIEW");
        assertThat(review.note()).isEqualTo(PaymentIntentStore.MANUAL_REVIEW_PREFIX + "El pagador dice que ya pagó");
        assertThat(review.transactionId()).isEqualTo(tx);
        assertThat(fulfilledFor(tx)).isEmpty();

        assertThat(paidNotice(tx)).isEqualTo(200);

        Intent paid = reload(i);
        assertThat(paid.status()).isEqualTo("PAID");
        assertThat(paid.paymentRef()).isNotNull();
        assertThat(fulfilledFor(tx)).singleElement().extracting(PaidIntent::intentId).isEqualTo(i.id());
        assertThat(event(tx).processedAt()).isNotNull();
    }

    @Test
    void sendToReviewIs404ForAMissingOrderAnd409ForOneThatIsNotStuckClaimed() {
        UUID actor = UUID.randomUUID();
        String note = "No llega el aviso";
        assertThatThrownBy(() -> settlement.sendToReviewFromInbox(UUID.randomUUID(), note, actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.NOT_FOUND));

        // un CLAIMED dentro del plazo (reclamado ahora) no está atascado todavía: 409
        Intent claiming = intent("PENDING");
        settlement.claim(t.tenantId(), claiming.id(), tx());
        Intent fresh = reload(claiming);
        assertThat(fresh.status()).isEqualTo("CLAIMED");
        // SETTLING, PAID, PENDING, EXPIRED y REVIEW, aunque sean antiguos (reclamados hace tres horas): 409, y un SETTLING o un PAID nunca retroceden (R6)
        List<Intent> old = List.of(intent("SETTLING"), intent("PAID"), intent("PENDING"), intent("EXPIRED"), intent("REVIEW"));
        for (Intent i : old) superuser("UPDATE payment_intent SET claimed_at = now() - interval '3 hours' WHERE id = '" + i.id() + "'");
        List<Intent> notSendable = new ArrayList<>(old);
        notSendable.add(0, fresh);

        for (Intent i : notSendable) {
            assertThatThrownBy(() -> settlement.sendToReviewFromInbox(i.id(), note, actor)).as(i.status() + " " + i.id()).isInstanceOf(DomainException.class)
                    .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.CONFLICT));
            assertThat(reload(i).status()).as(i.status()).isEqualTo(i.status());
            assertThat(reload(i).note()).as(i.status()).isNull();
        }

        // el atascado sí pasa, una sola vez: repetir (doble clic, otro operador) es 409 y no pisa la nota
        Intent stuck = stuckClaimed(tx());
        settlement.sendToReviewFromInbox(stuck.id(), note, actor);
        assertThat(reload(stuck).status()).isEqualTo("REVIEW");
        assertThatThrownBy(() -> settlement.sendToReviewFromInbox(stuck.id(), "otra nota", actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.CONFLICT));
        assertThat(reload(stuck).note()).isEqualTo(PaymentIntentStore.MANUAL_REVIEW_PREFIX + note);
    }

    @Test
    void linkingARegisteredNoticeSettlesTheClaimingOrderWithoutIdentification() {
        // el pedido que reclamó la transacción es de otro pagador y se exige la identificación: el aviso registrado no tiene clientID, pero
        // «Vincular a pedido» la decide el superadministrador y no la exige (R1)
        SettlementService strict = withIdentificationMatch(true);
        Intent i = intent("PENDING", 700, hasher.hash("0999999999"));
        String tx = tx();
        strict.claim(t.tenantId(), i.id(), tx);
        Event e = registered(tx, 700);
        assertThat(strict.inboxCandidates(e)).extracting(Intent::id).contains(i.id());   // el pedido que ya reclamó la transacción es candidato

        Settlement s = strict.linkFromInbox(e.id(), i.id(), UUID.randomUUID());

        assertThat(s.status()).isEqualTo("PAID");
        assertThat(reload(i).status()).isEqualTo("PAID");
        assertThat(reload(i).paymentRef()).isNotNull();
        Event closed = event(tx);
        assertThat(closed.processedAt()).isNotNull();
        assertThat(closed.intentId()).isEqualTo(i.id());
        assertThat(fulfilledFor(tx)).singleElement().satisfies(p -> {
            assertThat(p.intentId()).isEqualTo(i.id());
            assertThat(p.amountCents()).isEqualTo(700);
            assertThat(p.voucher()).isNull();
        });
    }

    // ---- ola 3: «Anular registro», «Descartar fila de cuarentena» y la carrera con «Vincular»

    /** Todos los mensajes del log de la liquidación (cualquier nivel) mientras corre la acción. */
    private static List<String> logged(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(SettlementService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void linkingANoticeThatWasAnnulledMeanwhileIsAConflictAndSettlesNothing() {
        // R6 y L1: «Anular registro» gana la carrera entre la lectura del aviso y su casado. El almacén de la prueba anula justo antes de
        // casar, el instante exacto de la carrera: el casado ve que el aviso ya no existe y «Vincular» responde 409 sin liquidar.
        Intent i = intent("PENDING");
        String tx = tx();
        Event e = registered(tx, 700);
        PagoPluxEventStore annullingOnLink = new PagoPluxEventStore(jdbcTemplate) {
            @Override
            public boolean link(UUID eventId, UUID intentId) {
                assertThat(events.annulRegistered(eventId).outcome()).isEqualTo(AnnulOutcome.ANNULLED);
                return super.link(eventId, intentId);
            }
        };
        SettlementService racing = new SettlementService(intents, annullingOnLink, handlers, realProps);

        assertThatThrownBy(() -> racing.linkFromInbox(e.id(), i.id(), UUID.randomUUID())).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.CONFLICT));

        // nada se liquidó desde un aviso borrado: ni el pedido pasó a PAID ni el consumidor aplicó el cobro (no hay billing_payment)
        assertThat(events.byId(e.id())).isEmpty();
        assertThat(reload(i).status()).isNotEqualTo("PAID");
        assertThat(reload(i).paymentRef()).isNull();
        assertThat(handler.fulfilled()).isEmpty();
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE tenant_id = '" + t.tenantId() + "'")).isZero();
        // residual aceptado (R6): el pedido ya tenía la transacción asignada y queda CLAIMED; «Enviar a revisión» y «Liberar» lo resuelven
        assertThat(reload(i).status()).isEqualTo("CLAIMED");
        assertThat(reload(i).transactionId()).isEqualTo(tx);
    }

    @Test
    void discardFromInboxRefusesARegisteredNotice() {
        // R3: cerrar con «Descartar» un aviso registrado a mano lo dejaba con su clave (id_transaccion, PAGADO) ocupada y sin cobro aplicado
        UUID actor = UUID.randomUUID();
        Event registered = registered(tx(), 700);

        assertThatThrownBy(() -> settlement.discardFromInbox(registered.id(), "No corresponde", actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.CONFLICT));

        assertThat(events.byId(registered.id())).contains(registered);   // intacto y abierto
        assertThat(registered.processedAt()).isNull();
        assertThat(registered.registeredManually()).isTrue();
        // un aviso real sin casar de la bandeja sí se descarta, y uno inexistente es 404
        intent("PENDING");
        intent("PENDING");
        String tx = tx();
        assertThat(paidNotice(tx)).isEqualTo(200);
        settlement.discardFromInbox(event(tx).id(), "No corresponde", actor);
        assertThat(event(tx).processedAt()).isNotNull();
        assertThatThrownBy(() -> settlement.discardFromInbox(UUID.randomUUID(), "No corresponde", actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.NOT_FOUND));
    }

    @Test
    void annulRegisteredFromInboxIs404ForAnUnknownNoticeAnd409ForOneThatCannotBeAnnulled() {
        UUID actor = UUID.randomUUID();
        assertThatThrownBy(() -> settlement.annulRegisteredFromInbox(UUID.randomUUID(), actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.NOT_FOUND));
        // un aviso real del webhook (con identificación) sin casar
        intent("PENDING");
        intent("PENDING");
        String realTx = tx();
        assertThat(paidNotice(realTx)).isEqualTo(200);
        Event real = event(realTx);
        assertThat(real.intentId()).isNull();
        // un aviso registrado, pero ya casado con un pedido
        Event linked = registered(tx(), 700);
        assertThat(events.link(linked.id(), intent("PENDING").id())).isTrue();
        Event linkedNow = events.byId(linked.id()).orElseThrow();
        // un aviso registrado sin fila de origen (la imagen anterior a V63 no guardaba el enlace)
        Event orphan = new Event(UUID.randomUUID(), tx(), "PAGADO", 700, null, null, null, null, null, null, Instant.now().truncatedTo(ChronoUnit.MICROS), null, null,
                PagoPluxEventStore.REGISTERED_PREFIX + "sin enlace");
        assertThat(events.insertIfAbsent(orphan)).isTrue();
        Event orphanNow = events.byId(orphan.id()).orElseThrow();

        for (Event e : List.of(real, linkedNow, orphanNow)) {
            assertThatThrownBy(() -> settlement.annulRegisteredFromInbox(e.id(), actor)).as("aviso %s", e.id()).isInstanceOf(DomainException.class)
                    .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.CONFLICT));
            assertThat(events.byId(e.id())).as("aviso %s", e.id()).contains(e);   // sigue intacto
        }
    }

    @Test
    void annulRegisteredFromInboxDeletesTheNoticeReopensTheRowAndLogsOnlyIds() {
        UUID actor = UUID.randomUUID();
        String tx = tx();
        Registered reg = registeredFrom(tx, 700);

        List<String> logged = logged(() -> assertThat(settlement.annulRegisteredFromInbox(reg.event().id(), actor))
                .isEqualTo(new Annulment(AnnulOutcome.ANNULLED, reg.row())));

        assertThat(events.byId(reg.event().id())).isEmpty();
        assertThat(events.quarantined(1000)).extracting(PagoPluxEventStore.Quarantined::id).contains(reg.row());
        // el log lleva ids y nada más: ni el id_transaccion ni la nota de quien registró (el importe no se busca: un UUID puede llevar cualquier dígito)
        assertThat(logged).anySatisfy(m -> assertThat(m).contains(reg.event().id().toString()).contains(reg.row().toString()).contains(actor.toString()));
        assertThat(logged).noneMatch(m -> m.contains(tx) || m.contains("Confirmado en el panel"));
        // anular otra vez (doble clic o dos operadores): el aviso ya no existe
        assertThatThrownBy(() -> settlement.annulRegisteredFromInbox(reg.event().id(), actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.NOT_FOUND));
    }

    @Test
    void discardQuarantineFromInboxIs404ForAnUnknownRowAnd409ForAResolvedOneAndNeverLogsTheNote() {
        UUID actor = UUID.randomUUID();
        String note = "Nota privada " + UUID.randomUUID();
        UUID open = events.quarantine(Reason.NOT_JSON, List.of(), null, null, null, 11);   // sin estado: también se descarta
        quarantined.add(open);
        UUID registeredRow = registeredFrom(tx(), 700).row();

        assertThatThrownBy(() -> settlement.discardQuarantineFromInbox(UUID.randomUUID(), note, actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.NOT_FOUND));
        List<String> logged = logged(() -> settlement.discardQuarantineFromInbox(open, note, actor));

        assertThat(events.quarantined(1000)).extracting(PagoPluxEventStore.Quarantined::id).doesNotContain(open);
        assertThat(logged).anySatisfy(m -> assertThat(m).contains(open.toString()).contains(actor.toString()));
        assertThat(logged).noneSatisfy(m -> assertThat(m).contains(note));
        // ya descartada (doble clic o dos operadores) o ya registrada: 409, y la nota de la primera no se pisa
        assertThatThrownBy(() -> settlement.discardQuarantineFromInbox(open, "otra nota", actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.CONFLICT));
        assertThatThrownBy(() -> settlement.discardQuarantineFromInbox(registeredRow, note, actor)).isInstanceOf(DomainException.class)
                .satisfies(x -> assertThat(code(x)).isEqualTo(ErrorCode.CONFLICT));
        assertThat(superuserCount("SELECT count(*) FROM pagoplux_rejected_notice WHERE id = '" + open + "' AND discard_note = '" + note + "'")).isEqualTo(1);
        assertThat(superuserCount("SELECT count(*) FROM pagoplux_rejected_notice WHERE id = '" + registeredRow + "' AND discard_note IS NULL")).isEqualTo(1);
    }
}
