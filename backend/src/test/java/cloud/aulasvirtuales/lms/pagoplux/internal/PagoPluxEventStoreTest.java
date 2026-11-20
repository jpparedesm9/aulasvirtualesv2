package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.AnnulOutcome;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Annulment;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Event;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.OtherState;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Quarantined;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.QuarantineDiscard;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Reason;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.RegisterOutcome;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Registration;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.Intent;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Avisos recibidos del procesador (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.3). {@code pagoplux_event} es global y sin
 * {@code tenant_id}: nada la limpia al borrar la institución, así que cada prueba borra por el prefijo de sus {@code id_transaccion}.
 */
class PagoPluxEventStoreTest extends BillingTestSupport {

    private static final String TX_PREFIX = "event-store-test-";

    @Autowired PagoPluxEventStore events;
    @Autowired PlatformTransactionManager txManager;
    @Autowired PaymentIntentStore intents;

    /** Con la precisión de la base (microsegundos) para poder comparar lo leído con lo escrito. */
    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

    /** Filas de cuarentena de la prueba (la tabla es global): se borran por id al terminar. */
    private final List<UUID> quarantined = new ArrayList<>();

    @AfterEach
    void cleanUpEvents() {
        superuser("DELETE FROM pagoplux_event WHERE transaction_id LIKE '" + TX_PREFIX + "%'");
        for (UUID id : quarantined) superuser("DELETE FROM pagoplux_rejected_notice WHERE id = '" + id + "'");
    }

    private UUID quarantine(Reason reason, List<String> fields, String tx, String state, Integer amountCents, int bodySize) {
        UUID id = events.quarantine(reason, fields, tx, state, amountCents, bodySize);
        quarantined.add(id);
        return id;
    }

    private Quarantined row(UUID id) { return events.quarantined(1000).stream().filter(q -> q.id().equals(id)).findFirst().orElseThrow(); }

    private static String tx() { return TX_PREFIX + UUID.randomUUID(); }

    private Event event(String transactionId, String state) {
        return new Event(UUID.randomUUID(), transactionId, state, 2500, "hash-id", "VISA", "CREDITO", "CORRIENTE", "voucher-1", now.minus(Duration.ofMinutes(2)),
                now, null, null, null);
    }

    @Test
    void eventInsertIsIdempotent() {
        String tx = tx();
        Event first = event(tx, "PAGADO");

        assertThat(events.insertIfAbsent(first)).isTrue();
        // la repetición del aviso (mismo id_transaccion y estado) no inserta ni pisa lo guardado, aunque traiga otro id o importe
        Event repeated = new Event(UUID.randomUUID(), tx, "PAGADO", 9999, "otra", "MC", "DEBITO", "CORRIENTE", "voucher-2", now, now, null, null, null);
        assertThat(events.insertIfAbsent(repeated)).isFalse();

        assertThat(events.byTransaction(tx, "PAGADO")).contains(first);
        // el mismo id_transaccion con otro estado es otro aviso
        assertThat(events.insertIfAbsent(event(tx, "ANULADO"))).isTrue();
        assertThat(events.byTransaction(tx, "ANULADO")).map(Event::state).contains("ANULADO");
        assertThat(events.byTransaction(tx, "PENDIENTE")).isEmpty();
        assertThat(events.byTransaction(tx(), "PAGADO")).isEmpty();
    }

    @Test
    void eventWithOnlyTheRequiredFieldsIsStored() {
        String tx = tx();
        Event bare = new Event(UUID.randomUUID(), tx, "PAGADO", 0, null, null, null, null, null, null, now, null, null, null);

        assertThat(events.insertIfAbsent(bare)).isTrue();

        assertThat(events.byTransaction(tx, "PAGADO")).contains(bare);
    }

    @Test
    void linkAndMarkProcessedUpdateTheEvent() {
        String tx = tx();
        Event e = event(tx, "PAGADO");
        events.insertIfAbsent(e);
        UUID intent = UUID.randomUUID();

        events.link(e.id(), intent);
        Event linked = events.byTransaction(tx, "PAGADO").orElseThrow();
        assertThat(linked.intentId()).isEqualTo(intent);
        assertThat(linked.processedAt()).isNull();

        events.markProcessed(e.id(), "liquidado");
        Event processed = events.byTransaction(tx, "PAGADO").orElseThrow();
        assertThat(processed.processedAt()).isNotNull();
        assertThat(processed.note()).isEqualTo("liquidado");
        assertThat(processed.intentId()).isEqualTo(intent);

        // sin nota también se cierra (el aviso de un estado que no liquida lleva su nota; uno liquidado puede ir sin ella)
        Event other = event(tx(), "PAGADO");
        events.insertIfAbsent(other);
        events.markProcessed(other.id(), null);
        assertThat(events.byTransaction(other.transactionId(), "PAGADO").orElseThrow().processedAt()).isNotNull();
    }

    @Test
    void unmatchedListsOnlyUnlinkedAndUnprocessedNewestFirst() {
        Event older = new Event(UUID.randomUUID(), tx(), "PAGADO", 2500, "h", null, null, null, null, null, now.minus(Duration.ofMinutes(10)), null, null, null);
        Event newer = new Event(UUID.randomUUID(), tx(), "PAGADO", 2500, "h", null, null, null, null, null, now.minus(Duration.ofMinutes(1)), null, null, null);
        Event linked = event(tx(), "PAGADO");
        Event processed = event(tx(), "RECHAZADO");
        for (Event e : new Event[] {older, newer, linked, processed}) events.insertIfAbsent(e);
        events.link(linked.id(), UUID.randomUUID());
        events.markProcessed(processed.id(), "estado que no liquida");

        var found = events.unmatched(1000).stream().map(Event::id).toList();

        assertThat(found).contains(older.id(), newer.id()).doesNotContain(linked.id(), processed.id());
        assertThat(found.indexOf(newer.id())).isLessThan(found.indexOf(older.id()));
        assertThat(events.unmatched(1)).hasSize(1);
    }

