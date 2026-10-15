package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** V31: invariantes de dinero y de estado en el esquema. El borrado de la institución en {@code cleanUpBilling} prueba además la cascada (R8). */
class WithdrawalSchemaTest extends BillingTestSupport {

    private JdbcClient jdbc() { return JdbcClient.create(dataSource); }

    /** Fila coherente con el servicio: APPROVED/PAID/REJECTED con quién decidió; PAID además con quién pagó. */
    private UUID insert(String status, long gross, long commission, long net, String reference, String reason) {
        boolean decided = status.equals("APPROVED") || status.equals("PAID") || status.equals("REJECTED");
        return insert(status, gross, commission, net, reference, reason, decided ? rootId : null, status.equals("PAID") ? rootId : null);
    }

    private UUID insert(String status, long gross, long commission, long net, String reference, String reason, UUID decidedBy, UUID paidBy) {
        UUID id = UUID.randomUUID();
        jdbc().sql("""
                INSERT INTO withdrawal (id, tenant_id, requested_by, status, gross_cents, commission_pct, commission_cents, net_cents, method,
                                        destination_enc, destination_hint, paid_reference, paid_at, reject_reason, decided_by, decided_at, paid_by)
                VALUES (:id, :t, :by, :s, :g, 10, :c, :n, 'PAYPAL', :enc, 'pa***@x.test', :ref,
                        CASE WHEN :ref::text IS NULL THEN NULL ELSE now() END, :why,
                        :dec, CASE WHEN :dec::uuid IS NULL THEN NULL ELSE now() END, :paid)""")
                .param("id", id).param("t", t.tenantId()).param("by", t.adminUserId()).param("s", status).param("g", gross)
                .param("c", commission).param("n", net).param("enc", new byte[] {1, 2, 3}).param("ref", reference).param("why", reason)
                .param("dec", decidedBy).param("paid", paidBy).update();
        return id;
    }

    private void ledger(UUID withdrawalId, String kind, long amount) {
        jdbc().sql("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, withdrawal_id) VALUES (:id, :t, :k, :a, now(), :w)")
                .param("id", UUID.randomUUID()).param("t", t.tenantId()).param("k", kind).param("a", amount).param("w", withdrawalId).update();
    }

    @Test
    void moneyAndStateInvariantsAreEnforcedByTheSchema() {
        insert("REQUESTED", 10_000, 1_000, 9_000, null, null);
        assertThatThrownBy(() -> insert("APPROVED", 5_000, 500, 4_500, null, null)).isInstanceOf(DataIntegrityViolationException.class);   // una abierta
        assertThatThrownBy(() -> insert("CANCELLED", 5_000, 500, 4_000, null, null)).isInstanceOf(DataIntegrityViolationException.class);  // bruto ≠ comisión + neto
        assertThatThrownBy(() -> insert("PAID", 5_000, 500, 4_500, null, null)).isInstanceOf(DataIntegrityViolationException.class);       // PAID sin referencia
        assertThatThrownBy(() -> insert("REJECTED", 5_000, 500, 4_500, null, null)).isInstanceOf(DataIntegrityViolationException.class);   // REJECTED sin motivo
        insert("CANCELLED", 5_000, 500, 4_500, null, null);                                                                                 // cerrada: no es «abierta»
        insert("PAID", 5_000, 500, 4_500, "PP-SCHEMA-1", null);
        assertThatThrownBy(() -> insert("PAID", 5_000, 500, 4_500, "PP-SCHEMA-1", null)).isInstanceOf(DataIntegrityViolationException.class); // referencia única
    }

    /** F5: las decididas llevan quién y cuándo (aprobar y rechazar lo escriben; pagar conserva el de la aprobación) y la pagada, quién pagó. */
    @Test
    void decidedRowsCarryTheirDeciderAndPaidRowsTheirPayer() {
        assertThatThrownBy(() -> insert("APPROVED", 5_000, 500, 4_500, null, null, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insert("REJECTED", 5_000, 500, 4_500, null, "Motivo", null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insert("PAID", 5_000, 500, 4_500, "PP-SCHEMA-" + UUID.randomUUID(), null, null, rootId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insert("PAID", 5_000, 500, 4_500, "PP-SCHEMA-" + UUID.randomUUID(), null, rootId, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        insert("REQUESTED", 5_000, 500, 4_500, null, null, null, null);   // ni solicitada ni cancelada llevan decisor
        insert("CANCELLED", 5_000, 500, 4_500, null, null, null, null);
        insert("REJECTED", 5_000, 500, 4_500, null, "Motivo", rootId, null);
        insert("PAID", 5_000, 500, 4_500, "PP-SCHEMA-" + UUID.randomUUID(), null, rootId, rootId);
    }

    @Test
    void ledgerEntriesOfAWithdrawalAreUniquePerKindAndMustPointToAWithdrawal() {
        UUID w = insert("REQUESTED", 10_000, 1_000, 9_000, null, null);
        ledger(w, "WITHDRAWAL", -9_000);
        ledger(w, "COMMISSION", -1_000);
        assertThatThrownBy(() -> ledger(w, "WITHDRAWAL", -9_000)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> ledger(UUID.randomUUID(), "ADJUSTMENT", 10_000)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void onlyTheAdminRoleHasWithdrawalManage() {
        String sql = """
                SELECT count(*) FROM role_capability rc JOIN role r ON r.id = rc.role_id
                 WHERE r.tenant_id = '%s' AND rc.capability_code = 'withdrawal:manage' AND r.code %s 'admin'""";
        assertThat(superuserCount(sql.formatted(t.tenantId(), "="))).isEqualTo(1);
        assertThat(superuserCount(sql.formatted(t.tenantId(), "<>"))).isZero();
    }

    @Test
    void withdrawalSettingsValidateTheirRangesAndTheOldKeyIsGone() {
        settings.validate(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, "10");
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, "51")).isInstanceOf(DomainException.class);
        settings.validate(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, "2000");
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, "99")).isInstanceOf(DomainException.class);
        settings.validate(SettingKeys.BILLING_CONTACT_EMAIL, "cobros@aulasvirtuales.cloud");
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_CONTACT_EMAIL, "Cobros <cobros@x.test>")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> settings.validate("billing.payout_fee_pct", "10")).isInstanceOf(DomainException.class);
    }

    @Test
    void portalBillingSettingsCarryTheWithdrawalFields() {
        try {
            MvcTestResult r = platformPut("/api/platform/billing/settings",
                    "{\"withdrawalCommissionPct\":12,\"withdrawalMinCents\":2500,\"contactEmail\":\"cobros@x.test\"}");
            assertThat(r.getResponse().getStatus()).isEqualTo(200);
            assertThat(TenantApi.body(r)).contains("\"withdrawalCommissionPct\":12").contains("\"withdrawalMinCents\":2500")
                    .contains("\"contactEmail\":\"cobros@x.test\"").contains("\"holdDays\":").doesNotContain("payoutFeePct");
            assertThat(platformPut("/api/platform/billing/settings", "{\"withdrawalMinCents\":50}").getResponse().getStatus()).isEqualTo(422);
        } finally {
            for (String k : new String[] {SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, SettingKeys.BILLING_CONTACT_EMAIL}) {
                settings.clear(rootId, k);
            }
        }
    }
}
