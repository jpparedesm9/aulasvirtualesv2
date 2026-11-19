package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.PaidIntent;
import cloud.aulasvirtuales.lms.pagoplux.internal.EcuadorId;
import cloud.aulasvirtuales.lms.pagoplux.internal.IdentificationHasher;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Event;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.Intent;
import cloud.aulasvirtuales.lms.pagoplux.internal.SettlementService;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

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

    @AfterEach
    void tearDownPagoPlux() {
        handler.reset();
        PagoPluxTestSettings.clear(settings, rootId);
        superuser("DELETE FROM pagoplux_event WHERE transaction_id LIKE '" + TX_PREFIX + "%'");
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
        assertThat(TenantApi.body(platformGet(URI))).doesNotContain(other.id().toString());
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
}
