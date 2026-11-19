package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.pagoplux.internal.EcuadorId;
import cloud.aulasvirtuales.lms.pagoplux.internal.IdentificationHasher;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Event;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.FakePagoPlux;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Webhook de PagoPlux (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.3 y §5): Basic Auth en {@code Authorization} o
 * {@code Authentication}, cuerpo acotado, idempotencia por {@code (id_transaccion, state)} y sin datos personales en claro. {@code pagoplux_event}
 * es global y sin {@code tenant_id}: cada prueba usa ids de transacción propios y borra sus filas por el prefijo.
 */
class PagoPluxWebhookTest extends BillingTestSupport {

    private static final String TX_PREFIX = "webhook-test-";
    private static final String PAYER_ID = "1710034065";
    private static final String FECHA = "2020-08-26 09:40:46";

    @Autowired PagoPluxEventStore events;
    @Autowired IdentificationHasher hasher;
    @Autowired JdbcTemplate jdbc;

    /** Hora de la base al empezar la prueba: la cuarentena es global y sus filas de la prueba son las recibidas desde entonces. */
    private Timestamp start;

    @BeforeEach
    void setUpPagoPlux() {
        PagoPluxTestSettings.configure(settings, rootId);
        start = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class);
    }

    @AfterEach
    void tearDownPagoPlux() {
        PagoPluxTestSettings.clear(settings, rootId);
        superuser("DELETE FROM pagoplux_event WHERE transaction_id LIKE '" + TX_PREFIX + "%'");
        superuser("DELETE FROM pagoplux_rejected_notice WHERE received_at >= '" + start.toInstant() + "'");
    }

    /** Las filas de cuarentena de la prueba, la más antigua primero. */
    private List<Map<String, Object>> quarantine() {
        return jdbc.queryForList("SELECT reason, failing_fields, transaction_id, state, amount_cents, body_size FROM pagoplux_rejected_notice"
                + " WHERE received_at >= ? ORDER BY received_at, id", start);
    }

    /** Una IP propia por prueba: el cupo de rechazos del webhook es por IP y dura un minuto en un contexto compartido. */
    private static String ip() {
        java.util.concurrent.ThreadLocalRandom r = java.util.concurrent.ThreadLocalRandom.current();
        return "10." + r.nextInt(1, 255) + "." + r.nextInt(1, 255) + "." + r.nextInt(1, 255);
    }

    private static String tx() { return TX_PREFIX + UUID.randomUUID(); }

    private static String paid(String tx) { return FakePagoPlux.body(tx, "PAGADO", 7.00, PAYER_ID, FECHA); }

    private static String basic() { return FakePagoPlux.basic(FakePagoPlux.CLIENT_ID, FakePagoPlux.CLIENT_SECRET); }

    private MvcTestResult send(String headerName, String authValue, String json) { return FakePagoPlux.send(mvc, headerName, authValue, json); }

    private static int status(MvcTestResult r) { return r.getResponse().getStatus(); }

    private int rows(String tx) { return jdbc.queryForObject("SELECT count(*) FROM pagoplux_event WHERE transaction_id = ?", Integer.class, tx); }

    @Test
    void rejectsMissingCredentials() {
        String tx = tx();

        assertThat(status(send(null, null, paid(tx)))).isEqualTo(401);
        assertThat(rows(tx)).isZero();
    }

    @Test
    void rejectsWrongSecret() {
        String tx = tx();

        assertThat(status(send("Authorization", FakePagoPlux.basic(FakePagoPlux.CLIENT_ID, "otro-secreto"), paid(tx)))).isEqualTo(401);
        assertThat(status(send("Authorization", FakePagoPlux.basic("otro-cliente", FakePagoPlux.CLIENT_SECRET), paid(tx)))).isEqualTo(401);
        assertThat(status(send("Authorization", FakePagoPlux.basic(FakePagoPlux.CLIENT_ID, ""), paid(tx)))).isEqualTo(401);
        assertThat(status(send("Authorization", "Bearer " + FakePagoPlux.CLIENT_SECRET, paid(tx)))).isEqualTo(401);
        assertThat(status(send("Authorization", "Basic no-es-base64!", paid(tx)))).isEqualTo(401);
        assertThat(rows(tx)).isZero();
    }

    @Test
    void acceptsAuthorizationHeader() {
        String tx = tx();

        assertThat(status(send("Authorization", basic(), paid(tx)))).isEqualTo(200);
        assertThat(rows(tx)).isEqualTo(1);
    }

    @Test
    void acceptsAuthenticationHeader() {
        String tx = tx();

        assertThat(status(send("Authentication", basic(), paid(tx)))).isEqualTo(200);
        assertThat(rows(tx)).isEqualTo(1);
    }

    @Test
    void duplicateDeliveryIsIdempotent() {
        String tx = tx();

        assertThat(status(send("Authorization", basic(), paid(tx)))).isEqualTo(200);
        assertThat(status(send("Authorization", basic(), paid(tx)))).isEqualTo(200);
        assertThat(rows(tx)).isEqualTo(1);
        // el mismo id_transaccion con otro estado es otro aviso
        assertThat(status(send("Authorization", basic(), FakePagoPlux.body(tx, "ANULADO", 7.00, PAYER_ID, FECHA)))).isEqualTo(200);
        assertThat(rows(tx)).isEqualTo(2);
    }

    @Test
    void quarantinesOversizedBody() {
        // R1 (ola 1): autenticado e ilegible ⇒ 200 y cuarentena (antes 401 sin guardar nada)
        String tx = tx();
        String big = paid(tx).replace("\"state\"", "\"relleno\": \"" + "x".repeat(70 * 1024) + "\", \"state\"");

        assertThat(status(send("Authorization", basic(), big))).isEqualTo(200);
        assertThat(rows(tx)).isZero();
        assertThat(quarantine()).singleElement().satisfies(q -> {
            assertThat(q.get("reason")).isEqualTo("BODY_TOO_LARGE");
            assertThat(q.get("body_size")).isEqualTo(16 * 1024 + 1);
            assertThat(q.get("transaction_id")).isNull();
        });
    }

    @Test
    void quarantinesMalformedJson() {
        String tx = tx();

        assertThat(status(send("Authorization", basic(), "{no es json"))).isEqualTo(200);
        assertThat(status(send("Authorization", basic(), ""))).isEqualTo(200);
        assertThat(status(send("Authorization", basic(), "[1, 2]"))).isEqualTo(200);
        // los campos mínimos: id_transaccion, state y amount. Si el aviso dice PAGADO, la fila se guarda igual y se responde 500 (Ruling 6)
        assertThat(status(send("Authorization", basic(), paid(tx).replace("\"id_transaccion\"", "\"otro\"")))).isEqualTo(500);
        assertThat(status(send("Authorization", basic(), paid(tx).replace("\"state\"", "\"otro\"")))).isEqualTo(200);
        assertThat(status(send("Authorization", basic(), paid(tx).replace("\"amount\"", "\"otro\"")))).isEqualTo(500);
        assertThat(rows(tx)).isZero();
        assertThat(quarantine()).extracting(q -> q.get("reason") + "/" + q.get("failing_fields"))
                .containsExactly("NOT_JSON/null", "EMPTY_BODY/null", "NOT_AN_OBJECT/null", "INVALID_FIELDS/id_transaccion", "INVALID_FIELDS/state", "INVALID_FIELDS/amount");
    }

    @Test
    void quarantinesAmountsThatAreNotPositiveCents() {
        String tx = tx();
        String[] amounts = {"0.00", "-7.00", "7.005", "\"abc\"", "null", "99999999999.00", "1e999999999"};

        for (String amount : amounts) {
            // PAGADO con un importe ilegible: fila de cuarentena y 500 para que PagoPlux reintente (Ruling 6)
            assertThat(status(send("Authorization", basic(), paid(tx).replace("7.00", amount)))).as("importe %s", amount).isEqualTo(500);
        }
        assertThat(rows(tx)).isZero();
        assertThat(quarantine()).hasSize(amounts.length).allSatisfy(q -> {
            assertThat(q.get("failing_fields")).isEqualTo("amount");
            assertThat(q.get("transaction_id")).isEqualTo(tx);
            assertThat(q.get("amount_cents")).isNull();
        });
    }

    @Test
    void anAuthenticatedUnreadableNoticeIsQuarantinedAnd200() {
        // un pedido reclamado con ese id_transaccion: la cuarentena no lo toca, ni crea un pago, ni guarda el aviso
        String tx = tx();
        UUID intent = UUID.randomUUID();
        superuser("""
                INSERT INTO payment_intent (id, tenant_id, purpose, purpose_ref, amount_cents, base0_cents, base12_cents, description, payer_id_hash, status,
                                            transaction_id, claimed_at, expires_at)
                VALUES ('%s', '%s', 'PACK', 'PACK-X', 700, 700, 0, 'Paquete', '%s', 'CLAIMED', '%s', now(), now() + interval '2 hours')"""
                .formatted(intent, t.tenantId(), hasher.hash(EcuadorId.normalize(PAYER_ID)), tx));
        String big = paid(tx).replace("\"state\"", "\"relleno\": \"" + "x".repeat(20 * 1024) + "\", \"state\"");
        String[] bodies = {
                "{no es json",                                                 // no JSON
                "\"PAGADO\"",                                                  // no objeto
                paid(tx).replace("\"id_transaccion\"", "\"otro\""),           // falta id_transaccion
                paid(tx).replace("\"PAGADO\"", "1"),                            // state numérico
                paid(tx).replace("\"PAGADO\"", "[\"PAGADO\"]"),                 // state como array
                big};                                                         // mayor que el tope

        // solo el que dice PAGADO legible (le falta el id) da 500 (Ruling 6); el resto, 200
        int[] expected = {200, 200, 500, 200, 200, 200};
        for (int i = 0; i < bodies.length; i++) assertThat(status(send("Authorization", basic(), bodies[i]))).as("cuerpo %d", i).isEqualTo(expected[i]);

        List<Map<String, Object>> q = quarantine();
        assertThat(q).extracting(r -> r.get("reason") + "/" + r.get("failing_fields")).containsExactly("NOT_JSON/null", "NOT_AN_OBJECT/null",
                "INVALID_FIELDS/id_transaccion", "INVALID_FIELDS/state", "INVALID_FIELDS/state", "BODY_TOO_LARGE/null");
        assertThat(q.get(2)).containsEntry("state", "PAGADO").containsEntry("amount_cents", 700).containsEntry("transaction_id", null);
        assertThat(q.get(3)).containsEntry("transaction_id", tx).containsEntry("state", null).containsEntry("amount_cents", 700);
        // ningún valor libre: ni el nombre, ni la identificación, ni la tarjeta, ni el comprobante, en ninguna columna
        String all = jdbc.queryForObject("SELECT coalesce(string_agg(to_jsonb(q)::text, ' '), '') FROM pagoplux_rejected_notice q WHERE received_at >= ?", String.class, start);
        assertThat(all).doesNotContain("CRISTIAN").doesNotContain(PAYER_ID).doesNotContain("XXXX").doesNotContain("088021").doesNotContain("VISA").doesNotContain("relleno");
        assertThat(rows(tx)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM payment_intent WHERE id = ?", String.class, intent)).isEqualTo("CLAIMED");
        assertThat(jdbc.queryForObject("SELECT payment_ref IS NULL AND paid_at IS NULL FROM payment_intent WHERE id = ?", Boolean.class, intent)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing_payment WHERE provider = 'PAGOPLUX' AND external_ref = ?", Integer.class, tx)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tenant_credit WHERE tenant_id = ?", Integer.class, t.tenantId())).isZero();
    }

    @Test
    void unauthenticatedStill401AndCounts() {
        String ip = ip();
        String tx = tx();

        for (int i = 0; i < 60; i++) assertThat(status(FakePagoPlux.send(mvc, null, null, paid(tx), ip))).isEqualTo(401);
        // agotado el cupo de rechazos de la IP, tampoco pasa un aviso válido
        assertThat(status(FakePagoPlux.send(mvc, "Authorization", basic(), paid(tx), ip))).isEqualTo(429);
        assertThat(rows(tx)).isZero();
        assertThat(quarantine()).isEmpty();
    }

    @Test
    void aNoticeThatFailsAuthIsNeverQuarantined() {
        String wrong = FakePagoPlux.basic(FakePagoPlux.CLIENT_ID, "otro-secreto");

        assertThat(status(send("Authorization", wrong, "{no es json"))).isEqualTo(401);
        assertThat(status(send("Authorization", wrong, ""))).isEqualTo(401);
        assertThat(status(send(null, null, paid(tx()).replace("\"PAGADO\"", "1")))).isEqualTo(401);
        assertThat(status(send("Authorization", wrong, "x".repeat(20 * 1024)))).isEqualTo(401);
        assertThat(quarantine()).isEmpty();
    }

    @Test
    void longStateAndTransactionIdAreCappedAndSanitizedInTheQuarantineAndTheLog() {
        String longTx = TX_PREFIX + "<b>&".repeat(2500);
        String longState = "ANULADO{}" + "s".repeat(10_000);

        // el id desmesurado viene con PAGADO: 500 tras guardar la fila (Ruling 6); el estado desmesurado no es PAGADO: 200
        assertThat(status(send("Authorization", basic(), FakePagoPlux.body(longTx, "PAGADO", 7.00, PAYER_ID, FECHA)))).isEqualTo(500);
        assertThat(status(send("Authorization", basic(), FakePagoPlux.body(tx(), longState, 7.00, PAYER_ID, FECHA)))).isEqualTo(200);
        // el reenvío del mismo aviso no choca con un índice único: otra fila de cuarentena
        assertThat(status(send("Authorization", basic(), FakePagoPlux.body(longTx, "PAGADO", 7.00, PAYER_ID, FECHA)))).isEqualTo(500);

        List<Map<String, Object>> q = quarantine();
        assertThat(q).hasSize(3);
        assertThat((String) q.get(0).get("transaction_id")).hasSize(128).matches("[A-Za-z0-9_ -]+").startsWith(TX_PREFIX + "bb");
        assertThat(q.get(0)).containsEntry("failing_fields", "id_transaccion").containsEntry("state", "PAGADO");
        assertThat((String) q.get(1).get("state")).isEqualTo(("ANULADO" + "s".repeat(10_000)).substring(0, 32));
        assertThat(q.get(1)).containsEntry("failing_fields", "state");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pagoplux_event WHERE length(transaction_id) > 128 OR length(state) > 64", Integer.class)).isZero();
    }

    @Test
    void repeatedUnreadableNoticesDoNotConsumeTheIpBudget() {
        String ip = ip();
        String tx = tx();

        for (int i = 0; i < 70; i++) assertThat(status(FakePagoPlux.send(mvc, "Authorization", basic(), "{no es json", ip))).isEqualTo(200);
        // ni uno de los 70 gastó cupo: el aviso PAGADO posterior de la misma IP entra
        assertThat(status(FakePagoPlux.send(mvc, "Authorization", basic(), paid(tx), ip))).isEqualTo(200);
        assertThat(rows(tx)).isEqualTo(1);
        assertThat(quarantine()).hasSize(70);
    }

    @Test
    void anUnreadablePaidNoticeIsQuarantinedAnd500AndARetryAddsARowButNeverSettles() {
        // Ruling 6: PAGADO con importe «7,00»: fila de cuarentena + 500 (PagoPlux reintenta); el reintento añade otra fila, nunca liquida
        String tx = tx();
        UUID intent = UUID.randomUUID();
        superuser("""
                INSERT INTO payment_intent (id, tenant_id, purpose, purpose_ref, amount_cents, base0_cents, base12_cents, description, payer_id_hash, status,
                                            transaction_id, claimed_at, expires_at)
                VALUES ('%s', '%s', 'PACK', 'PACK-X', 700, 700, 0, 'Paquete', '%s', 'CLAIMED', '%s', now(), now() + interval '2 hours')"""
                .formatted(intent, t.tenantId(), hasher.hash(EcuadorId.normalize(PAYER_ID)), tx));
        String comma = paid(tx).replace("7.00", "\"7,00\"");

        assertThat(status(send("Authorization", basic(), comma))).isEqualTo(500);
        assertThat(quarantine()).singleElement().satisfies(q -> {
            assertThat(q.get("failing_fields")).isEqualTo("amount");
            assertThat(q.get("transaction_id")).isEqualTo(tx);
            assertThat(q.get("state")).isEqualTo("PAGADO");
        });
        assertThat(status(send("Authorization", basic(), comma))).isEqualTo(500);
        // en minúsculas y con espacios también es PAGADO
        assertThat(status(send("Authorization", basic(), comma.replace("\"PAGADO\"", "\" pagado  \"")))).isEqualTo(500);
        assertThat(quarantine()).hasSize(3).allSatisfy(q -> assertThat(q.get("state")).isEqualTo("PAGADO"));
        // otro estado con el mismo importe ilegible: 200
        assertThat(status(send("Authorization", basic(), comma.replace("\"PAGADO\"", "\"ANULADO\"")))).isEqualTo(200);
        assertThat(quarantine()).hasSize(4);
        assertThat(rows(tx)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM payment_intent WHERE id = ?", String.class, intent)).isEqualTo("CLAIMED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing_payment WHERE provider = 'PAGOPLUX' AND external_ref = ?", Integer.class, tx)).isZero();
    }

    @Test
    void aNumericTransactionIdIsRecordedAsTextInTheQuarantineOnly() {
        // B2: el id numérico se ve en la bandeja (texto), pero el aviso no se guarda ni liquida
        String tx = tx();
        String body = paid(tx).replace("\"" + tx + "\"", "987654321012");

        assertThat(status(send("Authorization", basic(), body))).isEqualTo(500);   // dice PAGADO (Ruling 6)
        assertThat(quarantine()).singleElement().satisfies(q -> {
            assertThat(q.get("failing_fields")).isEqualTo("id_transaccion");
            assertThat(q.get("transaction_id")).isEqualTo("987654321012");
            assertThat(q.get("state")).isEqualTo("PAGADO");
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pagoplux_event WHERE transaction_id = '987654321012'", Integer.class)).isZero();
    }

    @Test
    void unreadablePaidNotices500DoNotConsumeTheIpBudget() {
        // un 5xx no gasta cupo (RateLimitFilter solo cuenta 4xx): 70 PAGADO ilegibles seguidos no frenan al PAGADO válido posterior
        String ip = ip();
        String tx = tx();
        String comma = paid(tx()).replace("7.00", "\"7,00\"");

        for (int i = 0; i < 70; i++) assertThat(status(FakePagoPlux.send(mvc, "Authorization", basic(), comma, ip))).isEqualTo(500);
        assertThat(status(FakePagoPlux.send(mvc, "Authorization", basic(), paid(tx), ip))).isEqualTo(200);
        assertThat(rows(tx)).isEqualTo(1);
        assertThat(quarantine()).hasSize(70);
    }

    @Test
    void storesTheAmountInCents() {
        String a = tx();
        String b = tx();

        assertThat(status(send("Authorization", basic(), FakePagoPlux.body(a, "PAGADO", 7.05, PAYER_ID, FECHA)))).isEqualTo(200);
        assertThat(status(send("Authorization", basic(), FakePagoPlux.body(b, "PAGADO", 1234.50, PAYER_ID, FECHA).replace("1234.50", "\"1234.5\"")))).isEqualTo(200);

        assertThat(events.byTransaction(a, "PAGADO")).map(Event::amountCents).contains(705);
        assertThat(events.byTransaction(b, "PAGADO")).map(Event::amountCents).contains(123450);
    }

    @Test
    void storesNoPersonalDataInClear() {
        String tx = tx();

        assertThat(status(send("Authorization", basic(), paid(tx)))).isEqualTo(200);

        Event e = events.byTransaction(tx, "PAGADO").orElseThrow();
        assertThat(e.clientIdHash()).isEqualTo(hasher.hash(EcuadorId.normalize(PAYER_ID)));
        assertThat(e.cardIssuer()).isEqualTo("VISA");
        assertThat(e.cardType()).isEqualTo("credit");
        assertThat(e.tipoPago()).isEqualTo("TARJETA");
        assertThat(e.voucher()).isEqualTo("088021-200826-000019");
        // la fila entera: ni el nombre ni la identificación ni la tarjeta enmascarada, en ninguna columna
        String row = jdbc.queryForObject("SELECT to_jsonb(e)::text FROM pagoplux_event e WHERE transaction_id = ?", String.class, tx);
        assertThat(row).doesNotContain("CRISTIAN").doesNotContain("BASTIDAS").doesNotContain(PAYER_ID).doesNotContain("XXXX");
        // la identificación se normaliza (espacios y guiones) antes del HMAC
        String other = tx();
        assertThat(status(send("Authorization", basic(), FakePagoPlux.body(other, "PAGADO", 7.00, "1710-034 065", FECHA)))).isEqualTo(200);
        assertThat(events.byTransaction(other, "PAGADO")).map(Event::clientIdHash).contains(e.clientIdHash());
    }

    @Test
    void parsesFechaAsGuayaquil() {
        String tx = tx();

        assertThat(status(send("Authorization", basic(), paid(tx)))).isEqualTo(200);

        assertThat(events.byTransaction(tx, "PAGADO")).map(Event::paidAt).contains(Instant.parse("2020-08-26T14:40:46Z"));
    }

    @Test
    void anUnreadableFechaDoesNotDiscardTheNotice() {
        String tx = tx();

        assertThat(status(send("Authorization", basic(), FakePagoPlux.body(tx, "PAGADO", 7.00, PAYER_ID, "ayer por la tarde")))).isEqualTo(200);

        Event e = events.byTransaction(tx, "PAGADO").orElseThrow();
        assertThat(e.paidAt()).isNull();
        assertThat(e.receivedAt()).isNotNull();
    }

    @Test
    void webhookIsReachableWithoutTenantHost() {
        String tx = tx();

        // sin cabecera Host de institución (PagoPlux llama a la URL central de la API): ni el filtro de institución ni el de mantenimiento lo frenan
        assertThat(status(send("Authorization", basic(), paid(tx)))).isEqualTo(200);
        assertThat(rows(tx)).isEqualTo(1);
    }

    @Test
    void secretsWithColonsAreAccepted() {
        String tx = tx();
        settings.update(rootId, Map.of(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, "clave:con:dos:puntos"));

        assertThat(status(send("Authorization", FakePagoPlux.basic(FakePagoPlux.CLIENT_ID, "clave:con:dos:puntos"), paid(tx)))).isEqualTo(200);
        assertThat(status(send("Authorization", FakePagoPlux.basic(FakePagoPlux.CLIENT_ID, "clave"), paid(tx())))).isEqualTo(401);
        assertThat(rows(tx)).isEqualTo(1);
    }

    @Test
    void rejectsEverythingWhileTheWebhookCredentialsAreNotConfigured() {
        String tx = tx();
        PagoPluxTestSettings.clear(settings, rootId);

        assertThat(status(send("Authorization", FakePagoPlux.basic("", ""), paid(tx)))).isEqualTo(401);
        assertThat(status(send("Authorization", FakePagoPlux.basic(FakePagoPlux.CLIENT_ID, ""), paid(tx)))).isEqualTo(401);
        assertThat(status(send("Authorization", basic(), paid(tx)))).isEqualTo(401);
        assertThat(status(send(null, null, paid(tx)))).isEqualTo(401);
        assertThat(rows(tx)).isZero();
    }

    @Test
    void recordsNoticesEvenWhileTheSwitchIsOff() {
        String tx = tx();
        settings.update(rootId, Map.of(SettingKeys.PAGOPLUX_ENABLED, "false"));

        // un pago en curso al apagar el interruptor se registra igual: solo la creación de pedidos depende de «enabled»
        assertThat(status(send("Authorization", basic(), paid(tx)))).isEqualTo(200);
        assertThat(rows(tx)).isEqualTo(1);
    }
}
