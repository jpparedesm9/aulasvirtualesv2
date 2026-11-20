package cloud.aulasvirtuales.lms.pagoplux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Esquema de V60 (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.2, §4.3 y §4.8). */
class PagoPluxSchemaTest extends AbstractIntegrationTest {

    /** Prefijo de los id_transaccion de la prueba: {@code pagoplux_event} es global y se limpia por él. */
    private static final String TX_PREFIX = "schema-test-";

    @Autowired DataSource dataSource;
    @Autowired Environment env;
    @Autowired TestFixtures fixtures;

    /** Instituciones creadas por la prueba; se borran al terminar (en cascada) porque las tablas de dinero son globales. */
    final List<UUID> tenants = new ArrayList<>();
    /** Conexión del dueño del esquema (Flyway): las tablas de dinero no se escriben con el rol de la aplicación en estas pruebas. */
    JdbcTemplate owner;

    @BeforeEach
    void connectAsOwner() {
        owner = new JdbcTemplate(new DriverManagerDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password")));
    }

    @AfterEach
    void cleanUp() {
        for (UUID id : tenants) owner.update("DELETE FROM tenant WHERE id = ?", id);
        owner.update("DELETE FROM pagoplux_event WHERE transaction_id LIKE ?", TX_PREFIX + "%");
    }

    TestFixtures.ProvisionedTenant provision(String prefix) {
        TestFixtures.ProvisionedTenant p = fixtures.provision(prefix);
        tenants.add(p.tenantId());
        return p;
    }

    static String tx() {
        return TX_PREFIX + UUID.randomUUID();
    }

    int count(String sql, Object... args) {
        return owner.queryForObject(sql, Integer.class, args);
    }

    void insertPayment(UUID tenantId, String provider, String externalRef) {
        owner.update("""
                INSERT INTO billing_payment (id, tenant_id, kind, amount_cents, status, paid_at, provider, external_ref)
                VALUES (?, ?, 'PLATFORM_PLAN', 2500, 'COMPLETED', now(), ?, ?)""", UUID.randomUUID(), tenantId, provider, externalRef);
    }

    void insertIntent(UUID tenantId, String purpose, String status, String transactionId) {
        insertIntent(UUID.randomUUID(), tenantId, purpose, status, transactionId, 2500, 2500, 0, null);
    }

    void insertIntent(UUID id, UUID tenantId, String purpose, String status, String transactionId, int amount, int base0, int base12, UUID paymentRef) {
        owner.update("""
                INSERT INTO payment_intent (id, tenant_id, purpose, purpose_ref, amount_cents, base0_cents, base12_cents, description,
                                            payer_id_hash, status, transaction_id, payment_ref, expires_at)
                VALUES (?, ?, ?, 'BASIC:MONTHLY', ?, ?, ?, 'Plan Basico', 'hash', ?, ?, ?, now() + interval '2 hours')""",
                id, tenantId, purpose, amount, base0, base12, status, transactionId, paymentRef);
    }

    void insertEvent(String transactionId, String state) {
        owner.update("INSERT INTO pagoplux_event (id, transaction_id, state, amount_cents, client_id_hash) VALUES (?, ?, ?, 2500, 'hash')",
                UUID.randomUUID(), transactionId, state);
    }

    @Test
    void acceptsPagoPluxSubscriptionWithoutRemoteId() {
        TestFixtures.ProvisionedTenant t = provision("pgsub");
        UUID plan = owner.queryForObject("SELECT id FROM billing_plan WHERE code = 'BASIC'", UUID.class);

        // el cobro prepago no tiene suscripción remota: paypal_subscription_id queda NULL
        assertThatCode(() -> owner.update("""
                INSERT INTO tenant_subscription (id, tenant_id, plan_id, period, source, status, paypal_subscription_id, effective_from)
                VALUES (?, ?, ?, 'MONTHLY', 'PAGOPLUX', 'ACTIVE', NULL, now())""", UUID.randomUUID(), t.tenantId(), plan))
                .doesNotThrowAnyException();

        assertThat(count("SELECT count(*) FROM tenant_subscription WHERE tenant_id = ? AND source = 'PAGOPLUX' AND paypal_subscription_id IS NULL",
                t.tenantId())).isEqualTo(1);
        // los demás orígenes siguen en pie y un origen desconocido sigue rechazado
        assertThatThrownBy(() -> owner.update("""
                INSERT INTO tenant_subscription (id, tenant_id, plan_id, period, source, status, effective_from)
                VALUES (?, ?, ?, 'MONTHLY', 'STRIPE', 'ACTIVE', now())""", UUID.randomUUID(), t.tenantId(), plan))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("tenant_subscription_source_check");
    }

    @Test
    void acceptsPagoPluxMemberSubscriptionAndCredit() {
        TestFixtures.ProvisionedTenant t = provision("pgmem");

        assertThatCode(() -> owner.update("""
                INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source)
                VALUES (?, ?, ?, 1500, 'ACTIVE', 'PAGOPLUX')""", UUID.randomUUID(), t.tenantId(), UUID.randomUUID()))
                .doesNotThrowAnyException();
        assertThatCode(() -> owner.update("""
                INSERT INTO tenant_credit (id, tenant_id, kind, units, source) VALUES (?, ?, 'AI', 100, 'PAGOPLUX')""",
                UUID.randomUUID(), t.tenantId())).doesNotThrowAnyException();

        assertThat(count("SELECT count(*) FROM member_subscription WHERE tenant_id = ? AND source = 'PAGOPLUX'", t.tenantId())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM tenant_credit WHERE tenant_id = ? AND source = 'PAGOPLUX'", t.tenantId())).isEqualTo(1);
        assertThatThrownBy(() -> owner.update("""
                INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source)
                VALUES (?, ?, ?, 1500, 'PENDING', 'STRIPE')""", UUID.randomUUID(), t.tenantId(), UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("member_subscription_source_check");
        assertThatThrownBy(() -> owner.update("""
                INSERT INTO tenant_credit (id, tenant_id, kind, units, source) VALUES (?, ?, 'AI', 100, 'STRIPE')""",
                UUID.randomUUID(), t.tenantId()))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("tenant_credit_source_check");
    }

    @Test
    void externalRefIsUniquePerProvider() {
        TestFixtures.ProvisionedTenant t = provision("pgref");
        String ref = tx();

        insertPayment(t.tenantId(), "PAGOPLUX", ref);
        assertThatThrownBy(() -> insertPayment(t.tenantId(), "PAGOPLUX", ref)).isInstanceOf(DuplicateKeyException.class);
        // la misma referencia en otro proveedor es otro pago
        assertThatCode(() -> insertPayment(t.tenantId(), "PAYPAL", ref)).doesNotThrowAnyException();
        // los pagos sin referencia externa (todos los de PayPal anteriores) no chocan entre sí
        assertThatCode(() -> {
            insertPayment(t.tenantId(), "PAGOPLUX", null);
            insertPayment(t.tenantId(), "PAGOPLUX", null);
            insertPayment(t.tenantId(), "PAYPAL", null);
        }).doesNotThrowAnyException();

        assertThat(count("SELECT count(*) FROM billing_payment WHERE tenant_id = ?", t.tenantId())).isEqualTo(5);
    }

    @Test
    void existingPaymentsDefaultToPayPalProvider() {
        TestFixtures.ProvisionedTenant t = provision("pgdef");

        // el backend anterior inserta sin conocer las columnas nuevas: queda PayPal y sin referencia
        owner.update("""
                INSERT INTO billing_payment (id, tenant_id, kind, amount_cents, status, paid_at, paypal_sale_id)
                VALUES (?, ?, 'PLATFORM_PLAN', 2500, 'COMPLETED', now(), ?)""", UUID.randomUUID(), t.tenantId(), "SALE-" + UUID.randomUUID());

        assertThat(count("SELECT count(*) FROM billing_payment WHERE tenant_id = ? AND provider = 'PAYPAL' AND external_ref IS NULL", t.tenantId()))
                .isEqualTo(1);
        assertThatThrownBy(() -> insertPayment(t.tenantId(), "STRIPE", "X"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("billing_payment_provider_check");
    }

    @Test
    void intentTransactionIdIsUniqueWhenPresent() {
        TestFixtures.ProvisionedTenant t = provision("pgtx");
        String transactionId = tx();

        insertIntent(t.tenantId(), "PLAN", "CLAIMED", transactionId);
        assertThatThrownBy(() -> insertIntent(t.tenantId(), "PLAN", "CLAIMED", transactionId)).isInstanceOf(DuplicateKeyException.class);
        // los pedidos aún sin reclamar no tienen transaction_id y conviven
        assertThatCode(() -> {
            insertIntent(t.tenantId(), "PLAN", "PENDING", null);
            insertIntent(t.tenantId(), "PACK", "PENDING", null);
        }).doesNotThrowAnyException();

        assertThat(count("SELECT count(*) FROM payment_intent WHERE tenant_id = ?", t.tenantId())).isEqualTo(3);
    }

    @Test
    void eventIsUniquePerTransactionAndState() {
        String transactionId = tx();

        insertEvent(transactionId, "PAGADO");
        assertThatThrownBy(() -> insertEvent(transactionId, "PAGADO")).isInstanceOf(DuplicateKeyException.class);
        // otro estado de la misma transacción es otro aviso
        assertThatCode(() -> insertEvent(transactionId, "RECHAZADO")).doesNotThrowAnyException();

        assertThat(count("SELECT count(*) FROM pagoplux_event WHERE transaction_id = ?", transactionId)).isEqualTo(2);
    }

    @Test
    void intentStatusCheckRejectsUnknown() {
        TestFixtures.ProvisionedTenant t = provision("pgst");

        for (String status : List.of("PENDING", "CLAIMED", "SETTLING", "PAID", "REVIEW", "EXPIRED")) {
            assertThatCode(() -> insertIntent(t.tenantId(), "MEMBERSHIP", status, null)).as("estado %s", status).doesNotThrowAnyException();
        }
        assertThatThrownBy(() -> insertIntent(t.tenantId(), "PLAN", "WHATEVER", null))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("payment_intent_status_check");
        assertThatThrownBy(() -> insertIntent(t.tenantId(), "DONATION", "PENDING", null))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("payment_intent_purpose_check");
    }

    @Test
    void intentAmountsMustBePositiveAndBreakdownMustSumToTotal() {
        TestFixtures.ProvisionedTenant t = provision("pgamt");

        assertThatCode(() -> insertIntent(UUID.randomUUID(), t.tenantId(), "PLAN", "PENDING", null, 2500, 0, 2500, null)).doesNotThrowAnyException();
        assertThatCode(() -> insertIntent(UUID.randomUUID(), t.tenantId(), "PLAN", "PENDING", null, 2500, 1000, 1500, null)).doesNotThrowAnyException();
        assertThatThrownBy(() -> insertIntent(UUID.randomUUID(), t.tenantId(), "PLAN", "PENDING", null, 0, 0, 0, null))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("payment_intent_amount_cents_check");
        assertThatThrownBy(() -> insertIntent(UUID.randomUUID(), t.tenantId(), "PLAN", "PENDING", null, 2500, 2000, 0, null))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("payment_intent_breakdown_check");
        assertThatThrownBy(() -> insertIntent(UUID.randomUUID(), t.tenantId(), "PLAN", "PENDING", null, 2500, 3000, -500, null))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingTenantCascadesIntentsEvenWhenTheyReferenceAPayment() {
        TestFixtures.ProvisionedTenant t = provision("pgcas");
        UUID paymentId = UUID.randomUUID();
        owner.update("""
                INSERT INTO billing_payment (id, tenant_id, kind, amount_cents, status, paid_at, provider, external_ref)
                VALUES (?, ?, 'PLATFORM_PLAN', 2500, 'COMPLETED', now(), 'PAGOPLUX', ?)""", paymentId, t.tenantId(), tx());
        insertIntent(UUID.randomUUID(), t.tenantId(), "PLAN", "PAID", tx(), 2500, 2500, 0, paymentId);
        assertThat(count("SELECT count(*) FROM payment_intent WHERE tenant_id = ?", t.tenantId())).isEqualTo(1);

        owner.update("DELETE FROM tenant WHERE id = ?", t.tenantId());

        assertThat(count("SELECT count(*) FROM payment_intent WHERE tenant_id = ?", t.tenantId())).isZero();
        assertThat(count("SELECT count(*) FROM billing_payment WHERE tenant_id = ?", t.tenantId())).isZero();
    }

    @Test
    void intentPaymentRefMustPointToAnExistingPayment() {
        TestFixtures.ProvisionedTenant t = provision("pgref2");

        assertThatThrownBy(() -> insertIntent(UUID.randomUUID(), t.tenantId(), "PLAN", "PAID", tx(), 2500, 2500, 0, UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("payment_intent_payment_ref_fkey");
    }

    @Test
    void bothTablesAreGlobalAndWritableByTheApplicationRole() {
        TestFixtures.ProvisionedTenant t = provision("pgglb");
        // sin RLS ni contexto de institución: el rol de la aplicación (aulas_app) lee y escribe por los privilegios por defecto
        JdbcTemplate app = new JdbcTemplate(dataSource);
        UUID intentId = UUID.randomUUID();
        String transactionId = tx();
        app.update("""
                INSERT INTO payment_intent (id, tenant_id, purpose, purpose_ref, amount_cents, base0_cents, base12_cents, description,
                                            payer_id_hash, status, expires_at)
                VALUES (?, ?, 'MEMBERSHIP', ?, 1500, 1500, 0, 'Membresia', 'hash', 'PENDING', now() + interval '2 hours')""",
                intentId, t.tenantId(), UUID.randomUUID().toString());
        app.update("INSERT INTO pagoplux_event (id, transaction_id, state, amount_cents) VALUES (?, ?, 'PAGADO', 1500)", UUID.randomUUID(), transactionId);

        assertThat(app.queryForObject("SELECT count(*) FROM payment_intent WHERE id = ?", Integer.class, intentId)).isEqualTo(1);
        assertThat(app.queryForObject("SELECT count(*) FROM pagoplux_event WHERE transaction_id = ?", Integer.class, transactionId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pg_class WHERE relname IN ('payment_intent', 'pagoplux_event') AND relrowsecurity")).isZero();
        assertThat(count("SELECT count(*) FROM information_schema.columns WHERE table_name = 'pagoplux_event' AND column_name = 'tenant_id'")).isZero();
    }

    @Test
    void theQuarantineTableIsGlobalAndItsChecksRejectFreeValues() {
        // V61: el rol de la aplicación escribe sin contexto de institución; sin RLS ni tenant_id, como pagoplux_event
        JdbcTemplate app = new JdbcTemplate(dataSource);
        UUID ok = UUID.randomUUID();
        app.update("INSERT INTO pagoplux_rejected_notice (id, reason, failing_fields, transaction_id, state, amount_cents, body_size)"
                + " VALUES (?, 'INVALID_FIELDS', 'state,amount', 'tx-1', 'ANULADO', NULL, 120)", ok);
        try {
            assertThat(app.queryForObject("SELECT count(*) FROM pagoplux_rejected_notice WHERE id = ? AND received_at IS NOT NULL", Integer.class, ok)).isEqualTo(1);
            assertThat(count("SELECT count(*) FROM pg_class WHERE relname = 'pagoplux_rejected_notice' AND relrowsecurity")).isZero();
            assertThat(count("SELECT count(*) FROM information_schema.columns WHERE table_name = 'pagoplux_rejected_notice' AND column_name = 'tenant_id'")).isZero();
            String insert = "INSERT INTO pagoplux_rejected_notice (id, reason, failing_fields, transaction_id, state, amount_cents, body_size) VALUES (?, ?, ?, ?, ?, ?, ?)";
            // motivo fuera de la lista, campos que no son nombres, valores con símbolos o desmesurados, importes y tamaños negativos
            Object[][] bad = {
                    {"OTRO", null, null, null, null, 1},
                    {"INVALID_FIELDS", "state;DROP", null, null, null, 1},
                    {"INVALID_FIELDS", "state", "tx<1>", null, null, 1},
                    {"INVALID_FIELDS", "state", "t".repeat(129), null, null, 1},
                    {"INVALID_FIELDS", "state", null, "PAGADO\n", null, 1},
                    {"INVALID_FIELDS", "state", null, "E".repeat(33), null, 1},
                    {"INVALID_FIELDS", "amount", null, null, -1, 1},
                    {"NOT_JSON", null, null, null, null, -1}};
            for (Object[] b : bad) {
                assertThatThrownBy(() -> owner.update(insert, UUID.randomUUID(), b[0], b[1], b[2], b[3], b[4], b[5]))
                        .as("fila %s", java.util.Arrays.toString(b)).isInstanceOf(DataIntegrityViolationException.class);
            }
        } finally {
            owner.update("DELETE FROM pagoplux_rejected_notice WHERE id = ?", ok);
        }
    }

    @Test
    void theQuarantineTableHasAnOptionalResolvedAtAndTheRowsOfV61StillRead() {
        // V62 (aditiva): resolved_at, nula por defecto. Una fila escrita como lo hacía V61 (sin la columna) se sigue escribiendo y
        // leyendo por nombre de columna, que es lo que hace el backend anterior (N-1) con la tabla ya migrada
        assertThat(owner.queryForMap("SELECT data_type, is_nullable, column_default FROM information_schema.columns"
                + " WHERE table_name = 'pagoplux_rejected_notice' AND column_name = 'resolved_at'"))
                .containsEntry("data_type", "timestamp with time zone").containsEntry("is_nullable", "YES").containsEntry("column_default", null);
        JdbcTemplate app = new JdbcTemplate(dataSource);
        UUID id = UUID.randomUUID();
        app.update("INSERT INTO pagoplux_rejected_notice (id, reason, failing_fields, transaction_id, state, amount_cents, body_size)"
                + " VALUES (?, 'INVALID_FIELDS', 'amount', 'tx-v61', 'PAGADO', 700, 120)", id);
        try {
            assertThat(app.queryForObject("SELECT count(*) FROM pagoplux_rejected_notice WHERE id = ? AND resolved_at IS NULL", Integer.class, id)).isEqualTo(1);
            String read = app.queryForObject("SELECT id, received_at, reason, failing_fields, transaction_id, state, amount_cents, body_size"
                    + " FROM pagoplux_rejected_notice WHERE id = ?", (rs, n) -> rs.getString("state") + "/" + rs.getInt("amount_cents"), id);
            assertThat(read).isEqualTo("PAGADO/700");
            // el rol de la aplicación la resuelve (privilegios por defecto de la tabla) y la fila se conserva
            assertThat(app.update("UPDATE pagoplux_rejected_notice SET resolved_at = now() WHERE id = ? AND resolved_at IS NULL", id)).isEqualTo(1);
            assertThat(app.queryForObject("SELECT count(*) FROM pagoplux_rejected_notice WHERE id = ? AND resolved_at IS NOT NULL", Integer.class, id)).isEqualTo(1);
        } finally {
            owner.update("DELETE FROM pagoplux_rejected_notice WHERE id = ?", id);
        }
    }

    @Test
    void theQuarantineTableHasTheOptionalLinkToItsNoticeAndTheDiscardNote() {
        // V63 (aditiva): registered_event_id y discard_note, nulas por defecto
        assertThat(owner.queryForMap("SELECT data_type, is_nullable, column_default FROM information_schema.columns"
                + " WHERE table_name = 'pagoplux_rejected_notice' AND column_name = 'registered_event_id'"))
                .containsEntry("data_type", "uuid").containsEntry("is_nullable", "YES").containsEntry("column_default", null);
        assertThat(owner.queryForMap("SELECT data_type, is_nullable, column_default FROM information_schema.columns"
                + " WHERE table_name = 'pagoplux_rejected_notice' AND column_name = 'discard_note'"))
                .containsEntry("data_type", "text").containsEntry("is_nullable", "YES").containsEntry("column_default", null);
        // una fila escrita como lo hacían V61 y V62 (sin las columnas nuevas) se sigue escribiendo, leyendo por nombre y resolviendo (N-1)
        JdbcTemplate app = new JdbcTemplate(dataSource);
        UUID id = UUID.randomUUID();
        app.update("INSERT INTO pagoplux_rejected_notice (id, reason, failing_fields, transaction_id, state, amount_cents, body_size)"
                + " VALUES (?, 'INVALID_FIELDS', 'amount', 'tx-v63', 'PAGADO', 700, 120)", id);
        try {
            assertThat(app.queryForObject("SELECT count(*) FROM pagoplux_rejected_notice WHERE id = ? AND resolved_at IS NULL"
                    + " AND registered_event_id IS NULL AND discard_note IS NULL", Integer.class, id)).isEqualTo(1);
            String read = app.queryForObject("SELECT id, received_at, reason, failing_fields, transaction_id, state, amount_cents, body_size, resolved_at"
                    + " FROM pagoplux_rejected_notice WHERE id = ?", (rs, n) -> rs.getString("state") + "/" + rs.getInt("amount_cents"), id);
            assertThat(read).isEqualTo("PAGADO/700");
            assertThat(app.update("UPDATE pagoplux_rejected_notice SET resolved_at = now() WHERE id = ? AND resolved_at IS NULL", id)).isEqualTo(1);
            // el rol de la aplicación escribe las dos columnas nuevas (privilegios por defecto de la tabla)
            assertThat(app.update("UPDATE pagoplux_rejected_notice SET resolved_at = NULL, discard_note = 'No corresponde' WHERE id = ?", id)).isEqualTo(1);
            assertThat(app.queryForObject("SELECT discard_note FROM pagoplux_rejected_notice WHERE id = ?", String.class, id)).isEqualTo("No corresponde");
        } finally {
            owner.update("DELETE FROM pagoplux_rejected_notice WHERE id = ?", id);
        }
    }

    @Test
    void deletingTheLinkedNoticeLeavesTheQuarantineRowWithoutALinkAndTheLinkMustPointToANotice() {
        String transactionId = tx();
        insertEvent(transactionId, "PAGADO");
        UUID eventId = owner.queryForObject("SELECT id FROM pagoplux_event WHERE transaction_id = ?", UUID.class, transactionId);
        UUID id = UUID.randomUUID();
        owner.update("INSERT INTO pagoplux_rejected_notice (id, reason, state, amount_cents, body_size, resolved_at, registered_event_id)"
                + " VALUES (?, 'INVALID_FIELDS', 'PAGADO', 700, 120, now(), ?)", id, eventId);
        try {
            assertThat(count("SELECT count(*) FROM pagoplux_rejected_notice WHERE id = ? AND registered_event_id = ?", id, eventId)).isEqualTo(1);
            // un enlace a un aviso que no existe lo rechaza la clave foránea
            assertThatThrownBy(() -> owner.update("INSERT INTO pagoplux_rejected_notice (id, reason, body_size, registered_event_id)"
                    + " VALUES (?, 'NOT_JSON', 1, ?)", UUID.randomUUID(), UUID.randomUUID()))
                    .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("pagoplux_rejected_notice_registered_event_id_fkey");

            // ON DELETE SET NULL: borrar el aviso no borra ni bloquea la fila; solo se pierde el enlace
            assertThat(owner.update("DELETE FROM pagoplux_event WHERE id = ?", eventId)).isEqualTo(1);

            assertThat(count("SELECT count(*) FROM pagoplux_rejected_notice WHERE id = ? AND registered_event_id IS NULL AND resolved_at IS NOT NULL", id)).isEqualTo(1);
        } finally {
            owner.update("DELETE FROM pagoplux_rejected_notice WHERE id = ?", id);
        }
    }

    @Test
    void theDiscardNoteMustBeBetweenOneAndFiveHundredCharacters() {
        String insert = "INSERT INTO pagoplux_rejected_notice (id, reason, body_size, resolved_at, discard_note) VALUES (?, 'NOT_JSON', 1, now(), ?)";
        List<UUID> inserted = new ArrayList<>();
        try {
            for (String ok : new String[] {"x", "n".repeat(500), null}) {
                UUID id = UUID.randomUUID();
                assertThatCode(() -> owner.update(insert, id, ok)).as("nota de %s caracteres", ok == null ? "nulos" : ok.length()).doesNotThrowAnyException();
                inserted.add(id);
            }
            for (String bad : new String[] {"", "n".repeat(501)}) {
                assertThatThrownBy(() -> owner.update(insert, UUID.randomUUID(), bad)).as("nota de %s caracteres", bad.length())
                        .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("pagoplux_rejected_notice_discard_note_check");
            }
        } finally {
            for (UUID id : inserted) owner.update("DELETE FROM pagoplux_rejected_notice WHERE id = ?", id);
        }
    }
}
