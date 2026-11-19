package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.CreditKind;
import cloud.aulasvirtuales.lms.billing.internal.AddonPackStore.Pack;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.PaidIntent;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.Quote;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.QuoteRequest;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.CreateIntent;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.Payer;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Paquetes con PagoPlux (spec 2026-11-18 §4.6 PACK): cotización con el precio del catálogo, acreditación de las unidades y del bono con
 * el mismo criterio que PayPal, un solo pago {@code ADDON_PACK} con {@code provider = 'PAGOPLUX'}, idempotencia por
 * {@code (provider, external_ref)} también con dos llamadas solapadas, atomicidad pago + créditos y el camino de PayPal sin cambios.
 */
class PagoPluxPackPurposeTest extends BillingTestSupport {

    @Autowired PagoPluxPackPurpose purpose;
    @Autowired AddonPackStore packs;
    @Autowired CreditStore credits;
    @Autowired PaymentStore payments;
    @Autowired PackOrderStore orders;
    @Autowired IntentService intentService;

    // ------------------------------------------------------------------ utilidades

    private Quote quote(String ref) { return purpose.quote(new QuoteRequest(t.tenantId(), t.adminUserId(), "PACK", ref)); }

    private PaidIntent paid(String code, String transactionId) {
        return new PaidIntent(UUID.randomUUID(), t.tenantId(), t.adminUserId(), "PACK", code, packs.byCode(code.trim().toUpperCase(Locale.ROOT)).orElseThrow().priceCents(),
                transactionId, "voucher-" + transactionId, Instant.now());
    }

    private UUID fulfill(String code, String transactionId) { return purpose.fulfill(paid(code, transactionId)); }

    private static String tx() { return "TX-" + UUID.randomUUID(); }

    private long count(String sql) { return superuserCount(sql); }

    private long paymentsOf(String transactionId) {
        return count("SELECT count(*) FROM billing_payment WHERE provider = 'PAGOPLUX' AND external_ref = '" + transactionId + "'");
    }

    private long creditRows(String reference) {
        return count("SELECT count(*) FROM tenant_credit WHERE tenant_id = '" + t.tenantId() + "' AND reference = '" + reference + "'");
    }

    private long balance(CreditKind kind) { return credits.balance(t.tenantId(), kind); }

    private PaymentStore.Payment payment() {
        return new PaymentStore.Payment(UUID.randomUUID(), t.tenantId(), null, "ADDON_PACK", 700, null, "COMPLETED", Instant.now(), null);
    }

    private static void assertCode(Throwable e, ErrorCode code) {
        assertThat(e).isInstanceOf(DomainException.class);
        assertThat(((DomainException) e).code()).isEqualTo(code);
    }

    /** Ejecuta {@code body} con el paquete {@code code} desactivado y lo deja como estaba. */
    private void withInactive(String code, Runnable body) {
        boolean was = packs.byCode(code).orElseThrow().active();
        superuser("UPDATE billing_addon_pack SET active = false WHERE code = '" + code + "'");
        try {
            body.run();
        } finally {
            superuser("UPDATE billing_addon_pack SET active = " + was + " WHERE code = '" + code + "'");
        }
    }

    private Connection superuserConnection() throws SQLException {
        return DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"));
    }

