package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import static cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.MANUAL_REVIEW_PREFIX;
import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.PaidIntent;
import cloud.aulasvirtuales.lms.pagoplux.internal.EcuadorId;
import cloud.aulasvirtuales.lms.pagoplux.internal.IdentificationHasher;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Event;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Reason;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.Intent;
import cloud.aulasvirtuales.lms.pagoplux.internal.SettlementService;
import cloud.aulasvirtuales.lms.pagoplux.internal.TransactionIds;
import cloud.aulasvirtuales.lms.pagoplux.internal.WebhookService;
import cloud.aulasvirtuales.lms.support.FakePagoPlux;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.RecordingPurposeHandler;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * Bandeja de revisión de PagoPlux del portal (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §8): avisos sin casar y pedidos
 * en {@code REVIEW} sin datos personales; vincular (revalida el monto y liquida), descartar con nota y liberar la transacción de un pedido
 * que la tomó de otro pagador. Todo auditado y solo para el superadministrador. Los pedidos son de la institución {@link #t} (caen con
 * ella); los avisos son globales y se borran por el prefijo de su {@code id_transaccion}.
 */
class PlatformPagoPluxInboxControllerTest extends BillingTestSupport {

    private static final String URI = "/api/platform/pagoplux/inbox";
    private static final String TX_PREFIX = "inbox-test-";
    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss");
    private static final ZoneId GUAYAQUIL = ZoneId.of("America/Guayaquil");

    @Autowired SettlementService settlement;
    @Autowired WebhookService webhook;
    @Autowired PaymentIntentStore intents;
    @Autowired PagoPluxEventStore events;
    @Autowired IdentificationHasher hasher;
    @Autowired RecordingPurposeHandler handler;

    /** La identificación del pagador de esta prueba (diez dígitos al azar: los candidatos se buscan en una tabla global). */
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

    // ------------------------------------------------------------------ utilidades

    private static String tx() { return TX_PREFIX + UUID.randomUUID(); }

    private String payerHash() { return hasher.hash(EcuadorId.normalize(payerId)); }

    private Intent intent(String status) { return intent(status, 700, payerHash(), null); }

    private Intent intent(String status, int amountCents, String hash, String transactionId) {
        Instant created = Instant.now().minus(Duration.ofMinutes(5)).truncatedTo(ChronoUnit.MICROS);
        Intent i = new Intent(UUID.randomUUID(), t.tenantId(), t.adminUserId(), "PLAN", "BASIC:MONTHLY", amountCents, amountCents, 0, "Plan Básico", hash, status,
                transactionId, null, created.plus(Duration.ofHours(2)), null, null, created, created, null);
        intents.insert(i);
        return i;
    }

    private Intent reload(Intent i) { return intents.byId(i.id()).orElseThrow(); }

    private Event event(String tx) { return events.byTransaction(tx, "PAGADO").orElseThrow(); }

    /** Aviso {@code PAGADO} de 7,00 de este pagador por el webhook real. */
    private int paidNotice(String tx) {
        String fecha = LocalDateTime.now(GUAYAQUIL).format(FECHA);
        byte[] body = FakePagoPlux.body(tx, "PAGADO", 7.00, payerId, fecha).getBytes(StandardCharsets.UTF_8);
        return webhook.handle(Map.of("authorization", FakePagoPlux.basic(FakePagoPlux.CLIENT_ID, FakePagoPlux.CLIENT_SECRET)), body);
    }

    /** Un aviso pagado sin casar: dos pedidos iguales del mismo pagador lo vuelven ambiguo. Devuelve el primero de ellos. */
    private Intent ambiguousNotice(String tx) {
        Intent a = intent("PENDING");
        intent("PENDING");
        assertThat(paidNotice(tx)).isEqualTo(200);
        assertThat(event(tx).intentId()).isNull();
        return a;
    }

    private List<PaidIntent> fulfilledFor(String tx) { return handler.fulfilled().stream().filter(p -> p.transactionId().equals(tx)).toList(); }

    private MvcTestResult link(UUID eventId, UUID intentId) {
        return platformPost(URI + "/events/" + eventId + "/link", "{\"intentId\":\"" + intentId + "\"}");
    }

    private MvcTestResult discard(UUID eventId, String note) {
        return platformPost(URI + "/events/" + eventId + "/discard", note == null ? "{}" : "{\"note\":\"" + note + "\"}");
    }

    private MvcTestResult release(UUID intentId) { return platformPost(URI + "/intents/" + intentId + "/release", "{}"); }

    /** Detalle de las auditorías de esa acción que mencionan el id. */
    private List<String> audits(String action, UUID id) {
        return jdbcAudits(action, id.toString());
    }

    private List<String> jdbcAudits(String action, String fragment) {
        return org.springframework.jdbc.core.simple.JdbcClient.create(dataSource)
                .sql("SELECT detail FROM platform_audit WHERE action = :a AND detail LIKE :f ORDER BY at")
                .param("a", action).param("f", "%" + fragment + "%").query(String.class).list();
    }

    /** Un aviso guardado directamente (sin el webhook) con el estado y la hora de recepción dados; {@code intentId}, si no es nulo, lo casa con ese pedido. */
    private Event storedNotice(String state, Instant receivedAt, UUID intentId) {
        Event e = new Event(UUID.randomUUID(), tx(), state, 700, payerHash(), "VISA", "CREDITO", "TARJETA", "VOUCHER-SECRET", receivedAt, receivedAt, null, null, null);
        assertThat(events.insertIfAbsent(e)).isTrue();
        if (intentId != null) events.link(e.id(), intentId);
        return e;
    }

    /**
     * Una fila de cuarentena con la hora de recepción dada (la columna la pone la base: se corrige por SQL). Su estado es {@code ANULADO}: no
     * es {@code PAGADO}, así que la lista la ordena por fecha como a cualquier otra y no va fijada arriba (R7).
     */
    private UUID quarantineRow(Instant receivedAt) { return quarantineRow(receivedAt, "ANULADO"); }

    private UUID quarantineRow(Instant receivedAt, String state) {
        UUID id = events.quarantine(Reason.INVALID_FIELDS, List.of("amount"), tx(), state, 700, 300);
        quarantined.add(id);
        superuser("UPDATE pagoplux_rejected_notice SET received_at = '" + receivedAt + "' WHERE id = '" + id + "'");
        return id;
    }

    /**
     * {@code count} filas de cuarentena de ese estado de un solo golpe (una sentencia: no hay que insertar y corregir una a una), la primera
     * recibida un segundo antes de {@code newest} y cada siguiente un segundo antes que la anterior. Devuelve los ids del más reciente al más antiguo.
     */
    private List<UUID> bulkQuarantine(int count, Instant newest, String state) {
        List<UUID> ids = new ArrayList<>();
        List<String> tuples = new ArrayList<>();
        for (int n = 0; n < count; n++) {
            UUID id = UUID.randomUUID();
            ids.add(id);
            tuples.add("('%s', '%s', 'INVALID_FIELDS', 'amount', '%s', '%s', 700, 300)".formatted(id, newest.minusSeconds(n + 1L), tx(), state));
        }
        quarantined.addAll(ids);
        superuser("INSERT INTO pagoplux_rejected_notice (id, received_at, reason, failing_fields, transaction_id, state, amount_cents, body_size) VALUES "
                + String.join(", ", tuples));
        return ids;
    }

