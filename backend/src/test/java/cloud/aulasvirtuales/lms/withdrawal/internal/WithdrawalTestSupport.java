package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Base de las pruebas de retiros: hereda de {@link BillingTestSupport} (mismo contexto de Spring, instituciones que se borran en
 * cascada al terminar, token del portal) y añade saldo de prueba, sumas del libro mayor y limpieza de los ajustes de retiro.
 */
public abstract class WithdrawalTestSupport extends BillingTestSupport {

    protected static final String PAYPAL_DEST = "{\"paypalEmail\":\"pagos@instituto.test\"}";
    protected static final String BANK_DEST = """
            {"holderName":"Instituto Andino","bankName":"Banco del Pacífico","country":"EC","accountType":"SAVINGS",\
            "accountNumber":"2201 3344 5566","documentId":"1790012345001"}""";
    protected static final String ACCOUNT = "220133445566";
    protected static final String DOCUMENT = "1790012345001";

    @Autowired protected WithdrawalStore withdrawals;
    @Autowired protected WithdrawalLedgerStore withdrawalLedger;
    @Autowired protected TenantBalance tenantBalance;
    @Autowired protected WithdrawalSettings withdrawalSettings;

    @AfterEach
    void clearWithdrawalSettings() {
        for (String k : List.of(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, SettingKeys.BILLING_CONTACT_EMAIL)) {
            settings.clear(rootId, k);
        }
    }

    protected JdbcClient jdbc() { return JdbcClient.create(dataSource); }

    /** Saldo de prueba con un ADJUSTMENT positivo (no depende de los pagos de B), disponible desde {@code availableAt}. */
    protected void credit(UUID tenantId, long cents, Instant availableAt) {
        jdbc().sql("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, note) VALUES (:id, :t, 'ADJUSTMENT', :a, :at, 'saldo de prueba')")
                .param("id", UUID.randomUUID()).param("t", tenantId).param("a", cents)
                .param("at", OffsetDateTime.ofInstant(availableAt, ZoneOffset.UTC)).update();
    }

    protected void credit(UUID tenantId, long cents) { credit(tenantId, cents, Instant.now().minusSeconds(60)); }

    protected long ledgerSum(UUID tenantId) {
        return jdbc().sql("SELECT coalesce(sum(amount_cents), 0) FROM ledger_entry WHERE tenant_id = :t").param("t", tenantId).query(Long.class).single();
    }

    protected long ledgerCount(UUID withdrawalId, String kind) {
        return jdbc().sql("SELECT count(*) FROM ledger_entry WHERE withdrawal_id = :w AND kind = :k").param("w", withdrawalId).param("k", kind)
                .query(Long.class).single();
    }

    protected void setCommission(int pct) { settings.update(rootId, Map.of(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, String.valueOf(pct))); }

    protected void setMin(long cents) { settings.update(rootId, Map.of(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, String.valueOf(cents))); }

    /** Comisión vigente, la que la vista previa le mostró a la institución (F3: la solicitud la confirma). */
    protected BigDecimal currentPct() { return BigDecimal.valueOf(withdrawalSettings.current().commissionPct()); }

    /** POST /api/tenant/withdrawals como el administrador de {@link #t}, confirmando la comisión vigente. */
    protected MvcTestResult requestWithdrawal(long cents, String method, String destinationJson) {
        return requestWithdrawal(cents, currentPct(), method, destinationJson);
    }

    protected MvcTestResult requestWithdrawal(long cents, BigDecimal expectedPct, String method, String destinationJson) {
        return api.post(admin, "/api/tenant/withdrawals", "{\"amountCents\":%d,\"expectedCommissionPct\":%s,\"method\":\"%s\",\"destination\":%s}"
                .formatted(cents, expectedPct == null ? "null" : expectedPct.toPlainString(), method, destinationJson));
    }
}