    /**
     * Lanza dos llamadas solapadas de verdad sobre el mismo id de transacción: otra conexión retiene sin confirmar una fila de pago con
     * esa referencia, así que las dos llegan al INSERT y esperan en el índice único; al deshacer la fila retenida compiten por la
     * inserción (una gana y la otra espera a que la ganadora confirme). Devuelve los dos resultados.
     */
    private <T> List<T> race(String transactionId, Callable<T> call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (Connection holder = superuserConnection()) {
            holder.setAutoCommit(false);
            try (Statement st = holder.createStatement()) {
                st.execute("INSERT INTO billing_payment (id, tenant_id, kind, amount_cents, status, paid_at, provider, external_ref) VALUES ('"
                        + UUID.randomUUID() + "', '" + t.tenantId() + "', 'ADDON_PACK', 1, 'COMPLETED', now(), 'PAGOPLUX', '" + transactionId + "')");
            }
            Future<T> a = pool.submit(call);
            Future<T> b = pool.submit(call);
            awaitWaiters(holder, 2);
            holder.rollback();   // suelta el índice: los dos compiten de verdad
            return List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    /** Espera hasta que haya {@code n} sesiones esperando (sin concesión) a otra transacción: las dos llamadas bloqueadas en el índice único. */
    private static void awaitWaiters(Connection c, int n) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT count(*) FROM pg_locks WHERE locktype = 'transactionid' AND NOT granted")) {
                rs.next();
                if (rs.getLong(1) >= n) return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Las dos llamadas no llegaron a esperar en el índice único del pago");
    }

    // ------------------------------------------------------------------ cotización

    @Test
    void quoteUsesPackPrice() {
        Pack meet = packs.byCode("MEET_1000").orElseThrow();
        assertThat(purpose.supports("PACK")).isTrue();
        assertThat(purpose.supports("PLAN")).isFalse();
        assertThat(purpose.supports("MEMBERSHIP")).isFalse();

        Quote q = quote("MEET_1000");
        assertThat(q.amountCents()).isEqualTo(meet.priceCents()).isEqualTo(600);
        assertThat(q.description()).isEqualTo("Aulas Virtuales · " + meet.name());
        assertThat(quote("AI_1000").amountCents()).isEqualTo(packs.byCode("AI_1000").orElseThrow().priceCents()).isEqualTo(700);

        // el precio sale del catálogo, nunca del cliente: si el superadmin lo cambia, la cotización lo sigue
        superuser("UPDATE billing_addon_pack SET price_cents = 650 WHERE code = 'MEET_1000'");
        try {
            assertThat(quote("MEET_1000").amountCents()).isEqualTo(650);
        } finally {
            superuser("UPDATE billing_addon_pack SET price_cents = " + meet.priceCents() + " WHERE code = 'MEET_1000'");
        }
        // el código se normaliza como en el checkout de PayPal
        assertThat(quote(" ai_1000 ").amountCents()).isEqualTo(700);
    }

    @Test
    void quoteRejectsInactivePack() {
        withInactive("AI_1000", () -> {
            assertThatThrownBy(() -> quote("AI_1000")).satisfies(e -> assertCode(e, ErrorCode.PACK_NOT_FOUND));
            assertThat(ErrorCode.PACK_NOT_FOUND.status().value()).isEqualTo(404);
            assertThat(quote("MEET_1000").amountCents()).isEqualTo(600);   // los demás siguen
        });
        assertThat(quote("AI_1000").amountCents()).isEqualTo(700);
        assertThatThrownBy(() -> quote("NOPE")).satisfies(e -> assertCode(e, ErrorCode.PACK_NOT_FOUND));
        assertThatThrownBy(() -> quote("")).satisfies(e -> assertCode(e, ErrorCode.PACK_NOT_FOUND));
        assertThatThrownBy(() -> quote(null)).satisfies(e -> assertCode(e, ErrorCode.VALIDATION));
    }

    // ------------------------------------------------------------------ tope por referencia (C6)

    private CreateIntent packIntent(String ref) {
        return new CreateIntent(t.tenantId(), t.adminUserId(), "PACK", ref, new Payer("1710034065", "Admin", "0991234567", "Calle 1", "admin@x.test"));
    }

    private long packIntents(String ref) {
        return count("SELECT count(*) FROM payment_intent WHERE tenant_id = '" + t.tenantId() + "' AND purpose = 'PACK' AND purpose_ref = '" + ref + "'");
    }

    @Test
    void spellingsOfOnePackCodeShareThePerReferenceCapAndAreStoredCanonical() {
        PagoPluxTestSettings.configure(settings, rootId);
        try {
            for (String s : new String[] {"AI_1000", "ai_1000", " Ai_1000 ", "aI_1000", "\tai_1000"}) intentService.create(packIntent(s));

            assertThatThrownBy(() -> intentService.create(packIntent("Ai_1000"))).satisfies(e -> assertCode(e, ErrorCode.RATE_LIMITED));
            assertThat(packIntents("AI_1000")).isEqualTo(5);
            assertThat(count("SELECT count(*) FROM payment_intent WHERE tenant_id = '" + t.tenantId() + "'")).isEqualTo(5);

            // un código inexistente sigue siendo 404 sin fila; otro paquete sigue pasando (el tope de la institución es 10)
            assertThatThrownBy(() -> intentService.create(packIntent("no_existe"))).satisfies(e -> assertCode(e, ErrorCode.PACK_NOT_FOUND));
            intentService.create(packIntent("meet_1000"));
            assertThat(packIntents("MEET_1000")).isEqualTo(1);
            assertThat(count("SELECT count(*) FROM payment_intent WHERE tenant_id = '" + t.tenantId() + "'")).isEqualTo(6);
        } finally {
            PagoPluxTestSettings.clear(settings, rootId);
        }
    }

    // ------------------------------------------------------------------ liquidación

    @Test
    void fulfillCreditsUnitsAndRecordsPayment() {
        api.get(admin, "/api/tenant/billing");   // llena la caché de derechos: la acreditación debe invalidarla
        assertThat(balance(CreditKind.AI)).isZero();
        PaidIntent p = paid("AI_1000", tx());

        UUID paymentId = purpose.fulfill(p);

        assertThat(balance(CreditKind.AI)).isEqualTo(1000);
        assertThat(balance(CreditKind.MEETING)).isZero();
        assertThat(balance(CreditKind.RECORDING)).isZero();
        assertThat(count("SELECT count(*) FROM billing_payment WHERE id = '" + paymentId + "' AND provider = 'PAGOPLUX' AND external_ref = '" + p.transactionId()
                + "' AND paypal_sale_id IS NULL AND kind = 'ADDON_PACK' AND status = 'COMPLETED' AND NOT late_charge AND amount_cents = " + p.amountCents()
                + " AND subscription_id IS NULL AND tenant_id = '" + t.tenantId() + "'")).isEqualTo(1);
        assertThat(paymentsOf(p.transactionId())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM tenant_credit WHERE tenant_id = '" + t.tenantId() + "' AND kind = 'AI' AND units = 1000 AND source = 'PAGOPLUX'"
                + " AND reference = 'PAGOPLUX " + p.transactionId() + "' AND note = 'Paquete de IA' AND created_by = '" + t.adminUserId() + "'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM tenant_credit WHERE tenant_id = '" + t.tenantId() + "'")).isEqualTo(1);   // sin bono: una sola fila
        assertThat(payments.idByExternal("PAGOPLUX", p.transactionId())).contains(paymentId);

        assertThat(TenantApi.<Integer>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.quotas.aiCalls.credits")).isEqualTo(1000);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.payments[0].id")).isEqualTo(paymentId.toString());
        assertThat(count("SELECT count(*) FROM tenant_pack_order WHERE tenant_id = '" + t.tenantId() + "'")).isZero();   // PagoPlux no usa pedidos de PayPal
    }

    @Test
    void fulfillGrantsBonusLikePayPal() {
        PaidIntent p = paid("MEET_1000", tx());
        purpose.fulfill(p);

        assertThat(balance(CreditKind.MEETING)).isEqualTo(1000);
        assertThat(balance(CreditKind.RECORDING)).isEqualTo(100);   // bonificación del paquete
        String reference = "PAGOPLUX " + p.transactionId();
        assertThat(creditRows(reference)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM tenant_credit WHERE tenant_id = '" + t.tenantId() + "' AND source = 'PAGOPLUX' AND reference = '" + reference
                + "' AND kind = 'MEETING' AND units = 1000 AND note = 'Paquete de reuniones'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM tenant_credit WHERE tenant_id = '" + t.tenantId() + "' AND source = 'PAGOPLUX' AND reference = '" + reference
                + "' AND kind = 'RECORDING' AND units = 100 AND note = 'Paquete de reuniones (bonificación)'")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.quotas.meetingMinutes.credits")).isEqualTo(1000);
        assertThat(TenantApi.<Integer>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.quotas.recordingMinutes.credits")).isEqualTo(100);
    }

    @Test
    void fulfillRecordsTheAmountReceivedAndNormalizesTheCode() {
        PaidIntent p = new PaidIntent(UUID.randomUUID(), t.tenantId(), t.adminUserId(), "PACK", " meet_1000 ", 612, tx(), "v", Instant.now());
        UUID id = purpose.fulfill(p);
        assertThat(payments.byId(id).orElseThrow().amountCents()).isEqualTo(612);   // lo cobrado, no el precio de hoy del catálogo
        assertThat(balance(CreditKind.MEETING)).isEqualTo(1000);
    }

    @Test
    void fulfillIsIdempotent() {
        PaidIntent p = paid("MEET_1000", tx());
        UUID first = purpose.fulfill(p);
        UUID again = purpose.fulfill(p);

        assertThat(again).isEqualTo(first);
        assertThat(paymentsOf(p.transactionId())).isEqualTo(1);
        assertThat(creditRows("PAGOPLUX " + p.transactionId())).isEqualTo(2);
        assertThat(balance(CreditKind.MEETING)).isEqualTo(1000);
        assertThat(balance(CreditKind.RECORDING)).isEqualTo(100);

        // otro pedido con el mismo id de transacción tampoco acredita de nuevo
        UUID other = purpose.fulfill(new PaidIntent(UUID.randomUUID(), t.tenantId(), t.adminUserId(), "PACK", "MEET_1000", p.amountCents(), p.transactionId(), "v2", Instant.now()));
        assertThat(other).isEqualTo(first);
        assertThat(balance(CreditKind.MEETING)).isEqualTo(1000);

        // otro id de transacción es otra compra: acredita otra vez
        fulfill("MEET_1000", tx());
        assertThat(balance(CreditKind.MEETING)).isEqualTo(2000);
        assertThat(count("SELECT count(*) FROM billing_payment WHERE tenant_id = '" + t.tenantId() + "' AND kind = 'ADDON_PACK'")).isEqualTo(2);
    }

    @Test
    void fulfillStillCreditsAPackDeactivatedAfterTheQuote() {
        PaidIntent p = paid("AI_1000", tx());
        withInactive("AI_1000", () -> purpose.fulfill(p));   // el dinero ya se cobró: se acredita igual
        assertThat(balance(CreditKind.AI)).isEqualTo(1000);
        assertThat(paymentsOf(p.transactionId())).isEqualTo(1);
    }

    @Test
    void fulfillOfAnUnknownPackIsAPermanentConflictWithoutEffects() {
        String tx = tx();
        PaidIntent p = new PaidIntent(UUID.randomUUID(), t.tenantId(), t.adminUserId(), "PACK", "NOPE", 600, tx, "v", Instant.now());
        assertThatThrownBy(() -> purpose.fulfill(p)).satisfies(e -> assertCode(e, ErrorCode.VALIDATION));
        assertThat(ErrorCode.VALIDATION.status().value()).isEqualTo(422);
        assertThat(paymentsOf(tx)).isZero();
        assertThat(count("SELECT count(*) FROM tenant_credit WHERE tenant_id = '" + t.tenantId() + "'")).isZero();
        assertThat(count("SELECT count(*) FROM billing_payment WHERE tenant_id = '" + t.tenantId() + "'")).isZero();
    }

    /**
     * El pago y los créditos van en una sola transacción: si el crédito falla (aquí un disparador de prueba que rechaza la inserción),
     * no queda el pago, y el reintento posterior sí acredita y asienta una sola vez.
     */
    @Test
    void aCreditFailureRollsBackThePaymentAndTheRetryCredits() {
        String tx = tx();
        PaidIntent p = paid("MEET_1000", tx);
        superuser("""
                CREATE OR REPLACE FUNCTION pack_test_fail_credit() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'prueba: fallo al acreditar'; END $$""",
                "CREATE TRIGGER pack_test_fail_credit BEFORE INSERT ON tenant_credit FOR EACH ROW WHEN (NEW.reference = 'PAGOPLUX " + tx
                        + "') EXECUTE FUNCTION pack_test_fail_credit()");
        try {
            assertThatThrownBy(() -> purpose.fulfill(p)).isInstanceOf(RuntimeException.class).isNotInstanceOf(DomainException.class);   // transitorio: se reintenta
            assertThat(paymentsOf(tx)).isZero();
            assertThat(creditRows("PAGOPLUX " + tx)).isZero();
        } finally {
            superuser("DROP TRIGGER IF EXISTS pack_test_fail_credit ON tenant_credit", "DROP FUNCTION IF EXISTS pack_test_fail_credit()");
        }
        UUID id = purpose.fulfill(p);
        assertThat(payments.idByExternal("PAGOPLUX", tx)).contains(id);
        assertThat(paymentsOf(tx)).isEqualTo(1);
        assertThat(balance(CreditKind.MEETING)).isEqualTo(1000);
    }

    /**
     * Dos {@code fulfill} solapados del mismo id de transacción (el reintento de la liquidación con el primero aún en curso): los dos
     * esperan en el índice único del pago; un solo pago, los créditos aplicados una vez y el mismo id devuelto.
     */
    @Test
    void overlappingFulfillsForTheSameTransactionCreditOnce() throws Exception {
        PaidIntent p = paid("MEET_1000", tx());

        List<UUID> ids = race(p.transactionId(), () -> purpose.fulfill(p));

        assertThat(ids).hasSize(2).doesNotContainNull();
        assertThat(ids.get(0)).isEqualTo(ids.get(1));
        assertThat(paymentsOf(p.transactionId())).isEqualTo(1);
        assertThat(payments.idByExternal("PAGOPLUX", p.transactionId())).contains(ids.get(0));
        assertThat(creditRows("PAGOPLUX " + p.transactionId())).isEqualTo(2);   // el paquete y su bono, una vez
        assertThat(balance(CreditKind.MEETING)).isEqualTo(1000);
        assertThat(balance(CreditKind.RECORDING)).isEqualTo(100);
        assertThat(count("SELECT count(*) FROM billing_payment WHERE tenant_id = '" + t.tenantId() + "'")).isEqualTo(1);
    }

    @Test
    void insertExternalIfAbsentLetsExactlyOneCallerWin() throws Exception {
        String tx = tx();
        assertThat(payments.insertExternalIfAbsent(payment(), PaymentStore.PROVIDER_PAGOPLUX, tx)).isTrue();
        assertThat(payments.insertExternalIfAbsent(payment(), PaymentStore.PROVIDER_PAGOPLUX, tx)).isFalse();
        assertThat(paymentsOf(tx)).isEqualTo(1);
        // la unicidad es por (proveedor, referencia): el mismo texto de otro proveedor es otro pago
        assertThat(payments.insertExternalIfAbsent(payment(), "PAYPAL", tx)).isTrue();
        assertThatThrownBy(() -> payments.insertExternalIfAbsent(payment(), PaymentStore.PROVIDER_PAGOPLUX, " ")).isInstanceOf(IllegalArgumentException.class);

        String solapada = tx();
        List<Boolean> won = race(solapada, () -> payments.insertExternalIfAbsent(payment(), PaymentStore.PROVIDER_PAGOPLUX, solapada));
        assertThat(won).containsExactlyInAnyOrder(true, false);
        assertThat(paymentsOf(solapada)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ PayPal sin cambios

    /** El camino de PayPal (caso de PackFlowTest): mismas unidades y bono, origen {@code PAYPAL_ORDER}, pago sin proveedor externo y sin repetirse. */
    @Test
    void paypalPackFlowUnchanged() {
        UUID orderId = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/billing/packs/MEET_1000/checkout", "{}"), "$.orderId"));
        String paypalId = orders.byId(orderId).orElseThrow().paypalOrderId();
        FakePayPal.get().approveOrder(paypalId);
        String body = "{\"orderId\":\"" + orderId + "\"}";
        assertThat(api.post(admin, "/api/tenant/billing/packs/return", body).getResponse().getStatus()).isEqualTo(200);
        assertThat(api.post(admin, "/api/tenant/billing/packs/return", body).getResponse().getStatus()).isEqualTo(200);   // repetir no duplica

        String reference = "PayPal CAP-" + paypalId;
        assertThat(balance(CreditKind.MEETING)).isEqualTo(1000);
        assertThat(balance(CreditKind.RECORDING)).isEqualTo(100);
        assertThat(count("SELECT count(*) FROM tenant_credit WHERE tenant_id = '" + t.tenantId() + "' AND source = 'PAYPAL_ORDER' AND reference = '" + reference
                + "' AND created_by = '" + t.adminUserId() + "'")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM tenant_credit WHERE tenant_id = '" + t.tenantId() + "' AND source = 'PAGOPLUX'")).isZero();
        assertThat(count("SELECT count(*) FROM billing_payment WHERE tenant_id = '" + t.tenantId() + "' AND kind = 'ADDON_PACK' AND provider = 'PAYPAL' AND external_ref IS NULL"
                + " AND paypal_sale_id = 'CAP-" + paypalId + "' AND amount_cents = 600")).isEqualTo(1);
        assertThat(orders.byId(orderId).orElseThrow().status()).isEqualTo(PackOrderStore.COMPLETED);
    }
}
