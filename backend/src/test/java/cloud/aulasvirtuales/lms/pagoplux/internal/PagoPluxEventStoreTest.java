package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Event;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.OtherState;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Quarantined;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Reason;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.Intent;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