    /** La fila de «Avisos con otro estado» con ese id (exactamente una). */
    private static Map<String, Object> otherState(MvcTestResult r, UUID id) {
        List<Map<String, Object>> rows = TenantApi.json(r, "$.otherStates[?(@.id=='" + id + "')]");
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    private static List<String> otherStateIds(MvcTestResult r) { return TenantApi.json(r, "$.otherStates[*].id"); }

    // ------------------------------------------------------------------ pruebas

    @Test
    void inboxListsUnmatchedEventsAndReviewIntents() {
        String tx = tx();
        ambiguousNotice(tx);
        Event e = event(tx);
        Intent review = intent("REVIEW", 900, payerHash(), null);
        superuser("UPDATE payment_intent SET note = 'BILLING_STATE' WHERE id = '" + review.id() + "'");

        MvcTestResult r = platformGet(URI);

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String ev = "$.events[?(@.id=='" + e.id() + "')]";
        assertThat(TenantApi.<List<String>>json(r, ev + ".transactionId")).containsExactly(tx);
        assertThat(TenantApi.<List<String>>json(r, ev + ".state")).containsExactly("PAGADO");
        assertThat(TenantApi.<List<Integer>>json(r, ev + ".amountCents")).containsExactly(700);
        assertThat(TenantApi.<List<String>>json(r, ev + ".cardIssuer")).containsExactly("VISA");
        assertThat(TenantApi.<List<String>>json(r, ev + ".tipoPago")).containsExactly("TARJETA");
        assertThat(TenantApi.<List<String>>json(r, ev + ".receivedAt")).hasSize(1).allMatch(s -> s != null);
        String in = "$.intents[?(@.id=='" + review.id() + "')]";
        assertThat(TenantApi.<List<String>>json(r, in + ".tenantId")).containsExactly(t.tenantId().toString());
        assertThat(TenantApi.<List<String>>json(r, in + ".tenantSlug")).containsExactly(t.slug());
        assertThat(TenantApi.<List<String>>json(r, in + ".purpose")).containsExactly("PLAN");
        assertThat(TenantApi.<List<String>>json(r, in + ".purposeRef")).containsExactly("BASIC:MONTHLY");
        assertThat(TenantApi.<List<Integer>>json(r, in + ".amountCents")).containsExactly(900);
        assertThat(TenantApi.<List<String>>json(r, in + ".status")).containsExactly("REVIEW");
        assertThat(TenantApi.<List<String>>json(r, in + ".note")).containsExactly("BILLING_STATE");
        // ningún dato personal: ni el nombre ni la identificación del pagador, ni sus hashes
        String body = TenantApi.body(r);
        assertThat(body).doesNotContain(FakePagoPlux.CLIENT_NAME).doesNotContain(payerId).doesNotContain(payerHash())
                .doesNotContain("clientIdHash").doesNotContain("payerIdHash").doesNotContain("clientName").doesNotContain("payerUserId")
                .doesNotContain(t.adminUserId().toString());
        // acotada
        assertThat(TenantApi.<List<Object>>json(r, "$.events").size()).isLessThanOrEqualTo(100);
        assertThat(TenantApi.<List<Object>>json(r, "$.intents").size()).isLessThanOrEqualTo(100);
    }

    @Test
    void linkSettlesWhenAmountMatches() {
        String tx = tx();
        Intent a = ambiguousNotice(tx);
        Event e = event(tx);

        MvcTestResult r = link(e.id(), a.id());

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.status")).isEqualTo("PAID");
        assertThat(TenantApi.<String>json(r, "$.intentId")).isEqualTo(a.id().toString());
        assertThat(reload(a).status()).isEqualTo("PAID");
        assertThat(event(tx).intentId()).isEqualTo(a.id());
        assertThat(fulfilledFor(tx)).hasSize(1);
        // ya no está en la bandeja
        assertThat(TenantApi.body(platformGet(URI))).doesNotContain(e.id().toString());
        // auditado con ids, sin montos
        assertThat(audits("pagoplux.inbox.link", e.id())).singleElement().satisfies(d -> assertThat(d).contains(a.id().toString()).doesNotContain("700"));
        // ids desconocidos: 404
        assertThat(link(UUID.randomUUID(), a.id()).getResponse().getStatus()).isEqualTo(404);
        assertThat(link(e.id(), UUID.randomUUID()).getResponse().getStatus()).isEqualTo(404);
        // sin intentId: 422
        assertThat(platformPost(URI + "/events/" + e.id() + "/link", "{}").getResponse().getStatus()).isEqualTo(422);
        assertThat(fulfilledFor(tx)).hasSize(1);
    }

    @Test
    void linkRejectedOnAmountMismatch() {
        String tx = tx();
        ambiguousNotice(tx);
        Event e = event(tx);
        Intent cheaper = intent("REVIEW", 500, payerHash(), null);

        MvcTestResult r = link(e.id(), cheaper.id());

        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(reload(cheaper).status()).isEqualTo("REVIEW");
        assertThat(reload(cheaper).transactionId()).isNull();
        assertThat(event(tx).intentId()).isNull();
        assertThat(event(tx).processedAt()).isNull();
        assertThat(fulfilledFor(tx)).isEmpty();
        assertThat(audits("pagoplux.inbox.link", e.id())).isEmpty();
    }

    @Test
    void discardRecordsNoteAndAudit() {
        String tx = tx();
        ambiguousNotice(tx);
        Event e = event(tx);
        String note = "Cobro de prueba devuelto por el procesador";

        assertThat(discard(e.id(), null).getResponse().getStatus()).isEqualTo(422);
        assertThat(discard(e.id(), "   ").getResponse().getStatus()).isEqualTo(422);
        assertThat(discard(e.id(), "x".repeat(501)).getResponse().getStatus()).isEqualTo(422);
        assertThat(event(tx).processedAt()).isNull();

        MvcTestResult r = discard(e.id(), note);

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        Event closed = event(tx);
        assertThat(closed.processedAt()).isNotNull();
        assertThat(closed.note()).contains(note);
        assertThat(closed.intentId()).isNull();
        assertThat(TenantApi.body(platformGet(URI))).doesNotContain(e.id().toString());
        assertThat(fulfilledFor(tx)).isEmpty();
        // auditado con el id, sin el texto de la nota
        assertThat(audits("pagoplux.inbox.discard", e.id())).singleElement().satisfies(d -> assertThat(d).doesNotContain(note));
        assertThat(discard(UUID.randomUUID(), note).getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void discardRefusesALinkedSettledEvent() {
        Intent i = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), i.id(), tx);
        assertThat(paidNotice(tx)).isEqualTo(200);
        assertThat(reload(i).status()).isEqualTo("PAID");
        Event e = event(tx);

        assertThat(discard(e.id(), "No corresponde").getResponse().getStatus()).isEqualTo(409);

        assertThat(event(tx).note()).isNull();
        assertThat(audits("pagoplux.inbox.discard", e.id())).isEmpty();
    }

    @Test
    void discardLeavesAClosedReviewNoticeUntouched() {
        // el aviso de un reclamo ajeno quedó cerrado y casado con el pedido en revisión: descartarlo pisaría ese desenlace
        Intent b = intent("PENDING", 700, hasher.hash("0999999999"), null);
        String tx = tx();
        settlement.claim(t.tenantId(), b.id(), tx);
        assertThat(paidNotice(tx)).isEqualTo(200);
        assertThat(reload(b).status()).isEqualTo("REVIEW");
        Event e = event(tx);
        String outcome = e.note();
        assertThat(outcome).startsWith("REVIEW");

        assertThat(discard(e.id(), "No corresponde").getResponse().getStatus()).isEqualTo(409);

        Event after = event(tx);
        assertThat(after.note()).isEqualTo(outcome);
        assertThat(after.processedAt()).isEqualTo(e.processedAt());
        assertThat(after.intentId()).isEqualTo(b.id());
        assertThat(audits("pagoplux.inbox.discard", e.id())).isEmpty();
        // y liberarlo sigue devolviéndolo a la bandeja
        assertThat(release(b.id()).getResponse().getStatus()).isEqualTo(200);
        assertThat(event(tx).processedAt()).isNull();
    }

    @Test
    void releaseReopensOnlyThePaidNotice() {
        Intent b = intent("PENDING", 700, hasher.hash("0999999999"), null);
        String tx = tx();
        settlement.claim(t.tenantId(), b.id(), tx);
        assertThat(paidNotice(tx)).isEqualTo(200);
        // un aviso de otro estado de la misma transacción: se casa con su dueño como constancia y se cierra sin liquidar
        String fecha = LocalDateTime.now(GUAYAQUIL).format(FECHA);
        byte[] cancelled = FakePagoPlux.body(tx, "ANULADO", 7.00, payerId, fecha).getBytes(StandardCharsets.UTF_8);
        assertThat(webhook.handle(Map.of("authorization", FakePagoPlux.basic(FakePagoPlux.CLIENT_ID, FakePagoPlux.CLIENT_SECRET)), cancelled)).isEqualTo(200);
        Event other = events.byTransaction(tx, "ANULADO").orElseThrow();
        assertThat(other.intentId()).isEqualTo(b.id());
        assertThat(other.processedAt()).isNotNull();

        assertThat(release(b.id()).getResponse().getStatus()).isEqualTo(200);

        assertThat(event(tx).processedAt()).isNull();
        assertThat(event(tx).intentId()).isNull();
        Event still = events.byTransaction(tx, "ANULADO").orElseThrow();
        assertThat(still.processedAt()).isEqualTo(other.processedAt());
        assertThat(still.intentId()).isEqualTo(b.id());
        // no vuelve a «Avisos sin casar» (ni a ninguna otra lista de trabajo)...
        MvcTestResult after = platformGet(URI);
        assertThat(TenantApi.<List<String>>json(after, "$.events[*].id")).doesNotContain(other.id().toString());
        // ...pero sí consta en «Avisos con otro estado», que lista todo aviso que no es PAGADO, cerrado o no, con el estado de su pedido
        assertThat(otherState(after, other.id())).containsEntry("kind", "EVENT").containsEntry("state", "ANULADO").containsEntry("intentStatus", "REVIEW");
    }

    @Test
    void inboxOffersTheLinkableCandidatesOfEachUnmatchedNotice() {
        String tx = tx();
        Intent a = ambiguousNotice(tx);   // dos PENDING de 7,00 del mismo pagador
        Intent otherPayer = intent("EXPIRED", 700, hasher.hash("0999999999"), null);
        Intent review = intent("REVIEW", 700, payerHash(), null);
        Intent otherAmount = intent("PENDING", 900, payerHash(), null);
        Intent otherTx = intent("CLAIMED", 700, payerHash(), tx());
        Event e = event(tx);

        MvcTestResult r = platformGet(URI);

        String cands = "$.events[?(@.id=='" + e.id() + "')].candidates[*]";
        List<String> ids = TenantApi.json(r, cands + ".id");
        assertThat(ids).contains(a.id().toString(), otherPayer.id().toString(), review.id().toString())
                .doesNotContain(otherAmount.id().toString(), otherTx.id().toString());
        assertThat(ids.size()).isLessThanOrEqualTo(20);
        String one = "$.events[?(@.id=='" + e.id() + "')].candidates[?(@.id=='" + a.id() + "')]";
        assertThat(TenantApi.<List<String>>json(r, one + ".tenantSlug")).containsExactly(t.slug());
        assertThat(TenantApi.<List<String>>json(r, one + ".tenantId")).containsExactly(t.tenantId().toString());
        assertThat(TenantApi.<List<String>>json(r, one + ".purpose")).containsExactly("PLAN");
        assertThat(TenantApi.<List<String>>json(r, one + ".purposeRef")).containsExactly("BASIC:MONTHLY");
        assertThat(TenantApi.<List<Integer>>json(r, one + ".amountCents")).containsExactly(700);
        assertThat(TenantApi.<List<String>>json(r, one + ".status")).containsExactly("PENDING");
        assertThat(TenantApi.<List<String>>json(r, one + ".createdAt")).hasSize(1);
        // ningún dato del pagador en los candidatos
        assertThat(TenantApi.body(r)).doesNotContain(payerHash()).doesNotContain("payerIdHash").doesNotContain("payerUserId");

        // el candidato de otro pagador se vincula desde la bandeja: la identificación la decide el superadministrador
        assertThat(link(e.id(), otherPayer.id()).getResponse().getStatus()).isEqualTo(200);
        assertThat(reload(otherPayer).status()).isEqualTo("PAID");
    }

    @Test
    void inboxListsStuckClaimedAndSettlingIntentsReadOnly() {
        Instant created = Instant.now().minus(Duration.ofHours(2)).truncatedTo(ChronoUnit.MICROS);
        Intent claimed = new Intent(UUID.randomUUID(), t.tenantId(), t.adminUserId(), "PLAN", "BASIC:MONTHLY", 700, 700, 0, "Plan Básico", payerHash(), "CLAIMED",
                tx(), null, created.plus(Duration.ofHours(2)), Instant.now().minus(Duration.ofMinutes(20)), null, created, created, null);
        Intent settling = new Intent(UUID.randomUUID(), t.tenantId(), t.adminUserId(), "PLAN", "BASIC:MONTHLY", 700, 700, 0, "Plan Básico", payerHash(), "SETTLING",
                tx(), null, created.plus(Duration.ofHours(2)), Instant.now().minus(Duration.ofMinutes(40)), null, created, Instant.now(), "java.lang.IllegalStateException");
        Intent fresh = new Intent(UUID.randomUUID(), t.tenantId(), t.adminUserId(), "PLAN", "BASIC:MONTHLY", 700, 700, 0, "Plan Básico", payerHash(), "CLAIMED",
                tx(), null, created.plus(Duration.ofHours(2)), Instant.now().minus(Duration.ofMinutes(1)), null, created, created, null);
        for (Intent i : List.of(claimed, settling, fresh)) intents.insert(i);

        MvcTestResult r = platformGet(URI);

        List<String> stuck = TenantApi.json(r, "$.stuck[*].id");
        assertThat(stuck).contains(claimed.id().toString(), settling.id().toString()).doesNotContain(fresh.id().toString());
        String s = "$.stuck[?(@.id=='" + settling.id() + "')]";
        assertThat(TenantApi.<List<String>>json(r, s + ".status")).containsExactly("SETTLING");
        assertThat(TenantApi.<List<String>>json(r, s + ".tenantSlug")).containsExactly(t.slug());
        assertThat(TenantApi.<List<String>>json(r, s + ".note")).containsExactly("java.lang.IllegalStateException");
        assertThat(TenantApi.<List<String>>json(r, s + ".since")).hasSize(1);
        assertThat(TenantApi.<List<Object>>json(r, "$.stuck").size()).isLessThanOrEqualTo(100);
        assertThat(TenantApi.body(r)).doesNotContain(payerHash());
    }

    /**
     * Reclamo ajeno (Task 7): otro pedido B reclamó la transacción T del pagador real A. El aviso de T casa con B, la identificación no
     * coincide y B queda en revisión con el aviso cerrado: hoy no se puede vincular a A. Liberar B devuelve el aviso a la bandeja y A se
     * liquida desde ella, una sola vez.
     */
    @Test
    void releaseReopensTheNoticeAndAllowsRelinking() {
        Intent a = intent("PENDING");   // el pagador real
        Intent b = intent("PENDING", 700, hasher.hash("0999999999"), null);   // otro pagador
        String tx = tx();
        settlement.claim(t.tenantId(), b.id(), tx);
        assertThat(paidNotice(tx)).isEqualTo(200);
        assertThat(reload(b).status()).isEqualTo("REVIEW");
        assertThat(reload(b).transactionId()).isEqualTo(tx);
        Event e = event(tx);
        assertThat(e.intentId()).isEqualTo(b.id());
        assertThat(e.processedAt()).isNotNull();
        assertThat(link(e.id(), a.id()).getResponse().getStatus()).isEqualTo(409);   // el aviso es de B
        assertThat(TenantApi.body(platformGet(URI))).doesNotContain(e.id().toString());

        MvcTestResult r = release(b.id());

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        Intent released = reload(b);
        assertThat(released.status()).isEqualTo("REVIEW");
        assertThat(released.transactionId()).isNull();
        assertThat(released.note()).isEqualTo("RELEASED");
        Event reopened = event(tx);
        assertThat(reopened.processedAt()).isNull();
        assertThat(reopened.intentId()).isNull();
        assertThat(TenantApi.<List<String>>json(platformGet(URI), "$.events[?(@.id=='" + e.id() + "')].transactionId")).containsExactly(tx);
        assertThat(audits("pagoplux.inbox.release", b.id())).hasSize(1);
        // liberar dos veces: ya no tiene transacción
        assertThat(release(b.id()).getResponse().getStatus()).isEqualTo(409);

        MvcTestResult linked = link(e.id(), a.id());

        assertThat(linked.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(linked, "$.status")).isEqualTo("PAID");
        assertThat(reload(a).status()).isEqualTo("PAID");
        assertThat(reload(a).transactionId()).isEqualTo(tx);
        assertThat(reload(b).status()).isEqualTo("REVIEW");
        assertThat(fulfilledFor(tx)).extracting(PaidIntent::intentId).containsExactly(a.id());
    }

    @Test
    void releaseRefusesSettlingOrPaid() {
        Intent paid = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), paid.id(), tx);
        assertThat(paidNotice(tx)).isEqualTo(200);
        assertThat(reload(paid).status()).isEqualTo("PAID");
        String settlingTx = tx();
        Intent settling = intent("SETTLING", 700, payerHash(), settlingTx);
        Intent reviewWithoutTx = intent("REVIEW", 700, payerHash(), null);