    @Test
    void discardOnlyClosesEventsThatAreInTheInbox() {
        Event inbox = event(tx(), "PAGADO");
        Event linked = event(tx(), "PAGADO");
        Event processed = event(tx(), "RECHAZADO");
        for (Event e : new Event[] {inbox, linked, processed}) events.insertIfAbsent(e);
        UUID intent = UUID.randomUUID();
        events.link(linked.id(), intent);   // casado con un pedido (p. ej. en REVIEW) y aún sin cerrar
        events.markProcessed(processed.id(), "Estado RECHAZADO: no liquida");

        assertThat(events.discard(linked.id(), "No corresponde")).isFalse();
        assertThat(events.discard(processed.id(), "No corresponde")).isFalse();

        // ni el casado ni el ya cerrado se tocan: su desenlace y su nota se conservan
        Event stillLinked = events.byId(linked.id()).orElseThrow();
        assertThat(stillLinked.processedAt()).isNull();
        assertThat(stillLinked.note()).isNull();
        assertThat(stillLinked.intentId()).isEqualTo(intent);
        assertThat(events.byId(processed.id()).orElseThrow().note()).isEqualTo("Estado RECHAZADO: no liquida");

        assertThat(events.discard(inbox.id(), "No corresponde")).isTrue();
        assertThat(events.byId(inbox.id()).orElseThrow().note()).isEqualTo(PagoPluxEventStore.DISCARDED_PREFIX + "No corresponde");
        // descartar otra vez no pisa la nota del primer descarte
        assertThat(events.discard(inbox.id(), "Otra nota")).isFalse();
        assertThat(events.byId(inbox.id()).orElseThrow().note()).isEqualTo(PagoPluxEventStore.DISCARDED_PREFIX + "No corresponde");
        assertThat(events.discard(UUID.randomUUID(), "x")).isFalse();
    }

    @Test
    void byIdReadsTheEvent() {
        Event e = event(tx(), "PAGADO");
        events.insertIfAbsent(e);

        assertThat(events.byId(e.id())).contains(e);
        assertThat(events.byId(UUID.randomUUID())).isEmpty();
    }

    @Test
    void unprocessedListsOnlyOpenEventsInsideTheRetryWindow() {
        // el reintento de la liquidación: avisos sin cerrar recibidos antes de «older» y después de «since», el más reciente primero
        Instant older = now.minus(Duration.ofMinutes(2));
        Instant since = now.minus(Duration.ofHours(24));
        Event due = new Event(UUID.randomUUID(), tx(), "PAGADO", 2500, "h", null, null, null, null, null, now.minus(Duration.ofMinutes(10)), null, null, null);
        Event dueLinked = new Event(UUID.randomUUID(), tx(), "PAGADO", 2500, "h", null, null, null, null, null, now.minus(Duration.ofMinutes(5)), null, null, null);
        Event tooFresh = new Event(UUID.randomUUID(), tx(), "PAGADO", 2500, "h", null, null, null, null, null, now.minus(Duration.ofSeconds(10)), null, null, null);
        Event tooOld = new Event(UUID.randomUUID(), tx(), "PAGADO", 2500, "h", null, null, null, null, null, now.minus(Duration.ofHours(25)), null, null, null);
        Event closed = new Event(UUID.randomUUID(), tx(), "PAGADO", 2500, "h", null, null, null, null, null, now.minus(Duration.ofMinutes(10)), null, null, null);
        for (Event e : new Event[] {due, dueLinked, tooFresh, tooOld, closed}) events.insertIfAbsent(e);
        events.link(dueLinked.id(), UUID.randomUUID());
        events.markProcessed(closed.id(), null);

        var found = events.unprocessed(older, since, 1000).stream().map(Event::id).toList();

        assertThat(found).contains(due.id(), dueLinked.id()).doesNotContain(tooFresh.id(), tooOld.id(), closed.id());
        assertThat(found.indexOf(dueLinked.id())).isLessThan(found.indexOf(due.id()));
        assertThat(events.unprocessed(older, since, 1)).hasSize(1);
    }

