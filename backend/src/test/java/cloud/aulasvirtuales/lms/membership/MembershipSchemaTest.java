package cloud.aulasvirtuales.lms.membership;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** V30: tablas globales sin RLS, restricciones de dinero, método MEMBERSHIP único por curso, capability y Comunidad activo. */
class MembershipSchemaTest extends BillingTestSupport {

    private UUID memberRow(UUID user, String status) {
        UUID id = UUID.randomUUID();
        superuser("INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source) VALUES ('%s', '%s', '%s', 1500, '%s', 'PAYPAL')"
                .formatted(id, t.tenantId(), user, status));
        return id;
    }

    @Test
    void theThreeTablesAreGlobalWithoutRls() {
        assertThat(superuserCount("""
                SELECT count(*) FROM pg_class WHERE relname IN ('membership_offer','member_subscription','ledger_entry') AND NOT relrowsecurity""")).isEqualTo(3);
    }

    @Test
    void onlyOneOpenSubscriptionPerUserAndInstitution() {
        memberRow(t.adminUserId(), "CANCELLED");
        memberRow(t.adminUserId(), "PENDING");
        assertThatThrownBy(() -> memberRow(t.adminUserId(), "ACTIVE")).hasStackTraceContaining("member_sub_one_renewing");
        assertThatThrownBy(() -> superuser("INSERT INTO membership_offer (tenant_id, price_cents) VALUES ('" + t.tenantId() + "', 100001)"))
                .hasStackTraceContaining("price_cents");
    }

    @Test
    void billingPaymentAcceptsMembershipPaymentsOnly() {
        UUID sub = memberRow(t.adminUserId(), "ACTIVE");
        superuser("INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', 1500, 'SALE-S-%s', 'COMPLETED', now())"
                .formatted(UUID.randomUUID(), t.tenantId(), sub, UUID.randomUUID()));
        assertThatThrownBy(() -> superuser("INSERT INTO billing_payment (id, tenant_id, kind, amount_cents, status, paid_at) VALUES ('%s', '%s', 'OTHER', 1, 'COMPLETED', now())"
                .formatted(UUID.randomUUID(), t.tenantId()))).hasStackTraceContaining("billing_payment_kind_check");
    }

    @Test
    void theLedgerIsAppendOnlyAndHasOneEntryPerPaymentAndKind() {
        UUID sub = memberRow(t.adminUserId(), "ACTIVE");
        UUID pay = UUID.randomUUID();
        superuser("INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', 1500, 'SALE-L-%s', 'COMPLETED', now())"
                .formatted(pay, t.tenantId(), sub, pay));
        String sale = "INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, payment_id) VALUES ('%s', '" + t.tenantId() + "', 'SALE', 1500, now(), '" + pay + "')";
        superuser(sale.formatted(UUID.randomUUID()));
        assertThatThrownBy(() -> superuser(sale.formatted(UUID.randomUUID()))).hasStackTraceContaining("ledger_entry_sale_once");
        String adjustment = "INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, note) VALUES ('%s', '" + t.tenantId() + "', 'ADJUSTMENT', -10, now(), 'corrección')";
        superuser(adjustment.formatted(UUID.randomUUID()), adjustment.formatted(UUID.randomUUID()));   // sin pago: varios ajustes
        assertThatThrownBy(() -> superuser("UPDATE ledger_entry SET amount_cents = 0 WHERE tenant_id = '" + t.tenantId() + "'")).hasStackTraceContaining("solo añadir");
        assertThat(superuserCount("SELECT count(*) FROM ledger_entry WHERE tenant_id = '" + t.tenantId() + "'")).isEqualTo(3);
    }

    private UUID insertMembershipPayment(int cents) {
        UUID sub = memberRow(t.adminUserId(), "ACTIVE");
        UUID pay = UUID.randomUUID();
        superuser("INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', %d, 'SALE-N-%s', 'COMPLETED', now())"
                .formatted(pay, t.tenantId(), sub, cents, pay));
        return pay;
    }

    private void insertEntry(UUID payment, String kind, long cents, String externalRef) {
        superuser("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, payment_id, external_ref) VALUES ('%s', '%s', '%s', %d, now(), '%s', %s)"
                .formatted(UUID.randomUUID(), t.tenantId(), kind, cents, payment, externalRef == null ? "NULL" : "'" + externalRef + "'"));
    }