        assertThat(release(paid.id()).getResponse().getStatus()).isEqualTo(409);
        assertThat(release(settling.id()).getResponse().getStatus()).isEqualTo(409);
        assertThat(release(reviewWithoutTx.id()).getResponse().getStatus()).isEqualTo(409);
        assertThat(release(UUID.randomUUID()).getResponse().getStatus()).isEqualTo(404);

        assertThat(reload(paid).status()).isEqualTo("PAID");
        assertThat(reload(paid).transactionId()).isEqualTo(tx);
        assertThat(event(tx).intentId()).isEqualTo(paid.id());
        assertThat(event(tx).processedAt()).isNotNull();
        assertThat(reload(settling).status()).isEqualTo("SETTLING");
        assertThat(reload(settling).transactionId()).isEqualTo(settlingTx);
        assertThat(audits("pagoplux.inbox.release", paid.id())).isEmpty();
    }

    // ---- «Avisos con otro estado» (ola 1, R2): avisos con state distinto de PAGADO de los últimos 14 días y la cuarentena, solo lectura

    @Test
    void otherStatesListsNonPaidNoticesAndQuarantineNewestFirstCapped100() {
        Instant base = Instant.now().truncatedTo(ChronoUnit.MICROS);
        List<UUID> mine = new ArrayList<>();   // los de la prueba, del más reciente al más antiguo: avisos y cuarentena intercalados
        for (int n = 0; n < 60; n++) {
            mine.add(storedNotice(n % 2 == 0 ? "ANULADO" : "RECHAZADO", base.minusSeconds(2L * n + 1), null).id());
            mine.add(quarantineRow(base.minusSeconds(2L * n + 2)));
        }

        MvcTestResult r = platformGet(URI);

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        List<String> ids = otherStateIds(r);
        assertThat(ids).hasSize(100);   // 120 filas: el tope de la lista
        List<Instant> times = TenantApi.<List<String>>json(r, "$.otherStates[*].receivedAt").stream().map(Instant::parse).toList();
        assertThat(times).isSortedAccordingTo(Comparator.reverseOrder());
        // lo que se ve de la prueba son sus más recientes y en su orden: ningún aviso ajeno los desordena ni se salta uno
        List<String> mineIds = mine.stream().map(UUID::toString).toList();
        List<String> seen = ids.stream().filter(mineIds::contains).toList();
        assertThat(seen).isNotEmpty().isEqualTo(mineIds.subList(0, seen.size()));
        assertThat(TenantApi.<List<String>>json(r, "$.otherStates[?(@.kind=='EVENT')].id")).isNotEmpty();
        assertThat(TenantApi.<List<String>>json(r, "$.otherStates[?(@.kind=='QUARANTINE')].id")).isNotEmpty();

        // un aviso guardado: sin motivo ni campos y sin pedido
        Map<String, Object> notice = otherState(r, mine.get(0));
        assertThat(notice).containsEntry("kind", "EVENT").containsEntry("state", "ANULADO").containsEntry("amountCents", 700).containsEntry("intentPaid", false);
        assertThat(notice.get("transactionId")).asString().startsWith(TX_PREFIX);
        assertThat(notice.get("receivedAt")).isNotNull();
        assertThat(notice.get("reason")).isNull();
        assertThat(notice.get("failingFields")).isNull();
        assertThat(notice.get("intentStatus")).isNull();
        // una fila de cuarentena: el motivo (código fijo) y los nombres de los campos que fallan
        Map<String, Object> rejected = otherState(r, mine.get(1));
        assertThat(rejected).containsEntry("kind", "QUARANTINE").containsEntry("reason", "INVALID_FIELDS").containsEntry("failingFields", List.of("amount"))
                .containsEntry("state", "ANULADO").containsEntry("amountCents", 700).containsEntry("intentPaid", false);
        assertThat(rejected.get("transactionId")).asString().startsWith(TX_PREFIX);
        assertThat(rejected.get("intentStatus")).isNull();
    }

    @Test
    void itFlagsNoticesWhoseIntentIsPaidOrSettling() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Intent paid = intent("PAID");
        Intent settling = intent("SETTLING");
        Intent pending = intent("PENDING");
        Intent review = intent("REVIEW");
        Event onPaid = storedNotice("ANULADO", now.minusSeconds(1), paid.id());
        Event onSettling = storedNotice("RECHAZADO", now.minusSeconds(2), settling.id());
        Event onPending = storedNotice("ANULADO", now.minusSeconds(3), pending.id());
        Event onReview = storedNotice("ANULADO", now.minusSeconds(4), review.id());
        Event unlinked = storedNotice("ANULADO", now.minusSeconds(5), null);
        Event dangling = storedNotice("ANULADO", now.minusSeconds(6), UUID.randomUUID());   // el pedido ya no existe
        UUID quarantine = quarantineRow(now.minusSeconds(7));

        MvcTestResult r = platformGet(URI);

        assertThat(otherState(r, onPaid.id())).containsEntry("intentStatus", "PAID").containsEntry("intentPaid", true);
        assertThat(otherState(r, onSettling.id())).containsEntry("intentStatus", "SETTLING").containsEntry("intentPaid", true);
        assertThat(otherState(r, onPending.id())).containsEntry("intentStatus", "PENDING").containsEntry("intentPaid", false);
        assertThat(otherState(r, onReview.id())).containsEntry("intentStatus", "REVIEW").containsEntry("intentPaid", false);
        assertThat(otherState(r, unlinked.id()).get("intentStatus")).isNull();
        assertThat(otherState(r, unlinked.id())).containsEntry("intentPaid", false);
        assertThat(otherState(r, dangling.id()).get("intentStatus")).isNull();
        assertThat(otherState(r, dangling.id())).containsEntry("intentPaid", false);
        assertThat(otherState(r, quarantine)).containsEntry("intentPaid", false);
        // solo lectura: ninguna lista cambia el pedido ni el aviso
        assertThat(reload(paid).status()).isEqualTo("PAID");
        assertThat(reload(settling).status()).isEqualTo("SETTLING");
    }

    @Test
    void itExcludesPaidNoticesAndStoredNoticesOlderThan14DaysButKeepsOldQuarantine() {
        // la ventana de 14 días es de los avisos guardados; la cuarentena no se ventanea: PagoPlux recibió 200 y no reintenta, y esa fila es
        // el único rastro de un aviso que no se aplicó (no hay forma de descartarla)
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Event paid = storedNotice("PAGADO", now.minusSeconds(1), null);
        Event recent = storedNotice("ANULADO", now.minusSeconds(2), null);
        Event thirteenDays = storedNotice("RECHAZADO", now.minus(Duration.ofDays(13)), null);
        Event fifteenDays = storedNotice("ANULADO", now.minus(Duration.ofDays(15)), null);
        UUID quarantineRecent = quarantineRow(now.minusSeconds(3));
        UUID quarantineThirteenDays = quarantineRow(now.minus(Duration.ofDays(13)));
        UUID quarantineFifteenDays = quarantineRow(now.minus(Duration.ofDays(15)));
        UUID quarantineSixtyDays = quarantineRow(now.minus(Duration.ofDays(60)));

        List<String> ids = otherStateIds(platformGet(URI));

        assertThat(ids).contains(recent.id().toString(), thirteenDays.id().toString(), quarantineRecent.toString(), quarantineThirteenDays.toString(),
                quarantineFifteenDays.toString(), quarantineSixtyDays.toString());
        assertThat(ids).doesNotContain(paid.id().toString(), fifteenDays.id().toString());
        // siguen en su sitio, del más reciente al más antiguo: lo viejo no se cuela delante de lo nuevo
        assertThat(ids.indexOf(thirteenDays.id().toString())).isLessThan(ids.indexOf(quarantineFifteenDays.toString()));
        assertThat(ids.indexOf(quarantineFifteenDays.toString())).isLessThan(ids.indexOf(quarantineSixtyDays.toString()));
    }

    @Test
    void oldQuarantineNeverDisplacesNewerRowsWhenTheListIsFull() {
        Instant base = Instant.now().truncatedTo(ChronoUnit.MICROS);
        List<UUID> newer = new ArrayList<>();
        for (int n = 0; n < 100; n++) newer.add(n % 2 == 0 ? storedNotice("ANULADO", base.minusSeconds(n + 1), null).id() : quarantineRow(base.minusSeconds(n + 1)));
        UUID old = quarantineRow(base.minus(Duration.ofDays(60)));

        List<String> ids = otherStateIds(platformGet(URI));

        // 100 filas más nuevas llenan la lista: la cuarentena de hace 60 días queda fuera, no desplaza a ninguna
        assertThat(ids).hasSize(100).doesNotContain(old.toString());
        List<String> newerIds = newer.stream().map(UUID::toString).toList();
        List<String> seen = ids.stream().filter(newerIds::contains).toList();
        assertThat(seen).isNotEmpty().isEqualTo(newerIds.subList(0, seen.size()));
    }

    // ---- M6 (ola 2, R7 y R8): la cuarentena PAGADO sin resolver va fijada arriba; la resuelta sale de la lista

    @Test
    void pinnedPaidQuarantineSurvivesTheCapAndComesFirst() {
        // 150 filas de cuarentena y la PAGADO es la más antigua: sin fijarla, el tope de 100 la dejaría fuera y el dinero recibido que nunca
        // se aplicó dejaría de verse justo cuando más basura llega
        Instant base = Instant.now().truncatedTo(ChronoUnit.MICROS);
        UUID pinned = quarantineRow(base.minus(Duration.ofDays(60)), "PAGADO");
        List<UUID> others = bulkQuarantine(149, base, "ANULADO");

        MvcTestResult r = platformGet(URI);

        List<String> ids = otherStateIds(r);
        assertThat(ids).hasSize(100);   // 150 filas: el tope de la lista no cambia
        assertThat(ids.get(0)).isEqualTo(pinned.toString());
        assertThat(otherState(r, pinned)).containsEntry("kind", "QUARANTINE").containsEntry("state", "PAGADO");
        // tras la fijada van las más recientes de las demás y en su orden: el tope recorta por el final, las más antiguas
        List<String> otherIds = others.stream().map(UUID::toString).toList();
        List<String> seen = ids.subList(1, ids.size()).stream().filter(otherIds::contains).toList();
        assertThat(seen).isNotEmpty().isEqualTo(otherIds.subList(0, seen.size()));
        assertThat(ids).doesNotContainAnyElementsOf(otherIds.subList(99, otherIds.size()));
    }

    @Test
    void pinnedRowsComeBeforeNewerNoticesAndAreNewestFirstAmongThemselves() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        UUID pinnedOlder = quarantineRow(now.minus(Duration.ofDays(40)), "PAGADO");
        UUID pinnedNewer = quarantineRow(now.minus(Duration.ofDays(5)), "PAGADO");
        UUID stored = storedNotice("ANULADO", now.minusSeconds(1), null).id();
        // una fila de cuarentena sin estado (no se pudo leer) no es PAGADO: va con el resto, por fecha
        UUID noState = events.quarantine(Reason.NOT_JSON, List.of(), null, null, null, 11);
        quarantined.add(noState);
        superuser("UPDATE pagoplux_rejected_notice SET received_at = '" + now.minusSeconds(2) + "' WHERE id = '" + noState + "'");
        UUID other = quarantineRow(now.minusSeconds(3), "RECHAZADO");

        List<String> ids = otherStateIds(platformGet(URI));

        List<String> expected = List.of(pinnedNewer, pinnedOlder, stored, noState, other).stream().map(UUID::toString).toList();
        assertThat(ids.stream().filter(expected::contains).toList()).containsExactlyElementsOf(expected);
    }

    @Test
    void registeredRowsLeaveTheOtherStatesList() {
        // R8: las filas con resolved_at salen de la lista (y de su conteo); la tabla las conserva. La fijada que sigue abierta, en cambio, se queda arriba
        UUID registered = paidQuarantineRow();
        UUID resolvedByHand = paidQuarantineRow();
        superuser("UPDATE pagoplux_rejected_notice SET resolved_at = now() WHERE id = '" + resolvedByHand + "'");
        UUID stillOpen = paidQuarantineRow();
        UUID other = quarantineRow(Instant.now().minusSeconds(3));
        List<String> before = otherStateIds(platformGet(URI));
        assertThat(before).contains(registered.toString(), stillOpen.toString(), other.toString()).doesNotContain(resolvedByHand.toString());

        MvcTestResult r = register(registered, tx(), 700, "Verificado en el panel de PagoPlux");

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        List<String> after = otherStateIds(platformGet(URI));
        assertThat(after).doesNotContain(registered.toString(), resolvedByHand.toString()).contains(stillOpen.toString(), other.toString());
        assertThat(after.indexOf(stillOpen.toString())).isLessThan(after.indexOf(other.toString()));
        assertThat(resolved(registered)).isTrue();
        assertThat(superuserCount("SELECT count(*) FROM pagoplux_rejected_notice WHERE id IN ('" + registered + "', '" + resolvedByHand + "')")).isEqualTo(2);
    }

    @Test
    void theBodyHasNoPayerHashOrIdentification() {
        // un aviso de otro estado de una transacción reclamada: el webhook lo casa con su pedido como constancia y lo cierra sin liquidar
        Intent owner = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), owner.id(), tx);
        String fecha = LocalDateTime.now(GUAYAQUIL).format(FECHA);
        byte[] cancelled = FakePagoPlux.body(tx, "ANULADO", 7.00, payerId, fecha).getBytes(StandardCharsets.UTF_8);
        assertThat(webhook.handle(Map.of("authorization", FakePagoPlux.basic(FakePagoPlux.CLIENT_ID, FakePagoPlux.CLIENT_SECRET)), cancelled)).isEqualTo(200);
        Event stored = events.byTransaction(tx, "ANULADO").orElseThrow();
        assertThat(stored.intentId()).isEqualTo(owner.id());
        assertThat(stored.clientIdHash()).isNotNull();   // el aviso sí guarda el hash de la identificación: la lista no lo ofrece
        Event withVoucher = storedNotice("RECHAZADO", Instant.now().minusSeconds(1), owner.id());
        UUID quarantine = quarantineRow(Instant.now().minusSeconds(2));

        MvcTestResult r = platformGet(URI);

        List<String> allowed = List.of("kind", "id", "receivedAt", "transactionId", "state", "amountCents", "reason", "failingFields", "intentStatus", "intentPaid");
        for (UUID id : List.of(stored.id(), withVoucher.id(), quarantine)) assertThat(otherState(r, id).keySet()).containsExactlyInAnyOrderElementsOf(allowed);
        String list = TenantApi.<Object>json(r, "$.otherStates").toString();
        assertThat(list).contains(tx)
                .doesNotContain(payerId).doesNotContain(payerHash()).doesNotContain(FakePagoPlux.CLIENT_NAME).doesNotContain("VOUCHER-SECRET")
                .doesNotContain("clientIdHash").doesNotContain("payerIdHash").doesNotContain("payerUserId").doesNotContain("voucher").doesNotContain("cardIssuer")
                .doesNotContain(t.adminUserId().toString());
    }

    @Test
    void tenantTokenIsRejected() {
        String tx = tx();
        Intent a = ambiguousNotice(tx);
        Event e = event(tx);

        assertThat(api.get(admin, URI).getResponse().getStatus()).isIn(401, 403);
        assertThat(api.post(admin, URI + "/events/" + e.id() + "/link", "{\"intentId\":\"" + a.id() + "\"}").getResponse().getStatus()).isIn(401, 403);
        assertThat(api.post(admin, URI + "/events/" + e.id() + "/discard", "{\"note\":\"x\"}").getResponse().getStatus()).isIn(401, 403);
        assertThat(api.post(admin, URI + "/intents/" + a.id() + "/release", "{}").getResponse().getStatus()).isIn(401, 403);
        // el token de la institución en el host de la plataforma tampoco
        assertThat(mvc.get().uri(URI).header("Host", PLATFORM_HOST).header("Authorization", "Bearer " + admin).exchange().getResponse().getStatus())
                .isIn(401, 403);

        assertThat(event(tx).intentId()).isNull();
        assertThat(event(tx).processedAt()).isNull();
        assertThat(fulfilledFor(tx)).isEmpty();
    }

    // ---- «Registrar aviso» (ola 2): una fila de cuarentena PAGADO se convierte en un aviso abierto y sin casar; liquidar sigue siendo «Vincular»

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Una fila de cuarentena de un aviso {@code PAGADO} ilegible (sin id_transaccion ni importe: los teclea la persona). */
    private UUID paidQuarantineRow() {
        UUID id = events.quarantine(Reason.INVALID_FIELDS, List.of("id_transaccion", "amount"), null, "PAGADO", null, 300);
        quarantined.add(id);
        return id;
    }

    /** Cuerpo de «Registrar aviso»: un valor nulo omite el campo (JSON bien formado también con caracteres de control). */
    private static String registerBody(String transactionId, Integer amountCents, String note) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (transactionId != null) body.put("transactionId", transactionId);
        if (amountCents != null) body.put("amountCents", amountCents);
        if (note != null) body.put("note", note);
        return JSON.writeValueAsString(body);
    }

    private MvcTestResult register(UUID quarantineId, String transactionId, Integer amountCents, String note) {
        return platformPost(URI + "/quarantine/" + quarantineId + "/register", registerBody(transactionId, amountCents, note));
    }

    private boolean resolved(UUID quarantineId) {
        return superuserCount("SELECT count(*) FROM pagoplux_rejected_notice WHERE id = '" + quarantineId + "' AND resolved_at IS NOT NULL") == 1;
    }

    private long noticesOf(String transactionId) {
        return superuserCount("SELECT count(*) FROM pagoplux_event WHERE transaction_id = '" + transactionId + "'");
    }

    @Test
    void registerCreatesTheNoticeAndAuditsOnlyIds() {
        UUID q = paidQuarantineRow();
        String tx = tx();
        String note = "Verificado en el panel de PagoPlux por soporte";

        // el id_transaccion se normaliza como el del reclamo (sin espacios alrededor); el importe tecleado es 9876,54
        MvcTestResult r = register(q, "  " + tx + " ", 987654, note);

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Boolean>json(r, "$.created")).isTrue();
        Event e = event(tx);
        assertThat(TenantApi.<String>json(r, "$.eventId")).isEqualTo(e.id().toString());
        assertThat(e.amountCents()).isEqualTo(987654);
        assertThat(e.note()).isEqualTo(PagoPluxEventStore.REGISTERED_PREFIX + note);
        assertThat(e.intentId()).isNull();
        assertThat(e.processedAt()).isNull();
        assertThat(e.clientIdHash()).isNull();
        assertThat(resolved(q)).isTrue();
        // registrar no liquida nada ni concede acceso: solo crea el aviso sin casar
        assertThat(fulfilledFor(tx)).isEmpty();
        // auditado con ids y desenlace: ni la nota, ni el importe, ni el id_transaccion
        assertThat(audits("pagoplux.inbox.register", q)).singleElement().satisfies(d -> {
            assertThat(d).isEqualTo("quarantine=" + q + " event=" + e.id() + " created=true");
            assertThat(d).doesNotContain(note).doesNotContain("987654").doesNotContain(tx);
        });
    }

    @Test
    void registerValidationsAre422WithTheFieldName() {
        UUID q = paidQuarantineRow();
        String tx = tx();
        String note = "Verificado en el panel";
        // (id_transaccion, importe, nota, campo que debe señalar). Los caracteres invisibles van en medio del id: BEL (control, Cc), espacio
        // de ancho cero y marca de dirección RLO (formato, Cf) y separador de línea (Zl). El recorte de espacios (strip()) solo quita el
        // espacio en blanco de los extremos, que incluye el Zl pero NO el BEL ni los de formato: un espacio de ancho cero al final lo
        // rechaza la comprobación de caracteres ocultos, no el recorte (de ahí el caso con U+200B al final)
        Object[][] bad = {
                {null, 700, note, "transactionId"},
                {"", 700, note, "transactionId"},
                {"   ", 700, note, "transactionId"},
                {"t".repeat(TransactionIds.MAX + 1), 700, note, "transactionId"},
                {"ab\u0007cd" + tx, 700, note, "transactionId"},
                {"ab\u200bcd" + tx, 700, note, "transactionId"},
                {"ab\u202ecd" + tx, 700, note, "transactionId"},
                {"ab\u2028cd" + tx, 700, note, "transactionId"},
                {tx + "\u200b", 700, note, "transactionId"},
                {tx, 0, note, "amountCents"},
                {tx, -5, note, "amountCents"},
                {tx, null, note, "amountCents"},
                {tx, 700, null, "note"},
                {tx, 700, "", "note"},
                {tx, 700, "   ", "note"},
                {tx, 700, "x".repeat(501), "note"},
                {tx, 700, "con\u0007control", "note"}};

        for (int n = 0; n < bad.length; n++) {
            Object[] b = bad[n];
            MvcTestResult r = register(q, (String) b[0], (Integer) b[1], (String) b[2]);
            String as = "caso " + n + " (campo " + b[3] + ")";
            assertThat(r.getResponse().getStatus()).as(as).isEqualTo(422);
            assertThat(TenantApi.<String>json(r, "$.field")).as(as).isEqualTo(b[3]);
            // el error nunca devuelve el valor tecleado
            assertThat(TenantApi.body(r)).as(as).doesNotContain(tx).doesNotContain("x".repeat(50)).doesNotContain("Verificado");
        }

        // un 422 no deja nada hecho: ni aviso, ni fila resuelta, ni auditoría
        assertThat(noticesOf(tx)).isZero();
        assertThat(resolved(q)).isFalse();
        assertThat(audits("pagoplux.inbox.register", q)).isEmpty();
        // un objeto vacío también es una petición inválida (falta el id_transaccion), no un 500
        assertThat(platformPost(URI + "/quarantine/" + q + "/register", "{}").getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void registerWithAnExplicitNullNoteIs422WithTheFieldName() {
        // M-T2-4: {"note":null} (distinto de omitir el campo) también es 422 con field=note; el id y el importe son válidos
        UUID q = paidQuarantineRow();
        String tx = tx();

        MvcTestResult r = platformPost(URI + "/quarantine/" + q + "/register", "{\"transactionId\":\"" + tx + "\",\"amountCents\":700,\"note\":null}");

        assertThat(r.getResponse().getStatus()).isEqualTo(422);
        assertThat(TenantApi.<String>json(r, "$.field")).isEqualTo("note");
        assertThat(noticesOf(tx)).isZero();
        assertThat(resolved(q)).isFalse();
        assertThat(audits("pagoplux.inbox.register", q)).isEmpty();
    }

    /** Cuerpo de «Registrar aviso» con el importe escrito tal cual en el JSON (un decimal o un entero fuera de rango no caben en un {@link Integer}). */
    private MvcTestResult registerWithRawAmount(UUID quarantineId, String transactionId, String rawAmount) {
        return platformPost(URI + "/quarantine/" + quarantineId + "/register",
                "{\"transactionId\":\"" + transactionId + "\",\"amountCents\":" + rawAmount + ",\"note\":\"Verificado en el panel\"}");
    }

    @Test
    void registerRejectsAFractionalAmountAs422InsteadOfTruncatingIt() {
        // M-T1-1 (P8): es dinero que teclea la persona; 12.9 no puede acabar guardado como 12
        UUID q = paidQuarantineRow();
        String tx = tx();

        for (String raw : List.of("12.9", "12.5", "0.4", "1e-1")) {
            MvcTestResult r = registerWithRawAmount(q, tx, raw);
            assertThat(r.getResponse().getStatus()).as(raw).isEqualTo(422);
            assertThat(TenantApi.<String>json(r, "$.field")).as(raw).isEqualTo("amountCents");
        }

        // un 422 no deja nada hecho: ni aviso, ni fila resuelta, ni auditoría
        assertThat(noticesOf(tx)).isZero();
        assertThat(resolved(q)).isFalse();
        assertThat(audits("pagoplux.inbox.register", q)).isEmpty();
        // un entero escrito con decimales a cero sigue siendo un entero: 12.0 son 12 centavos exactos
        assertThat(registerWithRawAmount(q, tx, "12.0").getResponse().getStatus()).isEqualTo(200);
        assertThat(event(tx).amountCents()).isEqualTo(12);
    }

    @Test
    void registerRejectsAnAmountBeyondTheIntegerRangeAs422InsteadOfAFrameworkError() {
        // M-T1-1 (P8): 3000000000 no cabe en un int; debe ser 422 con field=amountCents, no el 400 del framework
        UUID q = paidQuarantineRow();
        String tx = tx();

        for (String raw : List.of("3000000000", "2147483648", "99999999999999999999")) {
            MvcTestResult r = registerWithRawAmount(q, tx, raw);
            assertThat(r.getResponse().getStatus()).as(raw).isEqualTo(422);
            assertThat(TenantApi.<String>json(r, "$.field")).as(raw).isEqualTo("amountCents");
        }

        assertThat(noticesOf(tx)).isZero();
        assertThat(resolved(q)).isFalse();
        assertThat(audits("pagoplux.inbox.register", q)).isEmpty();
        // el tope es exacto: Integer.MAX_VALUE centavos sí se acepta
        assertThat(registerWithRawAmount(q, tx, String.valueOf(Integer.MAX_VALUE)).getResponse().getStatus()).isEqualTo(200);
        assertThat(event(tx).amountCents()).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void registerOfAnUnknownRowIs404AndOfAResolvedOrNonPaidOneIs409() {
        UUID notPaid = events.quarantine(Reason.INVALID_FIELDS, List.of("amount"), null, "ANULADO", null, 300);
        UUID noState = events.quarantine(Reason.NOT_JSON, List.of(), null, null, null, 11);
        quarantined.add(notPaid);
        quarantined.add(noState);
        UUID done = paidQuarantineRow();
        String doneTx = tx();
        String otherTx = tx();
        assertThat(register(done, doneTx, 700, "Primera vez").getResponse().getStatus()).isEqualTo(200);

        assertThat(register(UUID.randomUUID(), tx(), 700, "x").getResponse().getStatus()).isEqualTo(404);
        assertThat(register(notPaid, tx(), 700, "x").getResponse().getStatus()).isEqualTo(409);
        assertThat(register(noState, tx(), 700, "x").getResponse().getStatus()).isEqualTo(409);
        // ya registrada (doble clic o dos operadores): 409, con el mismo id_transaccion o con otro, y sin segundo aviso
        assertThat(register(done, doneTx, 700, "Segunda vez").getResponse().getStatus()).isEqualTo(409);
        assertThat(register(done, otherTx, 700, "Segunda vez").getResponse().getStatus()).isEqualTo(409);

        assertThat(noticesOf(doneTx)).isEqualTo(1);
        assertThat(noticesOf(otherTx)).isZero();
        assertThat(event(doneTx).note()).isEqualTo(PagoPluxEventStore.REGISTERED_PREFIX + "Primera vez");
        assertThat(resolved(notPaid)).isFalse();
        assertThat(resolved(noState)).isFalse();
        // solo la que se registró deja auditoría
        assertThat(audits("pagoplux.inbox.register", done)).hasSize(1);
        assertThat(audits("pagoplux.inbox.register", notPaid)).isEmpty();
        assertThat(audits("pagoplux.inbox.register", noState)).isEmpty();
    }

    @Test
    void registerOfAnAlreadyRecordedTransactionDoesNotDuplicateAndAudits() {
        // R3: la primera entrega sí llegó y está guardada (sin casar): 200 con created=false y el id del aviso existente
        String tx = tx();
        ambiguousNotice(tx);
        Event existing = event(tx);
        UUID q = paidQuarantineRow();

        MvcTestResult r = register(q, tx, 700, "Ya estaba");

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Boolean>json(r, "$.created")).isFalse();
        assertThat(TenantApi.<String>json(r, "$.eventId")).isEqualTo(existing.id().toString());
        assertThat(noticesOf(tx)).isEqualTo(1);
        assertThat(event(tx).note()).isNull();   // el aviso real queda como estaba
        assertThat(resolved(q)).isTrue();
        assertThat(audits("pagoplux.inbox.register", q)).singleElement().isEqualTo("quarantine=" + q + " event=" + existing.id() + " created=false");
        assertThat(otherStateIds(platformGet(URI))).doesNotContain(q.toString());
    }

    @Test
    void registerRequiresAPlatformPrincipal() {
        UUID q = paidQuarantineRow();
        String tx = tx();
        String uri = URI + "/quarantine/" + q + "/register";
        String body = registerBody(tx, 700, "Verificado");

        assertThat(api.post(admin, uri, body).getResponse().getStatus()).isIn(401, 403);
        // el token de la institución en el host de la plataforma tampoco, ni sin credenciales
        assertThat(mvc.post().uri(uri).header("Host", PLATFORM_HOST).header("Authorization", "Bearer " + admin).contentType(MediaType.APPLICATION_JSON).content(body)
                .exchange().getResponse().getStatus()).isIn(401, 403);
        assertThat(mvc.post().uri(uri).header("Host", PLATFORM_HOST).contentType(MediaType.APPLICATION_JSON).content(body).exchange().getResponse().getStatus())
                .isIn(401, 403);

        assertThat(noticesOf(tx)).isZero();
        assertThat(resolved(q)).isFalse();
        assertThat(audits("pagoplux.inbox.register", q)).isEmpty();
    }

    @Test
    void aRegisteredRowLeavesOtherStatesAndTheNoticeShowsInEventsWithItsCandidates() {
        // un pedido ya reclamó la transacción (CLAIMED) y su aviso real llegó ilegible: tras registrarlo, el aviso sale en «Avisos sin casar»
        // con ese pedido entre sus candidatos y «Vincular a pedido» lo liquida
        Intent claiming = intent("PENDING");
        String tx = tx();
        settlement.claim(t.tenantId(), claiming.id(), tx);
        UUID q = paidQuarantineRow();
        assertThat(otherStateIds(platformGet(URI))).contains(q.toString());

        MvcTestResult r = register(q, tx, 700, "Verificado en el panel de PagoPlux");

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        UUID eventId = UUID.fromString(TenantApi.json(r, "$.eventId"));
        MvcTestResult inbox = platformGet(URI);
        assertThat(otherStateIds(inbox)).doesNotContain(q.toString());   // R8: la fila resuelta sale de la lista
        String ev = "$.events[?(@.id=='" + eventId + "')]";
        assertThat(TenantApi.<List<String>>json(inbox, ev + ".transactionId")).containsExactly(tx);
        assertThat(TenantApi.<List<String>>json(inbox, ev + ".state")).containsExactly("PAGADO");
        assertThat(TenantApi.<List<Integer>>json(inbox, ev + ".amountCents")).containsExactly(700);
        assertThat(TenantApi.<List<String>>json(inbox, ev + ".note")).containsExactly(PagoPluxEventStore.REGISTERED_PREFIX + "Verificado en el panel de PagoPlux");
        assertThat(TenantApi.<List<String>>json(inbox, ev + ".candidates[*].id")).contains(claiming.id().toString());
        assertThat(reload(claiming).status()).isEqualTo("CLAIMED");

        MvcTestResult linked = link(eventId, claiming.id());

        assertThat(linked.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(linked, "$.status")).isEqualTo("PAID");
        assertThat(reload(claiming).status()).isEqualTo("PAID");
        assertThat(fulfilledFor(tx)).extracting(PaidIntent::intentId).containsExactly(claiming.id());
        assertThat(TenantApi.<List<String>>json(platformGet(URI), "$.events[*].id")).doesNotContain(eventId.toString());
    }

    // ---- «Enviar a revisión» (ola 2, R6): un pedido CLAIMED atascado pasa a REVIEW con una nota y deja de bloquear su referencia

    /** Un pedido {@code CLAIMED} reclamado hace 20 minutos (más que los 15 de {@code app.pagoplux.stuck-claimed-after}): el que la bandeja lista como atascado. */
    private Intent stuckClaimed() {
        Instant created = Instant.now().minus(Duration.ofHours(2)).truncatedTo(ChronoUnit.MICROS);
        Intent i = new Intent(UUID.randomUUID(), t.tenantId(), t.adminUserId(), "PLAN", "BASIC:MONTHLY", 700, 700, 0, "Plan Básico", payerHash(), "CLAIMED",
                tx(), null, created.plus(Duration.ofHours(2)), Instant.now().minus(Duration.ofMinutes(20)), null, created, created, null);
        intents.insert(i);
        return i;
    }

    /** Cuerpo de «Enviar a revisión»: una nota nula omite el campo (JSON bien formado también con caracteres de control). */
    private MvcTestResult sendToReview(UUID intentId, String note) {
        return platformPost(URI + "/intents/" + intentId + "/review", note == null ? "{}" : JSON.writeValueAsString(Map.of("note", note)));
    }

    @Test
    void sendToReviewMovesTheOrderAndAuditsOnlyTheId() {
        Intent i = stuckClaimed();
        String note = "  El pagador cerró el Paybox y no llega el aviso  ";
        MvcTestResult before = platformGet(URI);
        assertThat(TenantApi.<List<String>>json(before, "$.stuck[*].id")).contains(i.id().toString());
        assertThat(TenantApi.<List<String>>json(before, "$.intents[*].id")).doesNotContain(i.id().toString());

        MvcTestResult r = sendToReview(i.id(), note);

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(r)).isEmpty();
        Intent review = reload(i);
        assertThat(review.status()).isEqualTo("REVIEW");
        // la nota se guarda sin espacios alrededor y con el prefijo; la transacción queda: un aviso PAGADO posterior aún lo liquida
        assertThat(review.note()).isEqualTo(MANUAL_REVIEW_PREFIX + note.strip());
        assertThat(review.transactionId()).isEqualTo(i.transactionId());
        // sale de «atascados» y entra en los pedidos en revisión, con la nota
        MvcTestResult after = platformGet(URI);
        assertThat(TenantApi.<List<String>>json(after, "$.stuck[*].id")).doesNotContain(i.id().toString());
        String in = "$.intents[?(@.id=='" + i.id() + "')]";
        assertThat(TenantApi.<List<String>>json(after, in + ".status")).containsExactly("REVIEW");
        assertThat(TenantApi.<List<String>>json(after, in + ".note")).containsExactly(MANUAL_REVIEW_PREFIX + note.strip());
        assertThat(fulfilledFor(i.transactionId())).isEmpty();
        // auditado con el id: ni la nota ni nada más
        assertThat(audits("pagoplux.inbox.review", i.id())).singleElement().satisfies(d -> {
            assertThat(d).isEqualTo("intent=" + i.id());
            assertThat(d).doesNotContain("Paybox").doesNotContain(note.strip());
        });
    }

    @Test
    void sendToReviewValidatesTheNoteAs422WithTheFieldName() {
        Intent i = stuckClaimed();
        // sin nota, vacía, en blanco, de 501 caracteres, con un carácter de control (BEL) o con una marca de dirección (RLO): la misma regla que «Descartar»
        String[] bad = {null, "", "   ", "x".repeat(501), "con\u0007control", "con\u202erlo"};

        for (int n = 0; n < bad.length; n++) {
            MvcTestResult r = sendToReview(i.id(), bad[n]);
            assertThat(r.getResponse().getStatus()).as("caso " + n).isEqualTo(422);
            assertThat(TenantApi.<String>json(r, "$.field")).as("caso " + n).isEqualTo("note");
            // el error nunca devuelve el valor tecleado
            assertThat(TenantApi.body(r)).as("caso " + n).doesNotContain("x".repeat(50)).doesNotContain("control");
        }

        // un 422 no deja nada hecho: ni el pedido cambia ni queda auditoría
        assertThat(reload(i).status()).isEqualTo("CLAIMED");
        assertThat(reload(i).note()).isNull();
        assertThat(audits("pagoplux.inbox.review", i.id())).isEmpty();
        // el tope son 500 caracteres exactos
        assertThat(sendToReview(i.id(), "x".repeat(500)).getResponse().getStatus()).isEqualTo(200);
        assertThat(reload(i).note()).isEqualTo(MANUAL_REVIEW_PREFIX + "x".repeat(500));
    }

    @Test
    void sendToReviewWithAnExplicitNullNoteIs422WithTheFieldName() {
        // M-T2-4: {"note":null} (distinto de omitir el campo) también es 422 con field=note y no deja nada hecho
        Intent i = stuckClaimed();

        MvcTestResult r = platformPost(URI + "/intents/" + i.id() + "/review", "{\"note\":null}");

        assertThat(r.getResponse().getStatus()).isEqualTo(422);
        assertThat(TenantApi.<String>json(r, "$.field")).isEqualTo("note");
        assertThat(reload(i).status()).isEqualTo("CLAIMED");
        assertThat(reload(i).note()).isNull();
        assertThat(audits("pagoplux.inbox.review", i.id())).isEmpty();
    }

    @Test
    void sendToReviewIs404ForAnUnknownOrderAnd409ForOneThatIsNotAStuckClaimedOrder() {
        String note = "No llega el aviso";
        assertThat(sendToReview(UUID.randomUUID(), note).getResponse().getStatus()).isEqualTo(404);

        // un CLAIMED dentro del plazo (reclamado hace un minuto): todavía no está atascado
        Instant created = Instant.now().minus(Duration.ofHours(2)).truncatedTo(ChronoUnit.MICROS);
        Intent fresh = new Intent(UUID.randomUUID(), t.tenantId(), t.adminUserId(), "PLAN", "BASIC:MONTHLY", 700, 700, 0, "Plan Básico", payerHash(), "CLAIMED",
                tx(), null, created.plus(Duration.ofHours(2)), Instant.now().minus(Duration.ofMinutes(1)), null, created, created, null);
        intents.insert(fresh);
        // y los demás estados, aunque sean antiguos (reclamados hace tres horas): un SETTLING o un PAID nunca retroceden
        List<Intent> notSendable = new ArrayList<>(List.of(fresh));
        for (String status : List.of("SETTLING", "PAID", "PENDING", "EXPIRED", "REVIEW")) {
            Intent old = intent(status);
            superuser("UPDATE payment_intent SET claimed_at = now() - interval '3 hours' WHERE id = '" + old.id() + "'");
            notSendable.add(old);
        }

        for (Intent i : notSendable) {
            assertThat(sendToReview(i.id(), note).getResponse().getStatus()).as(i.status()).isEqualTo(409);
            assertThat(reload(i).status()).as(i.status()).isEqualTo(i.status());
            assertThat(reload(i).note()).as(i.status()).isNull();
            assertThat(audits("pagoplux.inbox.review", i.id())).as(i.status()).isEmpty();
        }

        // el atascado pasa una sola vez: repetirlo (doble clic o dos operadores) es 409 y no pisa la nota ni duplica la auditoría
        Intent stuck = stuckClaimed();
        assertThat(sendToReview(stuck.id(), note).getResponse().getStatus()).isEqualTo(200);
        assertThat(sendToReview(stuck.id(), "otra nota").getResponse().getStatus()).isEqualTo(409);
        assertThat(reload(stuck).note()).isEqualTo(MANUAL_REVIEW_PREFIX + note);
        assertThat(audits("pagoplux.inbox.review", stuck.id())).hasSize(1);
    }

    @Test
    void anOrderSentToReviewCanThenBeReleased() {
        // «Liberar transacción» solo acepta un pedido en REVIEW con transacción: «Enviar a revisión» la conserva, así que desde ahí se puede liberar
        Intent i = stuckClaimed();
        assertThat(release(i.id()).getResponse().getStatus()).isEqualTo(409);
        assertThat(sendToReview(i.id(), "El pagador pagó con otra identificación").getResponse().getStatus()).isEqualTo(200);

        assertThat(release(i.id()).getResponse().getStatus()).isEqualTo(200);

        Intent released = reload(i);
        assertThat(released.status()).isEqualTo("REVIEW");
        assertThat(released.transactionId()).isNull();
        assertThat(released.note()).isEqualTo(PaymentIntentStore.RELEASED_NOTE);
    }

    @Test
    void sendToReviewRequiresAPlatformPrincipal() {
        Intent i = stuckClaimed();
        String uri = URI + "/intents/" + i.id() + "/review";
        String body = "{\"note\":\"No llega el aviso\"}";

        assertThat(api.post(admin, uri, body).getResponse().getStatus()).isIn(401, 403);
        // el token de la institución en el host de la plataforma tampoco, ni sin credenciales
        assertThat(mvc.post().uri(uri).header("Host", PLATFORM_HOST).header("Authorization", "Bearer " + admin).contentType(MediaType.APPLICATION_JSON).content(body)
                .exchange().getResponse().getStatus()).isIn(401, 403);
        assertThat(mvc.post().uri(uri).header("Host", PLATFORM_HOST).contentType(MediaType.APPLICATION_JSON).content(body).exchange().getResponse().getStatus())
                .isIn(401, 403);

        assertThat(reload(i).status()).isEqualTo("CLAIMED");
        assertThat(audits("pagoplux.inbox.review", i.id())).isEmpty();
    }
}
