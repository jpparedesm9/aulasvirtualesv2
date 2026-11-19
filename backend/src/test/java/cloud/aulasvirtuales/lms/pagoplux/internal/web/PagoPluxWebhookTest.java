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
import java.time.Instant;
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

    @BeforeEach
    void setUpPagoPlux() { PagoPluxTestSettings.configure(settings, rootId); }

    @AfterEach
    void tearDownPagoPlux() {
        PagoPluxTestSettings.clear(settings, rootId);
        superuser("DELETE FROM pagoplux_event WHERE transaction_id LIKE '" + TX_PREFIX + "%'");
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
    void rejectsOversizedBody() {
        String tx = tx();
        String big = paid(tx).replace("\"state\"", "\"relleno\": \"" + "x".repeat(70 * 1024) + "\", \"state\"");

        assertThat(status(send("Authorization", basic(), big))).isEqualTo(401);
        assertThat(rows(tx)).isZero();
    }

    @Test
    void rejectsMalformedJson() {
        String tx = tx();

        assertThat(status(send("Authorization", basic(), "{no es json"))).isEqualTo(401);
        assertThat(status(send("Authorization", basic(), ""))).isEqualTo(401);
        assertThat(status(send("Authorization", basic(), "[1, 2]"))).isEqualTo(401);
        // los campos mínimos: id_transaccion, state y amount
        assertThat(status(send("Authorization", basic(), paid(tx).replace("\"id_transaccion\"", "\"otro\"")))).isEqualTo(401);
        assertThat(status(send("Authorization", basic(), paid(tx).replace("\"state\"", "\"otro\"")))).isEqualTo(401);
        assertThat(status(send("Authorization", basic(), paid(tx).replace("\"amount\"", "\"otro\"")))).isEqualTo(401);
        assertThat(rows(tx)).isZero();
    }

    @Test
    void rejectsAmountsThatAreNotPositiveCents() {
        String tx = tx();

        for (String amount : new String[] {"0.00", "-7.00", "7.005", "\"abc\"", "null", "99999999999.00", "1e999999999"}) {
            assertThat(status(send("Authorization", basic(), paid(tx).replace("7.00", amount)))).as("importe %s", amount).isEqualTo(401);
        }
        assertThat(rows(tx)).isZero();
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
