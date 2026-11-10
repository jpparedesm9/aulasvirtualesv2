package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.SaleCharges;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class MembershipIncomeTest extends MembershipTestSupport {

    /** Sin cargos: los ingresos se comparan con el bruto. */
    private static final SaleCharges NONE = new SaleCharges(0, false, 0, 0);

    @Autowired LedgerService ledger;

    @Test
    void theAdminSeesBalanceMonthsMembersAndPayments() {
        community();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", null);
        MemberSub s = activeMember("socio1");
        String saleId = "SALE-I-" + UUID.randomUUID();
        webhook("PAYMENT.SALE.COMPLETED", "{\"id\":\"%s\",\"billing_agreement_id\":\"%s\",\"amount\":{\"total\":\"15.00\"},\"create_time\":\"%s\"}"
                .formatted(saleId, s.paypalSubscriptionId(), Instant.now()));
        webhook("PAYMENT.SALE.REFUNDED", "{\"id\":\"REF-" + UUID.randomUUID() + "\",\"sale_id\":\"" + saleId + "\",\"amount\":{\"total\":\"5.00\"}}");

        MvcTestResult income = api.get(admin, "/api/tenant/membership/income");
        assertThat(income.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Integer>json(income, "$.availableCents")).isEqualTo(-450);   // −500 del reembolso + 50 de comisión devuelta
        assertThat(TenantApi.<Integer>json(income, "$.pendingCents")).isEqualTo(1239);   // neto: 1500 − tarifa estimada 111 − comisión 150
        assertThat(TenantApi.<Integer>json(income, "$.activeMembers")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(income, "$.mrrCents")).isEqualTo(1500);
        assertThat(TenantApi.<Integer>json(income, "$.holdDays")).isEqualTo(14);
        assertThat(TenantApi.<List<?>>json(income, "$.months")).hasSize(12);
        assertThat(TenantApi.<String>json(income, "$.months[11].month")).isEqualTo(YearMonth.now(ZoneOffset.UTC).toString());
        assertThat(TenantApi.<Integer>json(income, "$.months[11].grossCents")).isEqualTo(1500);
        assertThat(TenantApi.<Integer>json(income, "$.months[11].refundsCents")).isEqualTo(500);

        MvcTestResult members = api.get(admin, "/api/tenant/membership/members?page=0&size=20");
        assertThat(TenantApi.<Integer>json(members, "$.totalElements")).isEqualTo(1);
        assertThat(TenantApi.<String>json(members, "$.content[0].displayName")).isEqualTo("Socio socio1");
        assertThat(TenantApi.<String>json(members, "$.content[0].status")).isEqualTo("ACTIVE");
        assertThat(TenantApi.<Integer>json(api.get(admin, "/api/tenant/membership/members?status=EXPIRED"), "$.totalElements")).isZero();

        MvcTestResult payments = api.get(admin, "/api/tenant/membership/payments");
        assertThat(TenantApi.<Integer>json(payments, "$.totalElements")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(payments, "$.content[0].amountCents")).isEqualTo(1500);
        assertThat(TenantApi.<String>json(payments, "$.content[0].status")).isEqualTo("COMPLETED");   // reembolso parcial
        assertThat(TenantApi.<String>json(payments, "$.content[0].memberName")).isEqualTo("Socio socio1");
    }

    /** Venta de 1000 con tarifa 84 y comisión 100, reembolso de 400 (devuelve 40 de comisión): neto 1000 − 400 − 84 − 60 = 456. */
    @Test
    void monthShowsGrossFeesCommissionAndNet() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1000);
        UUID pay = UUID.randomUUID();
        superuser("INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at, fee_cents, commission_pct, commission_cents) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', 1000, 'SALE-NET-%s', 'COMPLETED', now(), 84, 10, 100)"
                .formatted(pay, t.tenantId(), sub, pay));
        ledger.recordSale(t.tenantId(), pay, 1000, new SaleCharges(84, false, 10, 100), Instant.now());
        ledger.recordReversal(t.tenantId(), pay, LedgerService.REFUND, 400, "R-" + pay, new MembershipPayments.PaymentCharges(1000, 100));

        MvcTestResult income = api.get(admin, "/api/tenant/membership/income");
        assertThat(TenantApi.<Integer>json(income, "$.months[11].grossCents")).isEqualTo(1000);
        assertThat(TenantApi.<Integer>json(income, "$.months[11].refundsCents")).isEqualTo(400);
        assertThat(TenantApi.<Integer>json(income, "$.months[11].feesCents")).isEqualTo(84);
        assertThat(TenantApi.<Integer>json(income, "$.months[11].commissionCents")).isEqualTo(60);
        assertThat(TenantApi.<Integer>json(income, "$.months[11].netCents")).isEqualTo(456);

        MvcTestResult payments = api.get(admin, "/api/tenant/membership/payments");
        assertThat(TenantApi.<Integer>json(payments, "$.content[0].feeCents")).isEqualTo(84);
        assertThat(TenantApi.<Integer>json(payments, "$.content[0].commissionCents")).isEqualTo(100);
        assertThat(TenantApi.<Integer>json(payments, "$.content[0].netCents")).isEqualTo(816);
    }

    /** Un cobro anterior a la venta neta (cargos nulos) sale con tarifa y comisión 0. */
    @Test
    void aPaymentWithoutStoredChargesShowsZeros() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        payment(sub, 1500);
        MvcTestResult payments = api.get(admin, "/api/tenant/membership/payments");
        assertThat(TenantApi.<Integer>json(payments, "$.content[0].feeCents")).isZero();
        assertThat(TenantApi.<Integer>json(payments, "$.content[0].commissionCents")).isZero();
        assertThat(TenantApi.<Integer>json(payments, "$.content[0].netCents")).isEqualTo(1500);
    }

    @Test
    void anInstitutionWithoutSalesSeesZerosAndOthersCannotLook() {
        MvcTestResult income = api.get(admin, "/api/tenant/membership/income");
        assertThat(TenantApi.<Integer>json(income, "$.availableCents")).isZero();
        assertThat(TenantApi.<Integer>json(income, "$.activeMembers")).isZero();
        api.createUser(admin, "alumno1");
        String student = api.login("alumno1", "ClaveUser123");
        assertThat(api.get(student, "/api/tenant/membership/income").getResponse().getStatus()).isEqualTo(403);
        assertThat(api.get(student, "/api/tenant/membership/members").getResponse().getStatus()).isEqualTo(403);
        assertThat(api.get(student, "/api/tenant/membership/payments").getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void aSaleIsAttributedToTheMonthOfThePaymentEvenIfRecordedLate() {
        YearMonth previous = YearMonth.now(ZoneOffset.UTC).minusMonths(1);
        Instant paidLastMonth = previous.atDay(15).atTime(12, 0).toInstant(ZoneOffset.UTC);
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        UUID pay = UUID.randomUUID();
        superuser("INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', 1500, 'SALE-LATE-%s', 'COMPLETED', '%s')"
                .formatted(pay, t.tenantId(), sub, pay, paidLastMonth));
        ledger.recordSale(t.tenantId(), pay, 1500, NONE, paidLastMonth);   // se registra ahora (created_at = ahora)
        ledger.recordReversal(t.tenantId(), pay, LedgerService.REFUND, 400, "R-" + pay, new MembershipPayments.PaymentCharges(1500, 0));
        ledger.recordAdjustment(t.tenantId(), 700, "ajuste manual");   // sin pago: usa created_at (este mes)

        List<LedgerStore.MonthTotal> months = ledger.lastMonths(t.tenantId(), 12);
        assertThat(months.get(10)).isEqualTo(new LedgerStore.MonthTotal(previous.toString(), 1500, 400, 0, 0, 1100));
        assertThat(months.get(11)).isEqualTo(new LedgerStore.MonthTotal(YearMonth.now(ZoneOffset.UTC).toString(), 0, 0, 0, 0, 0));
    }

    /**
     * Las tres tablas son globales y sin RLS: el filtro por institución de cada consulta es el único aislamiento. Los miembros, pagos y
     * asientos de otra institución nunca aparecen en los ingresos, miembros ni pagos del administrador de esta.
     */
    @Test
    void anotherInstitutionsMembersPaymentsAndLedgerNeverShowUp() {
        var other = provision("otra");
        UUID mine = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        UUID myPay = payment(mine, 1500);
        ledger.recordSale(t.tenantId(), myPay, 1500, NONE, Instant.now());

        UUID theirs = UUID.randomUUID();
        UUID theirsPastDue = UUID.randomUUID();
        UUID theirPay = UUID.randomUUID();
        UUID theirOldPay = UUID.randomUUID();
        Instant lastMonth = Instant.now().minus(java.time.Duration.ofDays(40));
        String sub = "INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source, current_period_start, current_period_end)"
                + " VALUES ('%s', '" + other.tenantId() + "', '%s', %d, '%s', 'PAYPAL', now() - interval '1 day', now() + interval '20 days')";
        String pay = "INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at)"
                + " VALUES ('%s', '" + other.tenantId() + "', '%s', 'MEMBERSHIP', %d, 'SALE-O-%s', 'COMPLETED', '%s')";
        superuser(sub.formatted(theirs, other.adminUserId(), 9900, "ACTIVE"), sub.formatted(theirsPastDue, UUID.randomUUID(), 4400, "PAST_DUE"),
                pay.formatted(theirPay, theirs, 9900, theirPay, Instant.now()), pay.formatted(theirOldPay, theirs, 4400, theirOldPay, lastMonth));
        ledger.recordSale(other.tenantId(), theirPay, 9900, NONE, Instant.now());
        ledger.recordSale(other.tenantId(), theirOldPay, 4400, NONE, lastMonth);
        ledger.recordReversal(other.tenantId(), theirPay, LedgerService.REFUND, 900, "R-" + theirPay, new MembershipPayments.PaymentCharges(9900, 0));
        ledger.recordAdjustment(other.tenantId(), 700, "ajuste de la otra");
        assertThat(ledger.balance(other.tenantId())).isNotEqualTo(new cloud.aulasvirtuales.lms.membership.LedgerBalance(0, 0));   // la otra sí tiene datos

        MvcTestResult income = api.get(admin, "/api/tenant/membership/income");
        assertThat(TenantApi.<Integer>json(income, "$.availableCents")).isZero();
        assertThat(TenantApi.<Integer>json(income, "$.pendingCents")).isEqualTo(1500);
        assertThat(TenantApi.<Integer>json(income, "$.activeMembers")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(income, "$.mrrCents")).isEqualTo(1500);
        assertThat(TenantApi.<Integer>json(income, "$.months[11].grossCents")).isEqualTo(1500);
        assertThat(TenantApi.<Integer>json(income, "$.months[11].refundsCents")).isZero();
        assertThat(TenantApi.<List<Integer>>json(income, "$.months[0:11].grossCents")).containsOnly(0);

        MvcTestResult members = api.get(admin, "/api/tenant/membership/members?page=0&size=100");
        assertThat(TenantApi.<Integer>json(members, "$.totalElements")).isEqualTo(1);
        assertThat(TenantApi.<List<String>>json(members, "$.content[*].subscriptionId")).containsExactly(mine.toString());
        assertThat(TenantApi.<Integer>json(api.get(admin, "/api/tenant/membership/members?status=PAST_DUE"), "$.totalElements")).isZero();
        assertThat(TenantApi.body(members)).doesNotContain(theirs.toString(), other.adminUserId().toString());

        MvcTestResult payments = api.get(admin, "/api/tenant/membership/payments?page=0&size=100");
        assertThat(TenantApi.<Integer>json(payments, "$.totalElements")).isEqualTo(1);
        assertThat(TenantApi.<List<String>>json(payments, "$.content[*].id")).containsExactly(myPay.toString());
        assertThat(TenantApi.body(payments)).doesNotContain(theirPay.toString(), theirOldPay.toString());
    }

    @Test
    void pagingAndMonthBoundsAreClampedAtTheController() {
        assertThat(TenantApi.<List<?>>json(api.get(admin, "/api/tenant/membership/income?months=0"), "$.months")).hasSize(1);
        assertThat(TenantApi.<List<?>>json(api.get(admin, "/api/tenant/membership/income?months=999"), "$.months")).hasSize(24);
        MvcTestResult members = api.get(admin, "/api/tenant/membership/members?page=-5&size=0");
        assertThat(members.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Integer>json(members, "$.page")).isZero();
        assertThat(TenantApi.<Integer>json(members, "$.size")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(api.get(admin, "/api/tenant/membership/payments?size=100000"), "$.size")).isEqualTo(100);
    }
}