    @Test
    void writesAreDurableWhenTheCallerRollsBack() {
        // como PayPalEventStore: la fila del aviso existe aunque el procesamiento falle después (el webhook responde 500 y se reintenta)
        String tx = tx();
        Event e = event(tx, "PAGADO");
        UUID intent = UUID.randomUUID();

        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            assertThat(events.insertIfAbsent(e)).isTrue();
            events.link(e.id(), intent);
            events.markProcessed(e.id(), "visto");
            status.setRollbackOnly();
        });

        Event stored = events.byTransaction(tx, "PAGADO").orElseThrow();
        assertThat(stored.intentId()).isEqualTo(intent);
        assertThat(stored.processedAt()).isNotNull();
        assertThat(stored.note()).isEqualTo("visto");
    }

    @Test
    void quarantineStoresOnlyTheGivenFieldsAndIsReadNewestFirst() {
        UUID notJson = quarantine(Reason.NOT_JSON, List.of(), null, null, null, 11);
        UUID badFields = quarantine(Reason.INVALID_FIELDS, List.of("state", "amount"), "event-store-q-1", "ANULADO", null, 300);
        UUID withAmount = quarantine(Reason.INVALID_FIELDS, List.of("id_transaccion"), null, "PAGADO", 700, 280);

        Quarantined a = row(notJson);
        assertThat(a.reason()).isEqualTo(Reason.NOT_JSON);
        assertThat(a.failingFields()).isEmpty();
        assertThat(a.transactionId()).isNull();
        assertThat(a.state()).isNull();
        assertThat(a.amountCents()).isNull();
        assertThat(a.bodySize()).isEqualTo(11);
        assertThat(a.receivedAt()).isNotNull();
        Quarantined b = row(badFields);
        assertThat(b.reason()).isEqualTo(Reason.INVALID_FIELDS);
        assertThat(b.failingFields()).containsExactly("state", "amount");
        assertThat(b.transactionId()).isEqualTo("event-store-q-1");
        assertThat(b.state()).isEqualTo("ANULADO");
        assertThat(b.amountCents()).isNull();
        assertThat(row(withAmount).amountCents()).isEqualTo(700);

        List<UUID> order = events.quarantined(1000).stream().map(Quarantined::id).toList();
        assertThat(order.indexOf(withAmount)).isLessThan(order.indexOf(badFields));
        assertThat(order.indexOf(badFields)).isLessThan(order.indexOf(notJson));
        assertThat(events.quarantined(1)).hasSize(1);
        // la cuarentena no es un aviso: nada entra en pagoplux_event
        assertThat(events.byTransaction("event-store-q-1", "ANULADO")).isEmpty();
    }

    @Test
    void quarantineSanitizesAndCapsWhateverItIsGiven() {
        // barrera propia del almacén, aunque el webhook ya lo sanee: solo [A-Za-z0-9_ -], id ≤ 128 y estado ≤ 32
        UUID id = quarantine(Reason.INVALID_FIELDS, List.of("id_transaccion", "state"), "a<b>\n&c=" + "z".repeat(10_000), "PAGADO{{7*7}}\r\n" + "y".repeat(10_000), 700, 999);

        Quarantined q = row(id);
        assertThat(q.transactionId()).hasSize(TransactionIds.MAX).matches("[A-Za-z0-9_ -]+").startsWith("abczz");
        assertThat(q.state()).hasSize(32).matches("[A-Za-z0-9_ -]+").startsWith("PAGADO77yy");
        // lo que queda vacío tras sanear no se guarda
        assertThat(row(quarantine(Reason.INVALID_FIELDS, List.of("state"), "<>{}", "\n\t", null, 5)).transactionId()).isNull();
    }

    @Test
    void quarantineIsDurableWhenTheCallerRollsBack() {
        UUID[] id = new UUID[1];
        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            id[0] = quarantine(Reason.EMPTY_BODY, List.of(), null, null, null, 0);
            status.setRollbackOnly();
        });

        assertThat(row(id[0]).reason()).isEqualTo(Reason.EMPTY_BODY);
    }

    // ---- Cuarentena fijada (ola 2, R7 y R8): sin resolver y con los PAGADO primero; motivo desconocido leído sin romper (R10)

    /** Fija la hora de recepción de una fila de cuarentena (la pone la base): así el orden no depende del reloj ni del orden de inserción. */
    private void receivedAgo(UUID quarantineId, Duration ago) {
        superuser("UPDATE pagoplux_rejected_notice SET received_at = '" + now.minus(ago) + "' WHERE id = '" + quarantineId + "'");
    }

    /** Los ids de la cuarentena listada que son de la prueba, en el orden en que sale (la tabla es global: lo ajeno no cuenta). */
    private List<UUID> listedAmong(UUID... mine) {
        List<UUID> wanted = List.of(mine);
        return events.quarantined(1000).stream().map(Quarantined::id).filter(wanted::contains).toList();
    }

    @Test
    void quarantinedExcludesResolvedRowsAndListsPaidFirst() {
        UUID paidOldest = quarantine(Reason.INVALID_FIELDS, List.of("amount"), null, "PAGADO", null, 280);
        UUID paidNewer = quarantine(Reason.INVALID_FIELDS, List.of("amount"), null, "PAGADO", null, 280);
        UUID otherNewest = quarantine(Reason.INVALID_FIELDS, List.of("amount"), null, "ANULADO", null, 280);
        UUID otherOlder = quarantine(Reason.INVALID_FIELDS, List.of("state"), null, "RECHAZADO", null, 280);
        UUID paidResolved = quarantine(Reason.INVALID_FIELDS, List.of("amount"), null, "PAGADO", null, 280);
        receivedAgo(paidOldest, Duration.ofDays(30));
        receivedAgo(paidNewer, Duration.ofDays(20));
        receivedAgo(otherNewest, Duration.ofMinutes(1));
        receivedAgo(otherOlder, Duration.ofMinutes(2));
        receivedAgo(paidResolved, Duration.ofSeconds(1));   // la más reciente de todas: si no estuviera resuelta saldría la primera
        assertThat(events.registerFromQuarantine(paidResolved, tx(), 700, "Verificado").outcome()).isEqualTo(RegisterOutcome.REGISTERED);

        List<UUID> listed = listedAmong(paidOldest, paidNewer, otherNewest, otherOlder, paidResolved);

        // los PAGADO sin resolver primero (el más reciente antes), aunque sean mucho más antiguos; después el resto por fecha; la resuelta no sale
        assertThat(listed).containsExactly(paidNewer, paidOldest, otherNewest, otherOlder);
        // la tabla la conserva
        assertThat(resolved(paidResolved)).isTrue();
        assertThat(superuserCount("SELECT count(*) FROM pagoplux_rejected_notice WHERE id = '" + paidResolved + "'")).isEqualTo(1);
    }

    @Test
    void aNullStateIsNotTreatedAsPaid() {
        // en PostgreSQL, ORDER BY (state = 'PAGADO') DESC pone primero los NULL: una fila sin estado no puede colarse entre las fijadas
        UUID paid = quarantine(Reason.INVALID_FIELDS, List.of("amount"), null, "PAGADO", null, 280);
        UUID noStateNewest = quarantine(Reason.NOT_JSON, List.of(), null, null, null, 11);
        UUID otherOlder = quarantine(Reason.INVALID_FIELDS, List.of("amount"), null, "ANULADO", null, 280);
        receivedAgo(paid, Duration.ofDays(30));
        receivedAgo(noStateNewest, Duration.ofSeconds(5));
        receivedAgo(otherOlder, Duration.ofMinutes(1));

        assertThat(listedAmong(paid, noStateNewest, otherOlder)).containsExactly(paid, noStateNewest, otherOlder);
    }

    @Test
    void anUnknownStoredReasonIsReadAsUnknownInsteadOfBreakingTheList() {
        // el CHECK de la tabla impide guardar un motivo que esta versión no conoce, pero una versión posterior sí podría ampliarlo: la lectura
        // no lanza (rompería toda la bandeja); lo prueba el mapeo, que es lo que usa quarantined()
        for (Reason known : Reason.values()) assertThat(Reason.read(known.name())).isEqualTo(known);
        assertThat(Reason.read("A_REASON_OF_A_NEWER_VERSION")).isEqualTo(Reason.UNKNOWN);
        assertThat(Reason.read("")).isEqualTo(Reason.UNKNOWN);
        assertThat(Reason.read(null)).isEqualTo(Reason.UNKNOWN);
    }

    @Test
    void quarantineRefusesTheUnknownReason() {
        // UNKNOWN es solo de lectura: no se guarda (la tabla no lo admite) y se rechaza antes de ejecutar SQL
        long before = superuserCount("SELECT count(*) FROM pagoplux_rejected_notice");

        assertThatThrownBy(() -> events.quarantine(Reason.UNKNOWN, List.of(), null, "PAGADO", 700, 11)).isInstanceOf(IllegalArgumentException.class);

        assertThat(superuserCount("SELECT count(*) FROM pagoplux_rejected_notice")).isEqualTo(before);
    }

    @Test
    void otherStatesSkipsPaidAndOldNoticesAndReadsTheLinkedIntentStatusNewestFirst() {
        Instant since = now.minus(Duration.ofDays(14));
        Intent paid = intent("PAID");
        Intent pending = intent("PENDING");
        Event newest = notice("ANULADO", now.minus(Duration.ofSeconds(30)));
        Event middle = notice("RECHAZADO", now.minus(Duration.ofMinutes(2)));
        Event oldest = notice("ANULADO", since.plus(Duration.ofMinutes(5)));
        Event dangling = notice("ANULADO", now.minus(Duration.ofMinutes(3)));
        Event paidNotice = notice("PAGADO", now.minus(Duration.ofSeconds(10)));
        Event tooOld = notice("ANULADO", since.minus(Duration.ofMinutes(5)));
        for (Event e : new Event[] {newest, middle, oldest, dangling, paidNotice, tooOld}) events.insertIfAbsent(e);
        events.link(newest.id(), paid.id());
        events.link(middle.id(), pending.id());
        events.link(dangling.id(), UUID.randomUUID());   // sin FK: el pedido puede ya no existir

        List<OtherState> found = events.otherStates(since, 1000);

        List<UUID> ids = found.stream().map(OtherState::id).toList();
        assertThat(ids).contains(newest.id(), middle.id(), dangling.id(), oldest.id()).doesNotContain(paidNotice.id(), tooOld.id());
        assertThat(ids.indexOf(newest.id())).isLessThan(ids.indexOf(middle.id()));
        assertThat(ids.indexOf(middle.id())).isLessThan(ids.indexOf(dangling.id()));
        assertThat(ids.indexOf(dangling.id())).isLessThan(ids.indexOf(oldest.id()));
        OtherState first = found.get(ids.indexOf(newest.id()));
        assertThat(first.transactionId()).isEqualTo(newest.transactionId());
        assertThat(first.state()).isEqualTo("ANULADO");
        assertThat(first.amountCents()).isEqualTo(2500);
        assertThat(first.receivedAt()).isEqualTo(newest.receivedAt());
        assertThat(first.intentStatus()).isEqualTo("PAID");
        assertThat(found.get(ids.indexOf(middle.id())).intentStatus()).isEqualTo("PENDING");
        assertThat(found.get(ids.indexOf(dangling.id())).intentStatus()).isNull();
        assertThat(events.otherStates(since, 1)).hasSize(1);
    }

    // ---- «Registrar aviso» (ola 2, R1 a R4): una fila de cuarentena PAGADO se convierte en un aviso abierto y sin casar

    /** Una fila de cuarentena de un aviso {@code PAGADO} ilegible (sin id_transaccion ni importe: los teclea la persona). */
    private UUID paidQuarantine() { return quarantine(Reason.INVALID_FIELDS, List.of("id_transaccion", "amount"), null, "PAGADO", null, 280); }

    private boolean resolved(UUID quarantineId) {
        return superuserCount("SELECT count(*) FROM pagoplux_rejected_notice WHERE id = '" + quarantineId + "' AND resolved_at IS NOT NULL") == 1;
    }

    /** Avisos {@code PAGADO} guardados para esos id_transaccion (cada id cuenta una vez aunque se repita). */
    private long noticesOf(String... transactionIds) {
        long n = 0;
        for (String tx : java.util.Arrays.stream(transactionIds).distinct().toList()) {
            n += superuserCount("SELECT count(*) FROM pagoplux_event WHERE transaction_id = '" + tx + "' AND state = 'PAGADO'");
        }
        return n;
    }

    @Test
    void registerFromQuarantineCreatesAnOpenUnmatchedPaidNoticeAndResolvesTheRow() {
        UUID q = paidQuarantine();
        Instant receivedOfTheRow = row(q).receivedAt();
        String tx = tx();

        Registration r = events.registerFromQuarantine(q, tx, 1234, "Confirmado en el panel de PagoPlux");

        assertThat(r.outcome()).isEqualTo(RegisterOutcome.REGISTERED);
        Event e = events.byTransaction(tx, "PAGADO").orElseThrow();
        assertThat(r.eventId()).isEqualTo(e.id());
        // el importe y el id_transaccion son los tecleados; sin pedido, sin cerrar y sin nada del pagador ni de la tarjeta
        assertThat(e.amountCents()).isEqualTo(1234);
        assertThat(e.intentId()).isNull();
        assertThat(e.processedAt()).isNull();
        assertThat(e.clientIdHash()).isNull();
        assertThat(e.cardIssuer()).isNull();
        assertThat(e.cardType()).isNull();
        assertThat(e.tipoPago()).isNull();
        assertThat(e.voucher()).isNull();
        assertThat(e.note()).isEqualTo(PagoPluxEventStore.REGISTERED_PREFIX + "Confirmado en el panel de PagoPlux");
        assertThat(e.registeredManually()).isTrue();
        // R2: paid_at es la recepción de la fila de cuarentena; received_at, ahora
        assertThat(e.paidAt()).isEqualTo(receivedOfTheRow);
        assertThat(e.receivedAt()).isAfter(receivedOfTheRow);   // ambas son horas de la base: la del aviso se fija al registrar, después
        // queda en la bandeja de avisos sin casar y la fila sale de la cuarentena listada, pero la tabla la conserva (R8)
        assertThat(events.unmatched(1000)).extracting(Event::id).contains(e.id());
        assertThat(events.quarantined(1000)).extracting(Quarantined::id).doesNotContain(q);
        assertThat(resolved(q)).isTrue();
        assertThat(superuserCount("SELECT count(*) FROM pagoplux_rejected_notice WHERE id = '" + q + "'")).isEqualTo(1);
    }

    @Test
    void anEventIsOnlyRegisteredManuallyWhileItIsOpenAndCarriesThePrefix() {
        Event plain = event(tx(), "PAGADO");
        Event discarded = new Event(UUID.randomUUID(), tx(), "PAGADO", 700, null, null, null, null, null, null, now, null, null, PagoPluxEventStore.DISCARDED_PREFIX + "nota");
        Event registered = new Event(UUID.randomUUID(), tx(), "PAGADO", 700, null, null, null, null, null, null, now, null, null, PagoPluxEventStore.REGISTERED_PREFIX + "nota");
        Event closed = new Event(UUID.randomUUID(), tx(), "PAGADO", 700, null, null, null, null, null, null, now, null, now, PagoPluxEventStore.REGISTERED_PREFIX + "nota");

        assertThat(plain.registeredManually()).isFalse();
        assertThat(discarded.registeredManually()).isFalse();
        assertThat(registered.registeredManually()).isTrue();
        assertThat(closed.registeredManually()).isFalse();   // ya cerrado (liquidado o descartado): deja de ser un aviso a la espera de una persona
    }

    @Test
    void registerIsRefusedForAResolvedRowOrOneWhoseStateIsNotPaid() {
        String tx = tx();
        UUID notPaid = quarantine(Reason.INVALID_FIELDS, List.of("amount"), null, "ANULADO", null, 280);
        UUID noState = quarantine(Reason.NOT_JSON, List.of(), null, null, null, 11);
        UUID resolvedByHand = paidQuarantine();
        superuser("UPDATE pagoplux_rejected_notice SET resolved_at = now() WHERE id = '" + resolvedByHand + "'");

        assertThat(events.registerFromQuarantine(UUID.randomUUID(), tx, 700, "x")).isEqualTo(new Registration(RegisterOutcome.NOT_FOUND, null));
        assertThat(events.registerFromQuarantine(notPaid, tx, 700, "x")).isEqualTo(new Registration(RegisterOutcome.NOT_REGISTRABLE, null));
        assertThat(events.registerFromQuarantine(noState, tx, 700, "x")).isEqualTo(new Registration(RegisterOutcome.NOT_REGISTRABLE, null));
        assertThat(events.registerFromQuarantine(resolvedByHand, tx, 700, "x")).isEqualTo(new Registration(RegisterOutcome.NOT_REGISTRABLE, null));
        assertThat(resolved(notPaid)).isFalse();
        assertThat(resolved(noState)).isFalse();
        assertThat(noticesOf(tx)).isZero();

        // una fila ya registrada tampoco se registra otra vez, ni con otro id_transaccion
        UUID once = paidQuarantine();
        assertThat(events.registerFromQuarantine(once, tx, 700, "x").outcome()).isEqualTo(RegisterOutcome.REGISTERED);
        String other = tx();
        assertThat(events.registerFromQuarantine(once, tx, 700, "x")).isEqualTo(new Registration(RegisterOutcome.NOT_REGISTRABLE, null));
        assertThat(events.registerFromQuarantine(once, other, 700, "x")).isEqualTo(new Registration(RegisterOutcome.NOT_REGISTRABLE, null));
        assertThat(noticesOf(tx, other)).isEqualTo(1);
    }

    @Test
    void registerWithAnExistingPaidNoticeDoesNotDuplicateAndStillResolvesTheRow() {
        // R3: la primera entrega sí llegó. No se duplica (ni se pisa lo guardado) y la fila se resuelve igualmente para no ensuciar la lista
        String tx = tx();
        Event existing = event(tx, "PAGADO");
        assertThat(events.insertIfAbsent(existing)).isTrue();
        UUID q = paidQuarantine();

        Registration r = events.registerFromQuarantine(q, tx, 700, "Ya estaba");

        assertThat(r).isEqualTo(new Registration(RegisterOutcome.ALREADY_RECORDED, existing.id()));
        assertThat(events.byTransaction(tx, "PAGADO")).contains(existing);   // intacto: el importe, la nota y la hora son los del aviso real
        assertThat(noticesOf(tx)).isEqualTo(1);
        assertThat(resolved(q)).isTrue();
        assertThat(events.quarantined(1000)).extracting(Quarantined::id).doesNotContain(q);
    }

    @Test
    void twoConcurrentRegistrationsOfTheSameRowCreateOneNotice() throws Exception {
        // R4: otra conexión sostiene el cerrojo de la fila y los dos registros esperan en el mismo FOR UPDATE; al soltarlo, el primero
        // crea el aviso y resuelve la fila en su transacción y el segundo la encuentra ya resuelta. Con el mismo id_transaccion (doble
        // clic) y con otro distinto (dos operadores): en ambos, un solo aviso.
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (boolean sameTransaction : new boolean[] {true, false}) {
                UUID q = paidQuarantine();
                String txA = tx();
                String txB = sameTransaction ? txA : tx();
                Future<Registration> a;
                Future<Registration> b;
                try (Connection holder = superuserConnection()) {
                    holder.setAutoCommit(false);
                    holder.createStatement().execute("SELECT 1 FROM pagoplux_rejected_notice WHERE id = '" + q + "' FOR UPDATE");
                    a = pool.submit(() -> events.registerFromQuarantine(q, txA, 700, "primero"));
                    b = pool.submit(() -> events.registerFromQuarantine(q, txB, 700, "segundo"));
                    awaitBlockedOnTheRow(2);
                    holder.commit();
                }

                List<RegisterOutcome> outcomes = List.of(a.get(30, TimeUnit.SECONDS).outcome(), b.get(30, TimeUnit.SECONDS).outcome());
                assertThat(outcomes).as("mismo id: %s", sameTransaction).containsExactlyInAnyOrder(RegisterOutcome.REGISTERED, RegisterOutcome.NOT_REGISTRABLE);
                assertThat(noticesOf(txA, txB)).as("mismo id: %s", sameTransaction).isEqualTo(1);
                assertThat(resolved(q)).isTrue();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- «Anular registro» y «Descartar fila de cuarentena» (ola 3, R1 a R10): el enlace del aviso a su fila y los dos cierres de la cuarentena

    /** Primera columna de la primera fila (texto), o nulo si no hay fila o el valor es nulo: para leer lo que el almacén no expone. */
    private String superuserString(String sql) {
        try (Connection c = superuserConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** El aviso que registró la fila ({@code registered_event_id}); nulo si la fila no está enlazada. */
    private UUID registeredEventOf(UUID quarantineId) {
        String id = superuserString("SELECT registered_event_id FROM pagoplux_rejected_notice WHERE id = '" + quarantineId + "'");
        return id == null ? null : UUID.fromString(id);
    }

    private String discardNoteOf(UUID quarantineId) {
        return superuserString("SELECT discard_note FROM pagoplux_rejected_notice WHERE id = '" + quarantineId + "'");
    }

    /** Registra la fila con un id nuevo y devuelve el aviso creado. */
    private UUID registerAsNotice(UUID quarantineId) {
        Registration r = events.registerFromQuarantine(quarantineId, tx(), 700, "x");
        assertThat(r.outcome()).isEqualTo(RegisterOutcome.REGISTERED);
        return r.eventId();
    }

    @Test
    void registerRecordsTheLinkToItsSourceRowOnlyWhenItCreatesTheNotice() {
        UUID created = paidQuarantine();
        Registration r = events.registerFromQuarantine(created, tx(), 700, "x");
        assertThat(r.outcome()).isEqualTo(RegisterOutcome.REGISTERED);
        assertThat(registeredEventOf(created)).isEqualTo(r.eventId());

        // ALREADY_RECORDED: el aviso ya existía (no lo creó esta fila), así que la fila queda resuelta pero sin enlace
        String tx = tx();
        Event existing = event(tx, "PAGADO");
        assertThat(events.insertIfAbsent(existing)).isTrue();
        UUID duplicate = paidQuarantine();
        assertThat(events.registerFromQuarantine(duplicate, tx, 700, "x")).isEqualTo(new Registration(RegisterOutcome.ALREADY_RECORDED, existing.id()));
        assertThat(resolved(duplicate)).isTrue();
        assertThat(registeredEventOf(duplicate)).isNull();
    }

    @Test
    void annulDeletesTheOpenRegisteredNoticeAndReopensItsSourceRow() {
        UUID q = paidQuarantine();
        UUID other = quarantine(Reason.INVALID_FIELDS, List.of("amount"), null, "ANULADO", null, 280);
        receivedAgo(q, Duration.ofDays(30));
        receivedAgo(other, Duration.ofMinutes(1));
        Instant originalReceivedAt = row(q).receivedAt();
        String wrongTx = tx();
        UUID wrong = events.registerFromQuarantine(q, wrongTx, 7000, "Con el id y el importe equivocados").eventId();
        assertThat(listedAmong(q, other)).containsExactly(other);

        assertThat(events.annulRegistered(wrong)).isEqualTo(new Annulment(AnnulOutcome.ANNULLED, q));

        // el aviso ya no existe y la fila vuelve, sin resolver ni enlace, fijada arriba y con su fecha de recepción original
        assertThat(events.byId(wrong)).isEmpty();
        assertThat(events.byTransaction(wrongTx, "PAGADO")).isEmpty();
        assertThat(resolved(q)).isFalse();
        assertThat(registeredEventOf(q)).isNull();
        assertThat(listedAmong(q, other)).containsExactly(q, other);
        assertThat(row(q).receivedAt()).isEqualTo(originalReceivedAt);
        // la clave equivocada (id_transaccion, PAGADO) queda libre: un aviso real posterior de esa transacción se guarda
        assertThat(events.insertIfAbsent(event(wrongTx, "PAGADO"))).isTrue();

        // registrar de nuevo, con otro id y otro importe, crea un aviso nuevo y resuelve la fila
        String rightTx = tx();
        Registration again = events.registerFromQuarantine(q, rightTx, 700, "Corregido");
        assertThat(again.outcome()).isEqualTo(RegisterOutcome.REGISTERED);
        assertThat(again.eventId()).isNotEqualTo(wrong);
        Event fixed = events.byTransaction(rightTx, "PAGADO").orElseThrow();
        assertThat(fixed.id()).isEqualTo(again.eventId());
        assertThat(fixed.amountCents()).isEqualTo(700);
        assertThat(resolved(q)).isTrue();
        assertThat(registeredEventOf(q)).isEqualTo(fixed.id());
    }

    @Test
    void annulIsRefusedForNoticesThatAreLinkedClosedOrNotRegistered() {
        // con pedido: lo vinculó una persona (o la liquidación)
        UUID linkedRow = paidQuarantine();
        UUID linked = registerAsNotice(linkedRow);
        assertThat(events.link(linked, UUID.randomUUID())).isTrue();
        // cerrado: conserva la nota REGISTRADO: pero ya tiene processed_at
        UUID closedRow = paidQuarantine();
        UUID closed = registerAsNotice(closedRow);
        superuser("UPDATE pagoplux_event SET processed_at = now() WHERE id = '" + closed + "'");
        // real del webhook: con identificación y sin la nota de un registro a mano (aunque una fila de cuarentena apuntara a él)
        Event real = event(tx(), "PAGADO");
        assertThat(events.insertIfAbsent(real)).isTrue();
        UUID realRow = paidQuarantine();
        superuser("UPDATE pagoplux_rejected_notice SET resolved_at = now(), registered_event_id = '" + real.id() + "' WHERE id = '" + realRow + "'");

        Object[][] cases = {{linked, linkedRow}, {closed, closedRow}, {real.id(), realRow}};
        for (Object[] c : cases) {
            UUID eventId = (UUID) c[0];
            UUID rowId = (UUID) c[1];
            Event before = events.byId(eventId).orElseThrow();

            assertThat(events.annulRegistered(eventId)).as("aviso %s", eventId).isEqualTo(new Annulment(AnnulOutcome.NOT_ANNULLABLE, null));

            assertThat(events.byId(eventId)).as("aviso %s", eventId).contains(before);
            assertThat(resolved(rowId)).as("fila de %s", eventId).isTrue();
            assertThat(registeredEventOf(rowId)).as("enlace de %s", eventId).isEqualTo(eventId);
        }
    }

    @Test
    void annulOfAnUnknownNoticeIsNotFound() {
        assertThat(events.annulRegistered(UUID.randomUUID())).isEqualTo(new Annulment(AnnulOutcome.NOT_FOUND, null));
    }

    @Test
    void annulWithoutALinkedSourceRowIsRefusedAndKeepsTheNotice() {
        // un aviso REGISTRADO: sin fila enlazada: el que se registró con la imagen anterior a V63, que no guardaba el enlace
        Event orphan = new Event(UUID.randomUUID(), tx(), "PAGADO", 700, null, null, null, null, null, null, now, null, null, PagoPluxEventStore.REGISTERED_PREFIX + "sin enlace");
        assertThat(events.insertIfAbsent(orphan)).isTrue();
        // y una fila resuelta, pero sin enlace (la de aquella imagen), tampoco cuenta como origen
        UUID unlinkedRow = paidQuarantine();
        superuser("UPDATE pagoplux_rejected_notice SET resolved_at = now() WHERE id = '" + unlinkedRow + "'");

        assertThat(events.annulRegistered(orphan.id())).isEqualTo(new Annulment(AnnulOutcome.NO_SOURCE, null));

        assertThat(events.byId(orphan.id())).contains(orphan);
        assertThat(resolved(unlinkedRow)).isTrue();
    }

    @Test
    void annulDoesNotReopenARowResolvedAsAlreadyRecorded() {
        // R7: la fila B de un reintento de la misma transacción se resolvió como ALREADY_RECORDED; anular el aviso que creó A no la reabre
        String tx = tx();
        UUID a = paidQuarantine();
        UUID b = paidQuarantine();
        Registration byA = events.registerFromQuarantine(a, tx, 700, "x");
        Registration byB = events.registerFromQuarantine(b, tx, 700, "x");
        assertThat(byA.outcome()).isEqualTo(RegisterOutcome.REGISTERED);
        assertThat(byB).isEqualTo(new Registration(RegisterOutcome.ALREADY_RECORDED, byA.eventId()));

        assertThat(events.annulRegistered(byA.eventId())).isEqualTo(new Annulment(AnnulOutcome.ANNULLED, a));

        assertThat(resolved(a)).isFalse();
        assertThat(resolved(b)).isTrue();
        assertThat(registeredEventOf(b)).isNull();
        assertThat(events.quarantined(1000)).extracting(Quarantined::id).contains(a).doesNotContain(b);
    }

    /** Sesiones bloqueadas esperando un cerrojo de fila en una sentencia que nombra {@code table}. */
    private long blockedOn(String table) {
        return superuserCount("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query LIKE '%" + table + "%'");
    }

    /** Espera a que {@code n} sesiones estén bloqueadas en una sentencia sobre {@code table} (falla si el plazo vence: así se sabe que la prueba esperó en el cerrojo). */
    private void awaitBlockedOn(String table, int n) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        long blocked = blockedOn(table);
        while (blocked < n && System.nanoTime() < deadline) {
            Thread.sleep(25);
            blocked = blockedOn(table);
        }
        assertThat(blocked).as("sesiones bloqueadas sobre %s", table).isGreaterThanOrEqualTo(n);
    }

    @Test
    void annulAndLinkRaceHasASingleWinner() throws Exception {
        // R6: anular y vincular se serializan en el cerrojo de la fila del aviso. Otra conexión lo sostiene y los dos hilos esperan en él, en
        // un orden fijado por la prueba (el primero en pedirlo lo obtiene primero): gana la anulación o gana el vínculo, nunca los dos.
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (boolean annulFirst : new boolean[] {true, false}) {
                UUID q = paidQuarantine();
                UUID eventId = registerAsNotice(q);
                UUID intent = UUID.randomUUID();
                Future<Annulment> annul;
                Future<Boolean> link;
                try (Connection holder = superuserConnection()) {
                    holder.setAutoCommit(false);
                    holder.createStatement().execute("SELECT 1 FROM pagoplux_event WHERE id = '" + eventId + "' FOR UPDATE");
                    if (annulFirst) {
                        annul = pool.submit(() -> events.annulRegistered(eventId));
                        awaitBlockedOn("pagoplux_event", 1);
                        link = pool.submit(() -> events.link(eventId, intent));
                    } else {
                        link = pool.submit(() -> events.link(eventId, intent));
                        awaitBlockedOn("pagoplux_event", 1);
                        annul = pool.submit(() -> events.annulRegistered(eventId));
                    }
                    awaitBlockedOn("pagoplux_event", 2);
                    holder.commit();
                }

                Annulment annulment = annul.get(30, TimeUnit.SECONDS);
                boolean linked = link.get(30, TimeUnit.SECONDS);

                if (annulFirst) {
                    assertThat(annulment).isEqualTo(new Annulment(AnnulOutcome.ANNULLED, q));
                    assertThat(linked).as("el vínculo sobre un aviso borrado").isFalse();
                    assertThat(events.byId(eventId)).isEmpty();
                    assertThat(resolved(q)).isFalse();
                    assertThat(registeredEventOf(q)).isNull();
                } else {
                    assertThat(linked).isTrue();
                    assertThat(annulment).isEqualTo(new Annulment(AnnulOutcome.NOT_ANNULLABLE, null));
                    assertThat(events.byId(eventId).orElseThrow().intentId()).isEqualTo(intent);
                    assertThat(resolved(q)).isTrue();
                    assertThat(registeredEventOf(q)).isEqualTo(eventId);
                }
                // nunca un aviso con pedido y la fila reabierta, ni el aviso borrado y la fila sin reabrir
                assertThat(events.byId(eventId).isPresent()).as("el aviso sigue ahí (annulFirst=%s)", annulFirst).isNotEqualTo(!resolved(q));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void twoConcurrentAnnulsOfTheSameNoticeAnnulItOnce() throws Exception {
        // R10: los dos esperan en el cerrojo de la fila de origen (el primero que se pide); al soltarlo, el primero borra el aviso y reabre la
        // fila, y el segundo ya no encuentra el aviso. Un solo desenlace, sin dejar nada a medias.
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            UUID q = paidQuarantine();
            UUID eventId = registerAsNotice(q);
            Future<Annulment> a;
            Future<Annulment> b;
            try (Connection holder = superuserConnection()) {
                holder.setAutoCommit(false);
                holder.createStatement().execute("SELECT 1 FROM pagoplux_rejected_notice WHERE id = '" + q + "' FOR UPDATE");
                a = pool.submit(() -> events.annulRegistered(eventId));
                b = pool.submit(() -> events.annulRegistered(eventId));
                awaitBlockedOn("pagoplux_rejected_notice", 2);
                holder.commit();
            }

            List<Annulment> outcomes = List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));

            assertThat(outcomes).containsExactlyInAnyOrder(new Annulment(AnnulOutcome.ANNULLED, q), new Annulment(AnnulOutcome.NOT_FOUND, null));
            assertThat(events.byId(eventId)).isEmpty();
            assertThat(resolved(q)).isFalse();
            assertThat(registeredEventOf(q)).isNull();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void discardQuarantineClosesAnyUnresolvedRowKeepingTheNote() {
        UUID paid = paidQuarantine();
        UUID other = quarantine(Reason.INVALID_FIELDS, List.of("amount"), null, "ANULADO", null, 280);
        UUID noState = quarantine(Reason.NOT_JSON, List.of(), null, null, null, 11);

        for (UUID q : new UUID[] {paid, other, noState}) {
            assertThat(events.discardQuarantine(q, "No corresponde a un cobro real")).as("fila %s", q).isEqualTo(QuarantineDiscard.DISCARDED);

            assertThat(discardNoteOf(q)).isEqualTo("No corresponde a un cobro real");
            assertThat(resolved(q)).isTrue();
            assertThat(registeredEventOf(q)).as("descartar no crea ni enlaza un aviso").isNull();
            assertThat(events.quarantined(1000)).extracting(Quarantined::id).doesNotContain(q);
            // una fila descartada está resuelta: no se registra (R5) ni se descarta otra vez, y la primera nota no se pisa
            assertThat(events.registerFromQuarantine(q, tx(), 700, "x")).isEqualTo(new Registration(RegisterOutcome.NOT_REGISTRABLE, null));
            assertThat(events.discardQuarantine(q, "Otra nota")).isEqualTo(QuarantineDiscard.ALREADY_RESOLVED);
            assertThat(discardNoteOf(q)).isEqualTo("No corresponde a un cobro real");
            // la tabla la conserva
            assertThat(superuserCount("SELECT count(*) FROM pagoplux_rejected_notice WHERE id = '" + q + "'")).isEqualTo(1);
        }
        assertThat(events.discardQuarantine(UUID.randomUUID(), "x")).isEqualTo(QuarantineDiscard.NOT_FOUND);
        // sin nota no se descarta (la fila quedaría resuelta sin rastro de por qué): se rechaza antes de ejecutar SQL y la fila sigue abierta
        UUID open = paidQuarantine();
        assertThatThrownBy(() -> events.discardQuarantine(open, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> events.discardQuarantine(open, "")).isInstanceOf(IllegalArgumentException.class);
        assertThat(resolved(open)).isFalse();
        // nada de esto creó un aviso
        assertThat(superuserCount("SELECT count(*) FROM pagoplux_event WHERE transaction_id LIKE '" + TX_PREFIX + "%'")).isZero();
    }

    @Test
    void twoConcurrentDiscardsOfTheSameRowCloseItOnce() throws Exception {
        // R4: una sola sentencia condicional. Otra conexión sostiene el cerrojo de la fila y los dos descartes esperan en él; al soltarlo, el
        // primero la cierra con su nota y el segundo la encuentra ya resuelta (ALREADY_RESOLVED) sin pisarla.
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            UUID q = paidQuarantine();
            Future<QuarantineDiscard> a;
            Future<QuarantineDiscard> b;
            try (Connection holder = superuserConnection()) {
                holder.setAutoCommit(false);
                holder.createStatement().execute("SELECT 1 FROM pagoplux_rejected_notice WHERE id = '" + q + "' FOR UPDATE");
                a = pool.submit(() -> events.discardQuarantine(q, "primero"));
                awaitBlockedOn("pagoplux_rejected_notice", 1);
                b = pool.submit(() -> events.discardQuarantine(q, "segundo"));
                awaitBlockedOn("pagoplux_rejected_notice", 2);
                holder.commit();
            }

            QuarantineDiscard outcomeA = a.get(30, TimeUnit.SECONDS);
            QuarantineDiscard outcomeB = b.get(30, TimeUnit.SECONDS);

            assertThat(List.of(outcomeA, outcomeB)).containsExactlyInAnyOrder(QuarantineDiscard.DISCARDED, QuarantineDiscard.ALREADY_RESOLVED);
            assertThat(discardNoteOf(q)).isEqualTo(outcomeA == QuarantineDiscard.DISCARDED ? "primero" : "segundo");
            assertThat(resolved(q)).isTrue();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void discardRefusesAnOpenRegisteredNoticeButStillClosesAnOrdinaryOne() {
        // R3: un aviso REGISTRADO: abierto no se descarta (se anula): descartarlo cerraba la clave (id_transaccion, PAGADO) sin cobro aplicado
        UUID q = paidQuarantine();
        UUID registered = registerAsNotice(q);
        Event before = events.byId(registered).orElseThrow();

        assertThat(events.discard(registered, "No corresponde")).isFalse();

        assertThat(events.byId(registered)).contains(before);
        assertThat(before.registeredManually()).isTrue();
        assertThat(resolved(q)).isTrue();
        assertThat(registeredEventOf(q)).isEqualTo(registered);
        // uno corriente de la bandeja se descarta como siempre
        Event ordinary = event(tx(), "PAGADO");
        assertThat(events.insertIfAbsent(ordinary)).isTrue();
        assertThat(events.discard(ordinary.id(), "No corresponde")).isTrue();
        assertThat(events.byId(ordinary.id()).orElseThrow().note()).isEqualTo(PagoPluxEventStore.DISCARDED_PREFIX + "No corresponde");
    }

    @Test
    void linkReturnsFalseForAMissingNotice() {
        Event e = event(tx(), "PAGADO");
        assertThat(events.insertIfAbsent(e)).isTrue();
        UUID intent = UUID.randomUUID();

        assertThat(events.link(e.id(), intent)).isTrue();
        assertThat(events.byId(e.id()).orElseThrow().intentId()).isEqualTo(intent);
        // el aviso ya no existe (p. ej. se anuló mientras tanto): el vínculo no afecta ninguna fila
        assertThat(events.link(UUID.randomUUID(), intent)).isFalse();
    }

    private Connection superuserConnection() throws SQLException {
        return DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"));
    }

    /**
     * Espera (a lo sumo unos segundos) a que {@code n} sesiones estén bloqueadas en un {@code FOR UPDATE} de la cuarentena y falla si el
     * plazo vence sin que lo estén: sin esa comprobación la prueba seguiría sin haber probado la espera en el mismo cerrojo.
     */
    private void awaitBlockedOnTheRow(int n) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        long blocked = blockedOnTheRow();
        while (blocked < n && System.nanoTime() < deadline) {
            Thread.sleep(25);
            blocked = blockedOnTheRow();
        }
        assertThat(blocked).as("sesiones bloqueadas en el FOR UPDATE de la fila").isGreaterThanOrEqualTo(n);
    }

    private long blockedOnTheRow() {
        return superuserCount("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query LIKE '%pagoplux_rejected_notice%FOR UPDATE%'");
    }

    private Event notice(String state, Instant receivedAt) {
        return new Event(UUID.randomUUID(), tx(), state, 2500, "hash-id", null, null, null, null, null, receivedAt, null, null, null);
    }

    private Intent intent(String status) {
        Instant created = now.minus(Duration.ofMinutes(5));
        Intent i = new Intent(UUID.randomUUID(), t.tenantId(), t.adminUserId(), "PLAN", "BASIC:MONTHLY", 700, 700, 0, "Plan Básico", "hash-id", status, null, null,
                created.plus(Duration.ofHours(2)), null, null, created, created, null);
        intents.insert(i);
        return i;
    }
}
