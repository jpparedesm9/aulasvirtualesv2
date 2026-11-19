package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.internal.PaymentStore;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.withdrawal.internal.Destinations;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalMethod;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalService;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalTestSupport;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformPaymentsControllerTest extends WithdrawalTestSupport {

    @Autowired PaymentStore payments;
    @Autowired WithdrawalService service;

    private Withdrawal request(long cents) {
        return service.request(t.tenantId(), t.adminUserId(), cents, currentPct(), WithdrawalMethod.PAYPAL, new Destinations.Input("pagos@instituto.test", null, null, null, null, null, null));
    }

    private Withdrawal paidWithdrawal(long cents) {
        Withdrawal w = request(cents);
        service.approve(w.id(), rootId);
        return service.markPaid(w.id(), rootId, "PP-T8-" + w.id()).withdrawal();
    }

    @Test
    void unifiedHistoryHasEveryKindOfMovementWithTotalsAndFilters() {
        UUID plan = UUID.randomUUID();
        payments.insertIfAbsent(new PaymentStore.Payment(plan, t.tenantId(), null, "PLATFORM_PLAN", 5_000, "SALE-C8-" + plan, "COMPLETED",
                Instant.now().minusSeconds(3_600), null));
        payments.markRefunded(plan);
        UUID member = UUID.randomUUID();
        payments.insertIfAbsent(new PaymentStore.Payment(member, t.tenantId(), null, "MEMBERSHIP", 3_000, "SALE-C8-" + member, "COMPLETED",
                Instant.now().minusSeconds(1_800), null));
        jdbc().sql("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, payment_id, note) VALUES (:id, :t, 'REFUND', -1000, now(), :p, 'reembolso parcial')")
                .param("id", UUID.randomUUID()).param("t", t.tenantId()).param("p", member).update();
        credit(t.tenantId(), 13_000);   // F3: el REFUND de -1 000 ya cuenta como disponible
        paidWithdrawal(10_000);
        request(2_000);   // abierta: no es un movimiento todavía

        MvcTestResult r = platformGet("/api/platform/payments?tenantId=" + t.tenantId());
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<List<String>>json(r, "$.rows[*].type")).containsExactlyInAnyOrder("PLATFORM_PLAN", "REFUND", "MEMBERSHIP", "REFUND", "WITHDRAWAL");
        assertThat(TenantApi.<Integer>json(r, "$.totals.platformPlanCents")).isEqualTo(5_000);
        assertThat(TenantApi.<Integer>json(r, "$.totals.membershipCents")).isEqualTo(3_000);
        assertThat(TenantApi.<Integer>json(r, "$.totals.refundCents")).isEqualTo(-6_000);
        assertThat(TenantApi.<Integer>json(r, "$.totals.withdrawalCents")).isEqualTo(-10_000);
        assertThat(TenantApi.<Integer>json(r, "$.totals.commissionCents")).isZero();
        assertThat(TenantApi.<Integer>json(r, "$.totals.cashFlowCents")).isEqualTo(-8_000);
        assertThat(TenantApi.body(r)).contains("\"tenantSlug\":\"" + t.slug() + "\"");

        MvcTestResult onlyW = platformGet("/api/platform/payments?type=WITHDRAWAL&tenantId=" + t.tenantId());
        assertThat(TenantApi.<List<String>>json(onlyW, "$.rows[*].type")).containsExactly("WITHDRAWAL");
        assertThat(TenantApi.<Integer>json(onlyW, "$.rows[0].commissionCents")).isZero();
        assertThat(TenantApi.<Integer>json(onlyW, "$.totals.cashFlowCents")).isEqualTo(-10_000);
        assertThat(TenantApi.<List<Object>>json(platformGet("/api/platform/payments?tenantId=" + t.tenantId() + "&from=2099-01-01T00:00:00Z"), "$.rows")).isEmpty();
        assertThat(platformGet("/api/platform/payments?type=NOPE").getResponse().getStatus()).isEqualTo(422);
    }

    /**
     * Un cobro tardío de membresía no entra en el libro mayor: reembolsado, su fila REFUND sale de {@code refunded_at} y neta a cero en los
     * totales del portal. Tampoco aparece en la lista de pagos de la institución ni en su recuento (su saldo nunca lo vio).
     */
    @Test
    void aRefundedLateMembershipChargeNetsToZeroAndIsNotAnInstitutionPayment() {
        UUID late = UUID.randomUUID();
        payments.insertIfAbsent(new PaymentStore.Payment(late, t.tenantId(), null, "MEMBERSHIP", 3_000, "SALE-LATE-" + late, "COMPLETED",
                Instant.now().minusSeconds(1_800), null, true));
        payments.markRefunded(late);

        MvcTestResult r = platformGet("/api/platform/payments?tenantId=" + t.tenantId());
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<List<String>>json(r, "$.rows[*].type")).containsExactlyInAnyOrder("MEMBERSHIP", "REFUND");
        assertThat(TenantApi.<Integer>json(r, "$.totals.membershipCents")).isEqualTo(3_000);
        assertThat(TenantApi.<Integer>json(r, "$.totals.refundCents")).isEqualTo(-3_000);
        assertThat(TenantApi.<Integer>json(r, "$.totals.cashFlowCents")).isZero();

        assertThat(payments.membershipPage(t.tenantId(), 0, 50)).isEmpty();
        assertThat(payments.membershipCount(t.tenantId())).isZero();
    }

    /** Los paquetes de créditos tienen su propia categoría, su filtro y, al reembolsarse a mano, su fila REFUND como los planes. */
    @Test
    void packPaymentsHaveTheirOwnBucketAndTheirRefundRow() {
        UUID pack = UUID.randomUUID();
        payments.insertIfAbsent(new PaymentStore.Payment(pack, t.tenantId(), null, "ADDON_PACK", 2_000, "SALE-C8-" + pack, "COMPLETED",
                Instant.now().minusSeconds(600), null));
        payments.markRefunded(pack);
        UUID kept = UUID.randomUUID();
        payments.insertIfAbsent(new PaymentStore.Payment(kept, t.tenantId(), null, "ADDON_PACK", 700, "SALE-C8-" + kept, "COMPLETED",
                Instant.now().minusSeconds(300), null));

        MvcTestResult all = platformGet("/api/platform/payments?tenantId=" + t.tenantId());
        assertThat(all.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<List<String>>json(all, "$.rows[*].type")).containsExactlyInAnyOrder("ADDON_PACK", "ADDON_PACK", "REFUND");
        assertThat(TenantApi.<Integer>json(all, "$.totals.addonPackCents")).isEqualTo(2_700);
        assertThat(TenantApi.<Integer>json(all, "$.totals.platformPlanCents")).isZero();
        assertThat(TenantApi.<Integer>json(all, "$.totals.refundCents")).isEqualTo(-2_000);
        assertThat(TenantApi.<Integer>json(all, "$.totals.cashFlowCents")).isEqualTo(700);

        MvcTestResult onlyPacks = platformGet("/api/platform/payments?type=ADDON_PACK&tenantId=" + t.tenantId());
        assertThat(onlyPacks.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<List<String>>json(onlyPacks, "$.rows[*].type")).containsExactly("ADDON_PACK", "ADDON_PACK");
    }

    /** La comisión de la plataforma sale de las ventas: comisiones cobradas menos las devueltas en reembolsos, en positivo. */
    @Test
    void platformCommissionComesFromSales() {
        UUID member = UUID.randomUUID();
        payments.insertIfAbsent(new PaymentStore.Payment(member, t.tenantId(), null, "MEMBERSHIP", 1_000, "SALE-C8-" + member, "COMPLETED",
                Instant.now().minusSeconds(1_800), null));
        jdbc().sql("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, payment_id) VALUES (:id, :t, 'SALE_COMMISSION', -100, now(), :p)")
                .param("id", UUID.randomUUID()).param("t", t.tenantId()).param("p", member).update();
        jdbc().sql("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, payment_id, external_ref) VALUES (:id, :t, 'COMMISSION_REFUND', 40, now(), :p, 'R-1')")
                .param("id", UUID.randomUUID()).param("t", t.tenantId()).param("p", member).update();

        MvcTestResult r = platformGet("/api/platform/payments?tenantId=" + t.tenantId());
        assertThat(TenantApi.<Integer>json(r, "$.totals.commissionCents")).isEqualTo(60);
        // retiro antiguo pagado con comisión: se suma una sola vez, sin tocar la comisión de ventas
        jdbc().sql("""
                INSERT INTO withdrawal (id, tenant_id, requested_by, status, gross_cents, commission_pct, commission_cents, net_cents, method,
                                        destination_enc, destination_hint, paid_reference, paid_at, decided_by, decided_at, paid_by)
                VALUES (:id, :t, :by, 'PAID', 5000, 10, 500, 4500, 'PAYPAL', :enc, 'pa***@x.test', 'PP-LEG', now(), :root, now(), :root)""")
                .param("id", UUID.randomUUID()).param("t", t.tenantId()).param("by", t.adminUserId()).param("enc", new byte[] {1}).param("root", rootId).update();
        assertThat(TenantApi.<Integer>json(platformGet("/api/platform/payments?tenantId=" + t.tenantId()), "$.totals.commissionCents")).isEqualTo(560);
        assertThat(TenantApi.<Integer>json(platformGet("/api/platform/payments?type=MEMBERSHIP&tenantId=" + t.tenantId()), "$.totals.commissionCents")).isEqualTo(60);
        assertThat(TenantApi.<Integer>json(platformGet("/api/platform/payments?type=WITHDRAWAL&tenantId=" + t.tenantId()), "$.totals.commissionCents")).isEqualTo(500);
        assertThat(TenantApi.<Integer>json(platformGet("/api/platform/payments?type=PLATFORM_PLAN&tenantId=" + t.tenantId()), "$.totals.commissionCents")).isZero();
        assertThat(TenantApi.<Integer>json(platformGet("/api/platform/payments?from=2099-01-01T00:00:00Z&tenantId=" + t.tenantId()), "$.totals.commissionCents")).isZero();
    }

    /**
     * PagoPlux (spec 2026-11-18 §8): cada fila lleva su proveedor y la referencia es la venta de PayPal o, sin ella, la transacción del
     * proveedor ({@code external_ref}); el reembolso del libro mayor hereda ambas de su pago y los retiros no tienen proveedor. El filtro
     * {@code provider} acota filas y totales; uno desconocido es 422.
     */
    @Test
    void paymentsListShowsProviderAndExternalReference() {
        UUID paypal = UUID.randomUUID();
        payments.insertIfAbsent(new PaymentStore.Payment(paypal, t.tenantId(), null, "PLATFORM_PLAN", 5_000, "SALE-PV-" + paypal, "COMPLETED",
                Instant.now().minusSeconds(3_600), null));
        UUID pagoplux = UUID.randomUUID();
        String tx = "TX-PV-" + pagoplux;
        payments.insertExternalIfAbsent(new PaymentStore.Payment(pagoplux, t.tenantId(), null, "MEMBERSHIP", 3_000, null, "COMPLETED",
                Instant.now().minusSeconds(1_800), null), PaymentStore.PROVIDER_PAGOPLUX, tx);
        jdbc().sql("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, payment_id, external_ref) VALUES (:id, :t, 'REFUND', -1000, now(), :p, :r)")
                .param("id", UUID.randomUUID()).param("t", t.tenantId()).param("p", pagoplux).param("r", "manual:PV-" + pagoplux).update();
        credit(t.tenantId(), 12_000);
        paidWithdrawal(10_000);

        MvcTestResult r = platformGet("/api/platform/payments?tenantId=" + t.tenantId());

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<List<String>>json(r, "$.rows[?(@.type=='PLATFORM_PLAN')].provider")).containsExactly("PAYPAL");
        assertThat(TenantApi.<List<String>>json(r, "$.rows[?(@.type=='PLATFORM_PLAN')].reference")).containsExactly("SALE-PV-" + paypal);
        assertThat(TenantApi.<List<String>>json(r, "$.rows[?(@.type=='MEMBERSHIP')].provider")).containsExactly("PAGOPLUX");
        assertThat(TenantApi.<List<String>>json(r, "$.rows[?(@.type=='MEMBERSHIP')].reference")).containsExactly(tx);
        assertThat(TenantApi.<List<String>>json(r, "$.rows[?(@.type=='REFUND')].provider")).containsExactly("PAGOPLUX");
        assertThat(TenantApi.<List<String>>json(r, "$.rows[?(@.type=='REFUND')].reference")).containsExactly(tx);
        assertThat(TenantApi.<List<Object>>json(r, "$.rows[?(@.type=='WITHDRAWAL')].provider")).containsExactly((Object) null);

        MvcTestResult onlyPagoPlux = platformGet("/api/platform/payments?provider=PAGOPLUX&tenantId=" + t.tenantId());
        assertThat(onlyPagoPlux.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<List<String>>json(onlyPagoPlux, "$.rows[*].type")).containsExactlyInAnyOrder("MEMBERSHIP", "REFUND");
        assertThat(TenantApi.<Integer>json(onlyPagoPlux, "$.totals.membershipCents")).isEqualTo(3_000);
        assertThat(TenantApi.<Integer>json(onlyPagoPlux, "$.totals.platformPlanCents")).isZero();
        assertThat(TenantApi.<Integer>json(onlyPagoPlux, "$.totals.withdrawalCents")).isZero();
        assertThat(TenantApi.<Integer>json(onlyPagoPlux, "$.totals.cashFlowCents")).isEqualTo(2_000);
        assertThat(TenantApi.<List<String>>json(platformGet("/api/platform/payments?provider=PAYPAL&tenantId=" + t.tenantId()), "$.rows[*].type"))
                .containsExactly("PLATFORM_PLAN");
        assertThat(platformGet("/api/platform/payments?provider=NOPE").getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void ledgerOfATenantListsItsEntriesWithTheBalance() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        MvcTestResult r = platformGet("/api/platform/ledger/" + t.tenantId());
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.slug")).isEqualTo(t.slug());
        assertThat(TenantApi.<Integer>json(r, "$.availableCents")).isZero();
        assertThat(TenantApi.<List<String>>json(r, "$.entries[*].kind")).containsExactlyInAnyOrder("ADJUSTMENT", "WITHDRAWAL");
        assertThat(TenantApi.body(r)).contains(w.id().toString());
        assertThat(platformGet("/api/platform/ledger/" + UUID.randomUUID()).getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void pagingIsBoundedAndNothingExposesTheDestination() {
        credit(t.tenantId(), 10_000);
        MvcTestResult w = requestWithdrawal(10_000, "BANK", BANK_DEST);
        assertThat(w.getResponse().getStatus()).isEqualTo(201);
        String base = "/api/platform/payments?tenantId=" + t.tenantId();
        assertThat(platformGet(base + "&page=-5&size=0").getResponse().getStatus()).isEqualTo(200);
        assertThat(platformGet(base + "&page=2147483647&size=100000").getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<List<Object>>json(platformGet("/api/platform/payments?size=100000"), "$.rows").size()).isLessThanOrEqualTo(100);
        assertThat(platformGet("/api/platform/ledger/" + t.tenantId() + "?page=2147483647&size=100000").getResponse().getStatus()).isEqualTo(200);
        String all = TenantApi.body(platformGet(base)) + TenantApi.body(platformGet("/api/platform/ledger/" + t.tenantId()));
        assertThat(all).doesNotContain(ACCOUNT).doesNotContain(DOCUMENT).doesNotContain("destination");
    }

    @Test
    void onlyThePlatformAdminCanReadThem() {
        int status = mvc.get().uri("/api/platform/payments").header("Host", PLATFORM_HOST).header("Authorization", "Bearer " + admin)
                .exchange().getResponse().getStatus();
        assertThat(status).isIn(401, 403);
        assertThat(api.get(admin, "/api/platform/payments").getResponse().getStatus()).isIn(401, 403);
        assertThat(api.get(admin, "/api/platform/ledger/" + t.tenantId()).getResponse().getStatus()).isIn(401, 403);
    }

    /** Bajas pedidas sin confirmar de las dos tablas y cobros tardíos sin reembolsar; las confirmadas no salen; la más antigua primero. */
    @Test
    void pendingCancellationsListTheThreeKindsOldestFirstAndSkipConfirmed() {
        UUID plan = plans.byCode("BASIC").orElseThrow().id();
        UUID planSub = UUID.randomUUID();
        jdbc().sql("""
                INSERT INTO tenant_subscription (id, tenant_id, plan_id, period, source, status, paypal_subscription_id, effective_from,
                                                 cancel_requested_at, cancel_origin)
                VALUES (:id, :t, :p, 'MONTHLY', 'PAYPAL', 'ACTIVE', :pp, now(), now() - interval '30 hours', 'SELF')""")
                .param("id", planSub).param("t", t.tenantId()).param("p", plan).param("pp", "I-PC-" + planSub).update();
        UUID memberSub = UUID.randomUUID();
        jdbc().sql("""
                INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source, paypal_subscription_id,
                                                 cancel_requested_at, cancel_origin)
                VALUES (:id, :t, :u, 1500, 'EXPIRED', 'PAYPAL', :pp, now() - interval '50 hours', 'ADMIN')""")
                .param("id", memberSub).param("t", t.tenantId()).param("u", UUID.randomUUID()).param("pp", "I-PCM-" + memberSub).update();
        UUID confirmed = UUID.randomUUID();
        jdbc().sql("""
                INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source, paypal_subscription_id,
                                                 cancel_requested_at, cancel_origin, cancel_confirmed_at)
                VALUES (:id, :t, :u, 1500, 'ACTIVE', 'PAYPAL', :pp, now() - interval '60 hours', 'SELF', now())""")
                .param("id", confirmed).param("t", t.tenantId()).param("u", UUID.randomUUID()).param("pp", "I-PCC-" + confirmed).update();
        UUID late = UUID.randomUUID();
        payments.insertIfAbsent(new PaymentStore.Payment(late, t.tenantId(), null, "MEMBERSHIP", 1_500, "SALE-T11-" + late, "COMPLETED",
                Instant.now().minusSeconds(3_600), null, true));
        jdbc().sql("UPDATE billing_payment SET member_subscription_id = :m WHERE id = :id").param("m", memberSub).param("id", late).update();
        UUID refundedLate = UUID.randomUUID();
        payments.insertIfAbsent(new PaymentStore.Payment(refundedLate, t.tenantId(), null, "MEMBERSHIP", 1_500, "SALE-T11-" + refundedLate, "COMPLETED",
                Instant.now().minusSeconds(7_200), Instant.now(), true));
        jdbc().sql("UPDATE billing_payment SET status = 'REFUNDED' WHERE id = :id").param("id", refundedLate).update();

        MvcTestResult r = platformGet("/api/platform/billing/pending-cancellations");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String mine = "$[?(@.tenantId=='" + t.tenantId() + "')]";
        assertThat(TenantApi.<List<String>>json(r, mine + ".kind")).containsExactly("MEMBERSHIP", "PLAN", "LATE_CHARGE");
        assertThat(TenantApi.<List<String>>json(r, mine + ".subscriptionId")).containsExactly(memberSub.toString(), planSub.toString(), memberSub.toString());
        assertThat(TenantApi.<List<String>>json(r, mine + ".origin")).containsExactly("ADMIN", "SELF", null);
        assertThat(TenantApi.<List<String>>json(r, mine + ".tenantName")).allMatch(n -> n != null && !n.isBlank());
        assertThat(TenantApi.<List<Integer>>json(r, mine + ".ageHours")).containsExactly(50, 30, 1);
        assertThat(TenantApi.body(r)).doesNotContain(confirmed.toString());
        List<String> all = TenantApi.json(r, "$[*].requestedAt");
        assertThat(all).isSorted();
    }

    @Test
    void pendingCancellationsRequirePlatformAdmin() {
        assertThat(api.get(admin, "/api/platform/billing/pending-cancellations").getResponse().getStatus()).isIn(401, 403);
        assertThat(mvc.get().uri("/api/platform/billing/pending-cancellations").header("Host", PLATFORM_HOST).header("Authorization", "Bearer " + admin)
                .exchange().getResponse().getStatus()).isIn(401, 403);
    }
}