    /** V43: tipos PROCESSOR_FEE/SALE_COMMISSION/COMMISSION_REFUND, varios reembolsos por pago e idempotencia por referencia externa. */
    @Test
    void ledgerAcceptsTheNewKindsAndSeveralRefundsPerPayment() {
        UUID p = insertMembershipPayment(1000);
        insertEntry(p, "SALE", 1000, null);
        insertEntry(p, "PROCESSOR_FEE", -84, null);
        insertEntry(p, "SALE_COMMISSION", -100, null);
        insertEntry(p, "REFUND", -400, "R-1");
        insertEntry(p, "REFUND", -600, "R-2");
        insertEntry(p, "COMMISSION_REFUND", 40, "R-1");
        assertThatThrownBy(() -> insertEntry(p, "SALE", 1000, null)).hasStackTraceContaining("ledger_entry_sale_once");
        assertThatThrownBy(() -> insertEntry(p, "PROCESSOR_FEE", -1, null)).hasStackTraceContaining("ledger_entry_sale_once");
        assertThatThrownBy(() -> insertEntry(p, "REFUND", -1, "R-1")).hasStackTraceContaining("ledger_entry_external_ref");
    }

    /** V45: datos de la baja en ambas tablas, sucesora en la membresía, cobro tardío, reembolso pedido por la institución y el índice único pasa a las que siguen renovando. */
    @Test
    void v44AddsTheCancellationColumnsAndRelaxesTheOpenIndex() {
        for (String table : new String[] {"member_subscription", "tenant_subscription"}) {
            assertThat(superuserCount("""
                    SELECT count(*) FROM information_schema.columns WHERE table_name = '%s' AND column_name IN
                    ('cancel_requested_at','cancel_origin','cancel_reason_code','cancel_reason_text','cancel_actor','cancel_note','cancel_confirmed_at')"""
                    .formatted(table))).isEqualTo(7);
        }
        assertThat(superuserCount("SELECT count(*) FROM information_schema.columns WHERE table_name = 'member_subscription' AND column_name = 'succeeds_id'")).isEqualTo(1);
        assertThat(superuserCount("""
                SELECT count(*) FROM information_schema.columns WHERE table_name = 'billing_payment' AND column_name = 'late_charge'
                   AND data_type = 'boolean' AND is_nullable = 'NO' AND column_default = 'false'""")).isEqualTo(1);
        assertThat(superuserCount("""
                SELECT count(*) FROM information_schema.columns WHERE table_name = 'billing_payment' AND column_name = 'admin_refund_requested_at'
                   AND data_type = 'timestamp with time zone' AND is_nullable = 'YES' AND column_default IS NULL""")).isEqualTo(1);
        assertThat(superuserCount("SELECT count(*) FROM pg_indexes WHERE indexname = 'member_sub_one_open'")).isZero();
        assertThat(superuserCount("""
                SELECT count(*) FROM pg_indexes WHERE indexname = 'member_sub_one_renewing' AND indexdef LIKE 'CREATE UNIQUE INDEX%'
                   AND indexdef LIKE '%(tenant_id, user_id)%' AND indexdef LIKE '%PENDING%' AND indexdef LIKE '%NOT cancel_at_period_end%'""")).isEqualTo(1);
        assertThatThrownBy(() -> superuser("UPDATE member_subscription SET cancel_origin = 'OTRO' WHERE false", "INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source, cancel_origin) VALUES ('%s', '%s', '%s', 1, 'CANCELLED', 'FREE', 'OTRO')"
                .formatted(UUID.randomUUID(), t.tenantId(), t.adminUserId()))).hasStackTraceContaining("cancel_origin");
    }

    @Test
    void enrolMethodAcceptsOneMembershipMethodPerCourse() {
        String course = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"V30-1\",\"fullName\":\"Curso V30\"}"), "$.id");
        String insert = "INSERT INTO enrol_method (id, tenant_id, course_id, type, role_code) VALUES ('%s', '" + t.tenantId() + "', '" + course + "', 'MEMBERSHIP', 'student')";
        superuser(insert.formatted(UUID.randomUUID()));
        assertThatThrownBy(() -> superuser(insert.formatted(UUID.randomUUID()))).hasStackTraceContaining("enrol_method_one_membership");
    }

    @Test
    void communityPlanStaysHiddenSinceV2AndAdminsCanManageTheMembership() {
        // v2 (V42): COMMUNITY sigue existiendo para quien lo tiene, pero ya no se ofrece (vender está en todos los planes).
        assertThat(superuserCount("SELECT count(*) FROM billing_plan WHERE code = 'COMMUNITY'")).isEqualTo(1);   // sigue existiendo (otras pruebas lo activan a propósito)
        assertThat(superuserCount("""
                SELECT count(*) FROM role_capability rc JOIN role r ON r.id = rc.role_id
                 WHERE r.tenant_id = '%s' AND r.code = 'admin' AND rc.capability_code = 'membership:manage'""".formatted(t.tenantId()))).isEqualTo(1);
    }

    @Test
    void holdDaysSettingIsValidated() {
        settings.validate(SettingKeys.BILLING_HOLD_DAYS, "180");
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_HOLD_DAYS, "181")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_HOLD_DAYS, "-1")).isInstanceOf(DomainException.class);
    }
}
