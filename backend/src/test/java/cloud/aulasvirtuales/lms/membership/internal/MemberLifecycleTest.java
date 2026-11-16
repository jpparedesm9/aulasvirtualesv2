package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.CancelReason;
import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingReconciler;
import cloud.aulasvirtuales.lms.billing.internal.ExemptionStore;
import cloud.aulasvirtuales.lms.billing.internal.PayPalEventStore;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/** El repaso recorre todas las instituciones: las aserciones filtran siempre por la institución o la suscripción de la prueba. */
class MemberLifecycleTest extends MembershipTestSupport {

    @Autowired BillingReconciler reconciler;
    @Autowired LedgerService ledger;
    @Autowired Memberships memberships;
    @Autowired PayPalEventStore eventStore;
    @Autowired ExemptionStore exemptions;
    @Autowired MembershipPayments membershipPayments;

    @BeforeEach
    void openPaidOffer() {
        community();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", null);
    }

    private int login(String login, String password) {
        return mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange().getResponse().getStatus();
    }

    private MemberSub reload(MemberSub s) { return memberSubs.byId(s.id()).orElseThrow(); }

    private String sale(MemberSub s, String saleId, String total) {
        return "{\"id\":\"%s\",\"billing_agreement_id\":\"%s\",\"amount\":{\"total\":\"%s\",\"currency\":\"USD\"},\"create_time\":\"%s\"}"
                .formatted(saleId, s.paypalSubscriptionId(), total, Instant.now());
    }

    /** Venta con la tarifa de PayPal en el evento ({@code transaction_fee.value}). */
    private String saleWithFee(MemberSub s, String saleId, String total, String fee) {
        return ("{\"id\":\"%s\",\"billing_agreement_id\":\"%s\",\"amount\":{\"total\":\"%s\",\"currency\":\"USD\"},"
                + "\"transaction_fee\":{\"value\":\"%s\",\"currency\":\"USD\"},\"create_time\":\"%s\"}")
                .formatted(saleId, s.paypalSubscriptionId(), total, fee, Instant.now());
    }

    /** Asientos de la membresía de un tipo e importe dados. */
    private long entries(MemberSub s, String kind, long amountCents) {
        return superuserCount("SELECT count(*) FROM ledger_entry e JOIN billing_payment p ON p.id = e.payment_id WHERE p.member_subscription_id = '"
                + s.id() + "' AND e.kind = '" + kind + "' AND e.amount_cents = " + amountCents);
    }

    /** Pagos de la membresía que cumplen la condición sobre sus cargos. */
    private long paymentsWhere(MemberSub s, String condition) {
        return superuserCount("SELECT count(*) FROM billing_payment WHERE member_subscription_id = '" + s.id() + "' AND " + condition);
    }

    @Test
    void approvalActivatesTheMembershipAndThePendingAccount() {
        MemberSub s = pendingPaid("socio1");
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().customId()).isEqualTo(s.id().toString());
        assertThat(login("socio1@x.test", "ClaveSocio123")).isEqualTo(403);
        assertThat(lifecycle.reconcile(s).status()).isEqualTo(SubscriptionStatus.PENDING);   // retorno antes de aprobar: sigue PENDING
        FakePayPal.get().activate(s.paypalSubscriptionId());
        assertThat(webhook("BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + s.paypalSubscriptionId() + "\"}").getResponse().getStatus()).isEqualTo(200);
        lifecycle.reconcile(s);   // el retorno llega después: idempotente
        MemberSub active = reload(s);
        assertThat(active.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(active.currentPeriodEnd()).isAfter(Instant.now().plus(Duration.ofDays(29)));
        assertThat(login("socio1@x.test", "ClaveSocio123")).isEqualTo(200);
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();
        assertThat(memberships.activeMemberIds(t.tenantId())).containsExactly(s.userId());
        assertThat(notices("membership.welcome")).isEqualTo(1);
        assertThat(notices("membership.member-joined")).isEqualTo(1);
    }

    @Test
    void concurrentReconciliationsActivateOnceAndWelcomeOnce() throws Exception {
        MemberSub s = pendingPaid("socio2");
        FakePayPal.get().activate(s.paypalSubscriptionId());
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<MemberSub>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) results.add(pool.submit(() -> { go.await(); return lifecycle.reconcile(s); }));
            go.countDown();
            for (Future<MemberSub> f : results) assertThat(f.get(30, TimeUnit.SECONDS).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        } finally {
            pool.shutdownNow();
        }
        assertThat(notices("membership.welcome")).isEqualTo(1);
    }

    @Test
    void saleCreatesOneMembershipPaymentAndOneHeldSaleEntryEvenIfRepeated() {
        MemberSub s = activeMember("socio3");
        String body = sale(s, "SALE-M-" + UUID.randomUUID(), "15.00");
        String eventId = "WH-M-" + UUID.randomUUID();
        assertThat(webhook(eventId, "PAYMENT.SALE.COMPLETED", body).getResponse().getStatus()).isEqualTo(200);
        assertThat(webhook(eventId, "PAYMENT.SALE.COMPLETED", body).getResponse().getStatus()).isEqualTo(200);   // mismo evento: no se reprocesa
        assertThat(webhook("PAYMENT.SALE.COMPLETED", body).getResponse().getStatus()).isEqualTo(200);            // otro evento, misma venta
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE member_subscription_id = '" + s.id() + "' AND kind = 'MEMBERSHIP' AND amount_cents = 1500")).isEqualTo(1);
        assertThat(superuserCount("SELECT count(*) FROM ledger_entry WHERE tenant_id = '" + t.tenantId()
                + "' AND kind = 'SALE' AND amount_cents = 1500 AND available_at > now() + interval '6 days'")).isEqualTo(1);
        // neto: 1500 − tarifa estimada (81 + 30) − comisión global del 10 % (150)
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 1239));
    }

    @Test
    void saleFreezesTheCommissionOfThePlanInForce() {
        MemberSub s = activeMember("socio15");
        revokePlans(t.tenantId());
        grantPlan(t.tenantId(), "BASIC");   // comisión del 8 %
        String body = saleWithFee(s, "SALE-M-" + UUID.randomUUID(), "10.00", "0.84");
        assertThat(webhook("PAYMENT.SALE.COMPLETED", body).getResponse().getStatus()).isEqualTo(200);
        revokePlans(t.tenantId());
        grantPlan(t.tenantId(), "PRO");     // después la institución cambia a un plan del 5 %
        assertThat(webhook("PAYMENT.SALE.COMPLETED", body).getResponse().getStatus()).isEqualTo(200);   // reenvío de la misma venta
        assertThat(paymentsWhere(s, "commission_pct = 8 AND commission_cents = 80 AND fee_cents = 84 AND NOT fee_estimated")).isEqualTo(1);
        assertThat(entries(s, LedgerService.SALE, 1000)).isEqualTo(1);
        assertThat(entries(s, LedgerService.PROCESSOR_FEE, -84)).isEqualTo(1);
        assertThat(entries(s, LedgerService.SALE_COMMISSION, -80)).isEqualTo(1);
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 836));
    }

    @Test
    void exemptTenantPaysTheProcessorFeeButNoCommission() {
        MemberSub s = activeMember("socio16");
        exemptions.set(t.tenantId(), "prueba", rootId);
        assertThat(webhook("PAYMENT.SALE.COMPLETED", saleWithFee(s, "SALE-M-" + UUID.randomUUID(), "10.00", "0.84")).getResponse().getStatus()).isEqualTo(200);
        assertThat(paymentsWhere(s, "commission_pct = 0 AND commission_cents = 0 AND fee_cents = 84 AND NOT fee_estimated")).isEqualTo(1);
        assertThat(entries(s, LedgerService.PROCESSOR_FEE, -84)).isEqualTo(1);
        assertThat(superuserCount("SELECT count(*) FROM ledger_entry WHERE tenant_id = '" + t.tenantId() + "' AND kind = 'SALE_COMMISSION'")).isZero();
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 916));
    }

    @Test
    void saleWithoutFeeInTheEventIsEstimated() {
        MemberSub s = activeMember("socio17");
        assertThat(webhook("PAYMENT.SALE.COMPLETED", sale(s, "SALE-M-" + UUID.randomUUID(), "10.00")).getResponse().getStatus()).isEqualTo(200);
        assertThat(paymentsWhere(s, "fee_estimated AND fee_cents = 84 AND commission_pct = 10 AND commission_cents = 100")).isEqualTo(1);
        UUID paymentId = membershipPayments.page(t.tenantId(), 0, 1).get(0).id();
        assertThat(membershipPayments.charges(paymentId)).contains(new MembershipPayments.PaymentCharges(1000, 100));
        assertThat(entries(s, LedgerService.PROCESSOR_FEE, -84)).isEqualTo(1);
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 816));
    }

    /** La comisión se resuelve antes de abrir la transacción: si falla, el webhook responde 500 (PayPal reintenta) sin dejar pago ni asiento. */
    @Test
    void aFailingCommissionLookupLeavesNoPaymentAndNoEntries() {
        MemberSub s = activeMember("socio18");
        // el plan Comunidad no fija comisión: se lee el ajuste global en fresco, aquí ilegible (sin validar, directo en la tabla)
        superuser("INSERT INTO platform_setting (key, value_plain) VALUES ('" + SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT + "', 'roto')"
                + " ON CONFLICT (key) DO UPDATE SET value_plain = 'roto', value_cipher = NULL");
        try {
            assertThat(webhook("PAYMENT.SALE.COMPLETED", sale(s, "SALE-M-" + UUID.randomUUID(), "10.00")).getResponse().getStatus()).isEqualTo(500);
        } finally {
            settings.clear(rootId, SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT);
        }
        assertThat(membershipPayments(s)).isZero();
        assertThat(superuserCount("SELECT count(*) FROM ledger_entry WHERE tenant_id = '" + t.tenantId() + "'")).isZero();
    }

    @Test
    void aRefundAddsANegativeEntryAndKeepsTheMembership() {
        MemberSub s = activeMember("socio4");
        String saleId = "SALE-M-" + UUID.randomUUID();
        webhook("PAYMENT.SALE.COMPLETED", sale(s, saleId, "15.00"));
        String refund = "{\"id\":\"REF-" + UUID.randomUUID() + "\",\"sale_id\":\"" + saleId + "\",\"amount\":{\"total\":\"15.00\"}}";
        assertThat(webhook("PAYMENT.SALE.REFUNDED", refund).getResponse().getStatus()).isEqualTo(200);
        assertThat(webhook("PAYMENT.SALE.REFUNDED", refund).getResponse().getStatus()).isEqualTo(200);   // reenvío con otro id de evento
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(-1350, 1239));   // −1500 + 150 de comisión devuelta; la venta neta sigue retenida
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.ACTIVE);   // la membresía no se cancela sola
        assertThat(notices("membership.refund")).isEqualTo(1);
    }

    @Test
    void aLateFailedPaymentAfterARetryChargedKeepsTheMembershipActive() {
        MemberSub s = activeMember("socio5b");
        java.time.Instant failedAt = java.time.Instant.now().minusSeconds(3600);
        FakePayPal.get().charged(s.paypalSubscriptionId(), "S-MEM-RETRY", "15.00", "0.90", failedAt.plusSeconds(600));
        webhook("BILLING.SUBSCRIPTION.PAYMENT.FAILED", "{\"id\":\"" + s.paypalSubscriptionId()
                + "\",\"billing_info\":{\"last_failed_payment\":{\"time\":\"" + failedAt + "\"}}}");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(notices("membership.payment-failed")).isZero();
    }

    @Test
    void aFailedPaymentGivesGraceAndTheSweepExpiresItAfterwards() {
        MemberSub s = activeMember("socio5");
        FakePayPal.get().suspend(s.paypalSubscriptionId());
        webhook("BILLING.SUBSCRIPTION.PAYMENT.FAILED", "{\"id\":\"" + s.paypalSubscriptionId() + "\"}");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();   // dentro de la gracia
        assertThat(notices("membership.payment-failed")).isEqualTo(1);
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '8 days' WHERE id = '" + s.id() + "'");
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isFalse();   // tope duro aunque el repaso no haya pasado
        reconciler.tick();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");   // baja confirmada antes de vencer
        assertThat(notices("membership.expired")).isEqualTo(1);
        assertThat(notices("membership.member-left")).isEqualTo(1);
    }

    /** Spec §8.1: PayPal confirma; no se renueva, acceso hasta el fin, motivo guardado, aviso al miembro y a la institución una vez. */
    @Test
    void memberCancellationIsRecordedConfirmedAndKeepsAccessUntilThePeriodEnd() {
        MemberSub s = activeMember("socio6");
        lifecycle.cancelByMember(t.tenantId(), s.userId(), new CancelReason("PRICE", "Muy caro"));
        MemberSub c = reload(s);
        assertThat(c.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(c.cancelAtPeriodEnd()).isTrue();
        assertThat(c.cancellation().origin()).isEqualTo(CancelOrigin.SELF);
        assertThat(c.cancellation().reasonCode()).isEqualTo("PRICE");
        assertThat(c.cancellation().reasonText()).isEqualTo("Muy caro");
        assertThat(c.cancellation().actor()).isEqualTo(s.userId());
        assertThat(c.cancellation().confirmedAt()).isNotNull();
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();
        assertThat(notices("membership.cancelled")).isEqualTo(1);
        assertThat(notices("membership.member-cancelled")).isEqualTo(1);
        superuser("UPDATE member_subscription SET current_period_end = now() + interval '2 days' WHERE id = '" + s.id() + "'");
        reconciler.tick();
        assertThat(notices("membership.expiring")).isEqualTo(1);
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + s.id() + "'");
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isFalse();   // sin gracia tras la baja
        reconciler.tick();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(notices("membership.expiring")).isEqualTo(1);   // una sola vez
        assertThat(notices("membership.cancelled")).isEqualTo(1);
        assertThat(notices("membership.member-cancelled")).isEqualTo(1);
    }

    /** Spec §8.2: PayPal falla; la baja queda registrada y pendiente (sin error para el miembro) y el tic de reintento la confirma. */
    @Test
    void aPayPalFailureNeverFailsTheMemberAndTheRetryTickConfirmsTheCancellation() {
        MemberSub s = activeMember("socio19");
        FakePayPal.get().failCancellation(true);
        MemberSub c = lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        assertThat(c.cancelAtPeriodEnd()).isTrue();
        assertThat(reload(s).cancelAtPeriodEnd()).isTrue();
        assertThat(reload(s).cancellation().origin()).isEqualTo(CancelOrigin.SELF);
        assertThat(reload(s).cancellation().pending()).isTrue();
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();
        assertThat(notices("membership.cancelled")).isEqualTo(1);   // el miembro la ve como hecha
        assertThat(notices("membership.member-cancelled")).isEqualTo(1);
        reconciler.retryCancels();   // PayPal sigue fallando: sigue pendiente, sin romper nada
        assertThat(reload(s).cancellation().pending()).isTrue();
        FakePayPal.get().failCancellation(false);
        reconciler.retryCancels();
        assertThat(reload(s).cancellation().pending()).isFalse();
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        long cancels = FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + s.paypalSubscriptionId() + "/cancel");
        reconciler.retryCancels();   // ya confirmada: no vuelve a llamar a PayPal
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + s.paypalSubscriptionId() + "/cancel")).isEqualTo(cancels);
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(notices("membership.cancelled")).isEqualTo(1);
        assertThat(notices("membership.member-cancelled")).isEqualTo(1);
    }

    /** Review Focus 1: dos bajas a la vez y la baja cruzada desde PayPal dejan una sola petición y un aviso de cada tipo. */
    @Test
    void concurrentCancellationsAndACrossedPayPalCancellationRecordOneRequestAndNotifyOnce() throws Exception {
        MemberSub s = activeMember("socio20");
        FakePayPal.get().failCancellation(true);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<MemberSub>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> { go.await(); return lifecycle.cancelByMember(t.tenantId(), s.userId(), new CancelReason("OTHER", null)); }));
            }
            go.countDown();
            for (Future<MemberSub> f : results) assertThat(f.get(30, TimeUnit.SECONDS).cancelAtPeriodEnd()).isTrue();
        } finally {
            pool.shutdownNow();
        }
        Instant requestedAt = reload(s).cancellation().requestedAt();
        FakePayPal.get().failCancellation(false);
        FakePayPal.get().cancel(s.paypalSubscriptionId());   // el miembro la cancela también en PayPal
        assertThat(webhook("BILLING.SUBSCRIPTION.CANCELLED", "{\"id\":\"" + s.paypalSubscriptionId() + "\"}").getResponse().getStatus()).isEqualTo(200);
        lifecycle.cancelByMember(t.tenantId(), s.userId(), null);   // tercer clic: nada nuevo
        MemberSub c = reload(s);
        assertThat(c.cancellation().origin()).isEqualTo(CancelOrigin.SELF);
        assertThat(c.cancellation().reasonCode()).isEqualTo("OTHER");
        assertThat(c.cancellation().requestedAt()).isEqualTo(requestedAt);
        assertThat(c.cancellation().pending()).isFalse();   // el webhook la confirmó
        assertThat(c.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(notices("membership.cancelled")).isEqualTo(1);
        assertThat(notices("membership.member-cancelled")).isEqualTo(1);
    }

    /** Review Focus 2: con la baja pendiente, una conciliación con PayPal ACTIVE (próximo cobro un mes después) no alarga el periodo. */
    @Test
    void aPendingCancellationNeverExtendsThePeriodOnReconciliation() {
        MemberSub s = activeMember("socio21");
        superuser("UPDATE member_subscription SET current_period_end = now() + interval '5 days' WHERE id = '" + s.id() + "'");
        FakePayPal.get().failCancellation(true);
        lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        Instant start = reload(s).currentPeriodStart();
        Instant end = reload(s).currentPeriodEnd();
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().nextBillingTime()).isAfter(end.plus(Duration.ofDays(20)));
        lifecycle.reconcile(s);   // PayPal ACTIVE y sigue fallando la baja
        assertThat(reload(s).currentPeriodEnd()).isEqualTo(end);
        assertThat(reload(s).currentPeriodStart()).isEqualTo(start);
        assertThat(reload(s).cancellation().pending()).isTrue();
        FakePayPal.get().failCancellation(false);
        lifecycle.reconcile(s);   // la conciliación reintenta la baja y la confirma, sin mover el periodo
        assertThat(reload(s).currentPeriodEnd()).isEqualTo(end);
        assertThat(reload(s).cancellation().pending()).isFalse();
    }

    private long ledgerEntries() { return superuserCount("SELECT count(*) FROM ledger_entry WHERE tenant_id = '" + t.tenantId() + "'"); }

    /**
     * Spec §4.1.3: un cobro ejecutado después de pedir la baja (PayPal aún no la había confirmado) se guarda como tardío, se reembolsa
     * entero en PayPal, no entra en el libro mayor ni alarga el periodo, y la baja se reintenta.
     */
    @Test
    void aChargeAfterTheCancellationRequestIsRefundedInFullAndNeverReachesTheLedger() {
        MemberSub s = activeMember("socio40");
        FakePayPal.get().failCancellation(true);
        lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        assertThat(reload(s).cancellation().pending()).isTrue();
        FakePayPal.get().failCancellation(false);
        LedgerBalance before = ledger.balance(t.tenantId());
        long entries = ledgerEntries();
        Instant end = reload(s).currentPeriodEnd();
        String saleId = "SALE-M-" + UUID.randomUUID();
        FakePayPal.get().registerSale(saleId, "15.00");
        PayPalSubscriptionHandler.Sale sale = new PayPalSubscriptionHandler.Sale(saleId, 1500, Instant.now(), 60);
        assertThat(lifecycle.recordSale(s, sale)).isEqualTo(MemberSubscriptionService.LATE_CHARGE);   // la nota que se guarda con el evento
        assertThat(paymentsWhere(s, "late_charge AND paypal_sale_id = '" + saleId + "' AND kind = 'MEMBERSHIP' AND amount_cents = 1500 AND status = 'REFUNDED'"
                + " AND fee_cents IS NULL AND commission_cents IS NULL")).isEqualTo(1);
        assertThat(FakePayPal.get().refundIds(saleId)).hasSize(1);
        assertThat(FakePayPal.get().refundRequestIds(saleId)).containsOnly("late-" + saleId);
        assertThat(FakePayPal.get().refundBody(saleId)).isEqualTo("{}");   // total: sin importe
        assertThat(ledger.balance(t.tenantId())).isEqualTo(before);
        assertThat(ledgerEntries()).isEqualTo(entries);
        assertThat(reload(s).currentPeriodEnd()).isEqualTo(end);
        assertThat(reload(s).cancellation().pending()).isFalse();   // la baja se reintentó y PayPal la aceptó
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(lifecycle.recordSale(s, sale)).isEqualTo(MemberSubscriptionService.LATE_CHARGE);   // reenvío
        assertThat(FakePayPal.get().refundIds(saleId)).hasSize(1);
        assertThat(ledgerEntries()).isEqualTo(entries);
    }

    /** El webhook del reembolso de un cobro tardío lo marca REFUNDED sin asientos ni aviso, y el tic ya no lo reembolsa. */
    @Test
    void theRefundWebhookOfALateChargeMarksItRefundedWithoutEntries() {
        MemberSub s = activeMember("socio41");
        lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        FakePayPal.get().failRefund(true);
        String saleId = "SALE-M-" + UUID.randomUUID();
        lifecycle.recordSale(s, new PayPalSubscriptionHandler.Sale(saleId, 1500, Instant.now(), null));
        assertThat(paymentsWhere(s, "late_charge AND status = 'COMPLETED'")).isEqualTo(1);   // el reembolso falló: queda por reembolsar
        LedgerBalance before = ledger.balance(t.tenantId());
        long entries = ledgerEntries();
        String eventId = "WH-M-" + UUID.randomUUID();
        assertThat(webhook(eventId, "PAYMENT.SALE.REFUNDED", "{\"id\":\"REF-" + UUID.randomUUID() + "\",\"sale_id\":\"" + saleId + "\",\"amount\":{\"total\":\"15.00\"}}")
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(paymentsWhere(s, "late_charge AND status = 'REFUNDED' AND refunded_at IS NOT NULL")).isEqualTo(1);
        assertThat(ledgerEntries()).isEqualTo(entries);
        assertThat(ledger.balance(t.tenantId())).isEqualTo(before);
        assertThat(notices("membership.refund")).isZero();
        assertThat(eventStore.errorOf(eventId)).contains(cloud.aulasvirtuales.lms.billing.internal.PayPalWebhookService.LATE_CHARGE_ABSORBED);
        FakePayPal.get().failRefund(false);
        long calls = FakePayPal.get().count("POST", "/v1/payments/sale/" + saleId);
        reconciler.retryCancels();
        assertThat(FakePayPal.get().count("POST", "/v1/payments/sale/" + saleId)).isEqualTo(calls);
    }

    /** Si PayPal no acepta el reembolso, el tic lo reintenta con la misma clave hasta lograrlo, y después no lo repite. */
    @Test
    void aFailedLateChargeRefundIsRetriedByTheTickOnceAndOnlyOnce() {
        MemberSub s = activeMember("socio42");
        lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        FakePayPal.get().failRefund(true);
        String saleId = "SALE-M-" + UUID.randomUUID();
        assertThat(lifecycle.recordSale(s, new PayPalSubscriptionHandler.Sale(saleId, 1500, Instant.now(), null)))
                .isEqualTo(MemberSubscriptionService.LATE_CHARGE);   // nunca lanza: el webhook no falla
        assertThat(paymentsWhere(s, "late_charge AND status = 'COMPLETED'")).isEqualTo(1);
        reconciler.retryCancels();   // PayPal sigue fallando
        assertThat(paymentsWhere(s, "late_charge AND status = 'COMPLETED'")).isEqualTo(1);
        FakePayPal.get().failRefund(false);
        reconciler.retryCancels();
        assertThat(paymentsWhere(s, "late_charge AND status = 'REFUNDED'")).isEqualTo(1);
        assertThat(FakePayPal.get().refundIds(saleId)).hasSize(1);
        assertThat(FakePayPal.get().refundRequestIds(saleId)).hasSize(3).containsOnly("late-" + saleId);
        reconciler.retryCancels();   // ya reembolsado: no se reembolsa de nuevo
        assertThat(FakePayPal.get().refundRequestIds(saleId)).hasSize(3);
        assertThat(FakePayPal.get().refundIds(saleId)).hasSize(1);
    }

    /**
     * Review Focus 3: un cobro ejecutado un segundo ANTES de pedir la baja, cuyo aviso llega después, es legítimo: venta neta en el libro
     * mayor, periodo extendido (aunque PayPal ya tenga la baja), sin reembolso, y la baja sigue pedida para el fin del periodo nuevo.
     * Repetir el aviso no lo vuelve a extender.
     */
    @Test
    void aChargeExecutedBeforeTheCancellationRequestIsKeptAndExtendsThePeriod() {
        MemberSub s = activeMember("socio43");
        superuser("UPDATE member_subscription SET current_period_end = now() + interval '1 hour' WHERE id = '" + s.id() + "'");   // renovación inminente
        lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        MemberSub requested = reload(s);
        Instant requestedAt = requested.cancellation().requestedAt();
        String saleId = "SALE-M-" + UUID.randomUUID();
        PayPalSubscriptionHandler.Sale sale = new PayPalSubscriptionHandler.Sale(saleId, 1500, requestedAt.minusSeconds(1), null);
        assertThat(lifecycle.recordSale(s, sale)).isNull();
        assertThat(paymentsWhere(s, "paypal_sale_id = '" + saleId + "' AND NOT late_charge AND status = 'COMPLETED'")).isEqualTo(1);
        assertThat(entries(s, "SALE", 1500)).isEqualTo(1);
        assertThat(superuserCount("SELECT count(*) FROM ledger_entry e JOIN billing_payment p ON p.id = e.payment_id WHERE p.paypal_sale_id = '" + saleId
                + "' AND e.kind IN ('PROCESSOR_FEE','SALE_COMMISSION') AND e.amount_cents < 0")).isEqualTo(2);
        assertThat(FakePayPal.get().refundRequestIds(saleId)).isEmpty();
        MemberSub extended = reload(s);
        assertThat(extended.currentPeriodEnd()).isAfter(Instant.now().plus(Duration.ofDays(27)));
        assertThat(extended.cancelAtPeriodEnd()).isTrue();
        assertThat(extended.cancellation().requestedAt()).isEqualTo(requestedAt);
        assertThat(extended.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(lifecycle.recordSale(s, sale)).isNull();   // reenvío
        lifecycle.reconcile(s);
        assertThat(reload(s).currentPeriodEnd()).isEqualTo(extended.currentPeriodEnd());
        assertThat(entries(s, "SALE", 1500)).isEqualTo(1);
        // un cobro legítimo antiguo (ya reflejado en el periodo, p. ej. el primero) se asienta pero no lo vuelve a alargar
        lifecycle.recordSale(s, new PayPalSubscriptionHandler.Sale("SALE-M-" + UUID.randomUUID(), 1500, requestedAt.minus(Duration.ofDays(20)), null));
        assertThat(entries(s, "SALE", 1500)).isEqualTo(2);
        assertThat(reload(s).currentPeriodEnd()).isEqualTo(extended.currentPeriodEnd());
    }

    /** Cinco bajas que PayPal rechaza siempre (4xx) a la cabeza de la cola no detienen la pasada: la sexta se confirma en la misma. */
    @Test
    void cancellationsThatPayPalRefusesNeverBlockTheNewerOnes() {
        FakePayPal.get().failCancellation(true);
        List<MemberSub> members = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            MemberSub s = activeMember("socio6" + i);
            lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
            members.add(s);
        }
        FakePayPal.get().failCancellation(false);
        for (int i = 0; i < 5; i++) FakePayPal.get().refuseCancellation(members.get(i).paypalSubscriptionId());
        lifecycle.retryPendingCancels();
        for (int i = 0; i < 5; i++) assertThat(reload(members.get(i)).cancellation().pending()).isTrue();
        assertThat(reload(members.get(5)).cancellation().pending()).isFalse();
        assertThat(FakePayPal.get().subscription(members.get(5).paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    /**
     * Una venta sin fecha de cobro legible que llega con la baja pedida se trata como legítima (nunca se compara la hora de llegada):
     * asientos de la venta, sin reembolso.
     */
    @Test
    void anUndatedSaleAfterTheCancellationRequestIsANormalSale() {
        MemberSub s = activeMember("socio44");
        lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        String saleId = "SALE-M-" + UUID.randomUUID();
        // como la deja parseSale sin create_time legible: hora de llegada y marcada sin fecha (la prueba del plan pasa por el webhook)
        assertThat(lifecycle.recordSale(s, new PayPalSubscriptionHandler.Sale(saleId, 1500, Instant.now(), null, false))).isNull();
        assertThat(paymentsWhere(s, "paypal_sale_id = '" + saleId + "' AND NOT late_charge AND status = 'COMPLETED'")).isEqualTo(1);
        assertThat(entries(s, "SALE", 1500)).isEqualTo(1);
        assertThat(FakePayPal.get().refundRequestIds(saleId)).isEmpty();
    }

    /** Tope de tiempo del tic: con PayPal caído, la pasada de bajas pendientes se detiene tras 5 fallos seguidos. */
    @Test
    void aCancelRetryPassStopsAfterFiveConsecutivePayPalFailures() {
        FakePayPal.get().failCancellation(true);
        for (int i = 0; i < 7; i++) {
            MemberSub s = activeMember("socio5" + i);
            lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        }
        assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE tenant_id = '" + t.tenantId()
                + "' AND cancel_requested_at IS NOT NULL AND cancel_confirmed_at IS NULL")).isEqualTo(7);
        FakePayPal.get().failSubscriptionReads(true);
        long reads = FakePayPal.get().count("GET", "/v1/billing/subscriptions/");
        lifecycle.retryPendingCancels();
        assertThat(FakePayPal.get().count("GET", "/v1/billing/subscriptions/") - reads).isEqualTo(5);
        FakePayPal.get().failSubscriptionReads(false);
        FakePayPal.get().failCancellation(false);
        lifecycle.retryPendingCancels();
        assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE tenant_id = '" + t.tenantId()
                + "' AND cancel_requested_at IS NOT NULL AND cancel_confirmed_at IS NULL")).isZero();
    }

    /** Baja durante la gracia de un pago fallido (periodo vencido) con PayPal fallando: sin acceso al instante; vence al confirmarse. */
    @Test
    void aCancellationDuringTheGraceEndsAccessAtOnceAndExpiresOnceConfirmed() {
        MemberSub s = activeMember("socio22");
        FakePayPal.get().suspend(s.paypalSubscriptionId());
        webhook("BILLING.SUBSCRIPTION.PAYMENT.FAILED", "{\"id\":\"" + s.paypalSubscriptionId() + "\"}");
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '1 day' WHERE id = '" + s.id() + "'");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();   // dentro de la gracia
        FakePayPal.get().failCancellation(true);
        lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isFalse();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(reload(s).cancellation().pending()).isTrue();
        assertThat(notices("membership.cancelled")).isZero();   // no conserva acceso: no se le dice «hasta el …»
        FakePayPal.get().failCancellation(false);
        reconciler.retryCancels();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(reload(s).cancellation().pending()).isFalse();
        assertThat(notices("membership.expired")).isEqualTo(1);
    }

    /** Spec §8.9: la baja desde la cuenta de PayPal se registra con origen PAYPAL, sin motivo y ya confirmada. */
    @Test
    void cancellingAtPayPalFlagsTheEndOfThePeriodWithOriginPayPal() {
        MemberSub s = activeMember("socio7");
        FakePayPal.get().cancel(s.paypalSubscriptionId());
        webhook("BILLING.SUBSCRIPTION.CANCELLED", "{\"id\":\"" + s.paypalSubscriptionId() + "\"}");
        MemberSub c = reload(s);
        assertThat(c.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(c.cancelAtPeriodEnd()).isTrue();
        assertThat(c.cancellation().origin()).isEqualTo(CancelOrigin.PAYPAL);
        assertThat(c.cancellation().reasonCode()).isNull();
        assertThat(c.cancellation().reasonText()).isNull();
        assertThat(c.cancellation().actor()).isNull();
        assertThat(c.cancellation().pending()).isFalse();
        assertThat(notices("membership.cancelled")).isEqualTo(1);
        assertThat(notices("membership.member-cancelled")).isZero();
    }

    /** Spec §8.10: una gratuita o manual vence en el acto, con la baja registrada y confirmada. */
    @Test
    void freeAndManualMembershipsAreCancelledAtOnce() {
        UUID free = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.FREE, 0);
        UUID manualUser = UUID.fromString(api.createUser(admin, "manual1"));
        UUID manual = memberRow(manualUser, SubscriptionStatus.ACTIVE, MemberSource.MANUAL, 1500);
        assertThat(lifecycle.cancelByMember(t.tenantId(), t.adminUserId(), null).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(lifecycle.cancelByMember(t.tenantId(), manualUser, new CancelReason("NOT_USING", null)).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        for (UUID id : List.of(free, manual)) {
            MemberSub c = memberSubs.byId(id).orElseThrow();
            assertThat(c.status()).isEqualTo(SubscriptionStatus.EXPIRED);
            assertThat(c.cancellation().origin()).isEqualTo(CancelOrigin.SELF);
            assertThat(c.cancellation().pending()).isFalse();
        }
        assertThat(memberSubs.byId(manual).orElseThrow().cancellation().reasonCode()).isEqualTo("NOT_USING");
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions")).isZero();
        assertThat(notices("membership.expired")).isEqualTo(2);
        assertThat(notices("membership.member-cancelled")).isEqualTo(2);
    }

    /** El motivo es opcional; un código desconocido o un texto de más de 500 caracteres se rechazan sin registrar nada. */
    @Test
    void theCancelEndpointValidatesTheReasonAndExposesTheCancellation() {
        MemberSub s = activeMember("socio23");
        String token = api.login("socio23", "ClaveSocio123");
        String cancel = "/api/tenant/membership/me/cancel";
        assertThat(api.post(token, cancel, "{\"reasonCode\":\"BOGUS\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(api.post(token, cancel, "{\"reasonText\":\"" + "x".repeat(501) + "\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(reload(s).cancelAtPeriodEnd()).isFalse();
        assertThat(reload(s).cancellation()).isNull();
        FakePayPal.get().failCancellation(true);
        var r = api.post(token, cancel, "{\"reasonCode\":\"CONTENT\",\"reasonText\":\"  No era lo que esperaba  \"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);   // nunca 502 aunque PayPal falle
        assertThat(TenantApi.<Boolean>json(r, "$.subscription.cancelAtPeriodEnd")).isTrue();
        assertThat(TenantApi.<String>json(r, "$.subscription.cancelOrigin")).isEqualTo("SELF");
        assertThat(TenantApi.<String>json(r, "$.subscription.cancelReasonCode")).isEqualTo("CONTENT");
        assertThat(TenantApi.<String>json(r, "$.subscription.cancelReasonText")).isEqualTo("No era lo que esperaba");
        assertThat(TenantApi.<String>json(r, "$.subscription.cancelRequestedAt")).isNotNull();
        assertThat(TenantApi.body(r)).doesNotContain("cancelPending");   // el miembro no ve si PayPal la confirmó
        var members = api.get(admin, "/api/tenant/membership/members");
        assertThat(TenantApi.<List<Boolean>>json(members, "$.content[?(@.subscriptionId == '" + s.id() + "')].cancelPending")).containsExactly(true);
        assertThat(TenantApi.<List<String>>json(members, "$.content[?(@.subscriptionId == '" + s.id() + "')].cancelReasonCode")).containsExactly("CONTENT");
    }

    /** Filas marcadas antes de este proyecto (sin datos de la baja): se tratan como baja pedida de origen desconocido. */
    @Test
    void aLegacyFlaggedRowIsTreatedAsAlreadyRequested() {
        MemberSub s = activeMember("socio24");
        superuser("UPDATE member_subscription SET cancel_at_period_end = true WHERE id = '" + s.id() + "'");
        assertThat(lifecycle.cancelByMember(t.tenantId(), s.userId(), null).cancellation()).isNull();
        assertThat(notices("membership.member-cancelled")).isZero();
        lifecycle.reconcile(s);   // PayPal sigue ACTIVE: reintenta la baja sin alargar el periodo ni fallar
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(reload(s).cancellation()).isNull();
    }

    @Test
    void anAbandonedPendingIsClosedLocallyWithoutCancellingAtPayPalAndItsAccountIsDeleted() {
        MemberSub s = pendingPaid("socio8");
        superuser("UPDATE member_subscription SET created_at = now() - interval '25 hours' WHERE id = '" + s.id() + "'");
        reconciler.tick();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + s.paypalSubscriptionId() + "/cancel")).isZero();
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE id = '" + s.userId() + "'")).isZero();
    }

    /** F4: el cierre de una PENDING solo borra la cuenta si la creó el alta pública (created_account), nunca la de alguien ya existente. */
    @Test
    void anAbandonedSignedInCheckoutNeverDeletesAnEstablishedAccountEvenIfItIsSetToPending() {
        UUID userId = UUID.fromString(api.createUser(admin, "veterano"));
        String token = api.login("veterano", "ClaveUser123");
        String id = TenantApi.json(api.post(token, "/api/tenant/membership/join", "{}"), "$.subscriptionId");
        TenantContext.runAs(t.tenantId(), () -> userAccounts.update(userId, null, null, null, UserAccount.UserStatusView.PENDING, null));   // un admin la pone en PENDING
        superuser("UPDATE member_subscription SET created_at = now() - interval '25 hours' WHERE id = '" + id + "'");
        reconciler.tick();
        assertThat(memberSubs.byId(UUID.fromString(id)).orElseThrow().status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE id = '" + userId + "'")).isEqualTo(1);
    }

    @Test
    void aLateApprovalOfAClosedPendingIsCancelledAtPayPal() {
        MemberSub s = pendingPaid("socio9");
        superuser("UPDATE member_subscription SET created_at = now() - interval '25 hours' WHERE id = '" + s.id() + "'");
        reconciler.tick();
        FakePayPal.get().activate(s.paypalSubscriptionId());   // la persona aprueba tarde
        assertThat(webhook("BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + s.paypalSubscriptionId() + "\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.CANCELLED);
    }

    private void suspendInstitution() {
        assertThat(platformPost("/api/platform/tenants/" + t.tenantId() + "/suspend", "{}").getResponse().getStatus()).isEqualTo(200);
    }

    private long membershipPayments(MemberSub s) {
        return superuserCount("SELECT count(*) FROM billing_payment WHERE member_subscription_id = '" + s.id() + "'");
    }

    /**
     * F2 y spec §4.5: una institución suspendida no deja a PayPal cobrando a sus miembros. Suspenderla registra la baja (origen
     * TENANT_SUSPENDED) y el tic la pide a PayPal; la fila conserva su periodo (ya no se cierra en CANCELLED) y el repaso no la vuelve a
     * tocar ni registra cobros.
     */
    @Test
    void aSuspendedInstitutionsPayPalMembershipsAreCancelledAtPayPalAndKeepTheirPeriod() {
        MemberSub s = activeMember("socio13");
        webhook("PAYMENT.SALE.COMPLETED", sale(s, "SALE-M-" + UUID.randomUUID(), "15.00"));
        assertThat(membershipPayments(s)).isEqualTo(1);
        suspendInstitution();
        reconciler.retryCancels();
        reconciler.tick();
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(reload(s).cancellation().origin()).isEqualTo(CancelOrigin.TENANT_SUSPENDED);
        assertThat(reload(s).cancellation().pending()).isFalse();
        reconciler.tick();   // ya confirmada: el repaso no la vuelve a pedir ni registra cobros
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(membershipPayments(s)).isEqualTo(1);
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + s.paypalSubscriptionId() + "/cancel")).isEqualTo(1);
    }

    @Test
    void aFailedCancellationForASuspendedInstitutionStaysOpenFlaggedAndIsRetried() {
        MemberSub s = activeMember("socio14");
        suspendInstitution();
        FakePayPal.get().failCancellation(true);
        reconciler.retryCancels();
        reconciler.tick();
        MemberSub flagged = reload(s);
        assertThat(flagged.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(flagged.cancelAtPeriodEnd()).isTrue();
        assertThat(flagged.cancellation().pending()).isTrue();
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("ACTIVE");
        FakePayPal.get().failCancellation(false);
        reconciler.retryCancels();
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(reload(s).cancellation().pending()).isFalse();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.ACTIVE);   // conserva su periodo pagado
    }

    @Test
    void webhooksAreRoutedByThePayPalIdNeverByCustomId() {
        MemberSub s = pendingPaid("socio10");
        FakePayPal.get().activate(s.paypalSubscriptionId());
        String eventId = "WH-M-" + UUID.randomUUID();
        assertThat(webhook(eventId, "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"I-forged-" + UUID.randomUUID() + "\",\"custom_id\":\"" + s.id() + "\"}")
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf(eventId)).contains("unknown subscription");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.PENDING);
    }

    @Test
    void aPayPalFailureCreatingTheSubscriptionLeavesNothingBehind() {
        FakePayPal.get().respondWith("<html>proxy</html>");   // toda llamada a PayPal responde 200 con un cuerpo que no es JSON
        UserAccount u = TenantContext.runAs(t.tenantId(),
                () -> userAccounts.createPending(new NewUser("socio11", "socio11@x.test", "Socio 11", "ClaveSocio123", "es")));
        MemberSub pending = MemberSub.pending(t.tenantId(), u.id(), 1500, MemberSource.PAYPAL);
        memberSubs.insert(pending, true);
        assertThatThrownBy(() -> lifecycle.attachPayPal(pending, "P-fixed", t.host())).isInstanceOf(DomainException.class);
        assertThat(reload(pending).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE id = '" + u.id() + "'")).isZero();
    }

    /** P5: el libro mayor no casa pago e institución; el manejador lo verifica con la fila del pago y rehúsa con nota, sin asiento. */
    @Test
    void aRefundWhosePaymentAndMembershipBelongToDifferentInstitutionsIsNotRecorded() {
        var other = provision("otra");
        UUID foreignSub = UUID.randomUUID();
        UUID pay = UUID.randomUUID();
        String saleId = "SALE-X-" + pay;
        superuser("INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source) VALUES ('%s', '%s', '%s', 1500, 'ACTIVE', 'PAYPAL')"
                        .formatted(foreignSub, other.tenantId(), other.adminUserId()),
                "INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', 1500, '%s', 'COMPLETED', now())"
                        .formatted(pay, t.tenantId(), foreignSub, saleId));
        String eventId = "WH-M-" + UUID.randomUUID();
        assertThat(webhook(eventId, "PAYMENT.SALE.REFUNDED", "{\"id\":\"REF-" + UUID.randomUUID() + "\",\"sale_id\":\"" + saleId + "\",\"amount\":{\"total\":\"15.00\"}}")
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf(eventId)).contains(MemberSubscriptionService.TENANT_MISMATCH);
        assertThat(superuserCount("SELECT count(*) FROM ledger_entry WHERE payment_id = '" + pay + "'")).isZero();
        // sin asiento no hay nada reembolsado en el libro mayor: el pago sigue COMPLETED hasta que alguien lo revise
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE id = '" + pay + "' AND status = 'COMPLETED'")).isEqualTo(1);
        assertThat(notices("membership.refund")).isZero();
    }

    @Test
    void aSaleAlreadyRecordedForAnotherSubscriptionIsNotRecordedAgainAndLeavesANote() {
        MemberSub s = activeMember("socio12");
        UUID otherSub = memberRow(t.adminUserId(), SubscriptionStatus.CANCELLED, MemberSource.PAYPAL, 1500);
        UUID pay = payment(otherSub, 1500);
        String saleId = "SALE-T-" + pay;   // la venta de ese cobro
        String eventId = "WH-M-" + UUID.randomUUID();
        assertThat(webhook(eventId, "PAYMENT.SALE.COMPLETED", sale(s, saleId, "15.00")).getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf(eventId)).contains(MemberSubscriptionService.SALE_OF_ANOTHER);
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE member_subscription_id = '" + s.id() + "'")).isZero();
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 0));
    }

    /**
     * Rotación justa del barrido: más filas barribles que el límite, la mayoría marcadas para terminar que nunca cambian (antes iban
     * primero y, sin escribirse, acaparaban cada pasada). Una PENDING abandonada y una PAST_DUE fuera de la gracia se atienden en
     * ceil(N / límite) pasadas, con N el recuento GLOBAL de filas barribles (la BD de pruebas es compartida).
     */
    @Test
    void theSweepRotatesFairlySoRowsThatNeverChangeCannotStarveTheRest() {
        int limit = 5;
        int flagged = 10;
        String open = "INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source, current_period_start, current_period_end, cancel_at_period_end, created_at)"
                + " VALUES ('%s', '" + t.tenantId() + "', '%s', 1500, '%s', 'PAYPAL', %s, %s, %s, %s)";
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < flagged; i++) {
            rows.add(open.formatted(UUID.randomUUID(), UUID.randomUUID(), "ACTIVE", "now() - interval '10 days'", "now() + interval '20 days'", "true", "now()"));
        }
        UUID abandoned = UUID.randomUUID();
        UUID overdue = UUID.randomUUID();
        rows.add(open.formatted(abandoned, UUID.randomUUID(), "PENDING", "NULL", "NULL", "false", "now() - interval '25 hours'"));
        rows.add(open.formatted(overdue, UUID.randomUUID(), "PAST_DUE", "now() - interval '38 days'", "now() - interval '8 days'", "false", "now()"));
        superuser(rows.toArray(String[]::new));
        String flaggedUpdatedAt = "SELECT count(*) FROM member_subscription WHERE tenant_id = '" + t.tenantId() + "' AND cancel_at_period_end AND status = 'ACTIVE'";
        // el barrido recorre TODAS las instituciones de la BD compartida: el número de pasadas sale del recuento global de barribles
        long sweepable = superuserCount("SELECT count(*) FROM member_subscription WHERE status IN ('PENDING','ACTIVE','PAST_DUE')"
                + " AND (source = 'PAYPAL' OR status = 'PENDING' OR cancel_at_period_end)");
        long ticks = (sweepable + limit - 1) / limit;
        lifecycle.sweepLimit(limit);
        try {
            for (int i = 0; i < ticks; i++) reconciler.tick();
        } finally {
            lifecycle.sweepLimit(MemberSubscriptionService.MAX_PER_TICK);
        }
        assertThat(memberSubs.byId(abandoned).orElseThrow().status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(memberSubs.byId(overdue).orElseThrow().status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(superuserCount(flaggedUpdatedAt)).isEqualTo(flagged);   // las marcadas siguen igual: el barrido no las toca
        assertThat(superuserCount(flaggedUpdatedAt + " AND swept_at IS NOT NULL AND swept_at > updated_at")).isEqualTo(flagged);   // solo avanza su turno
    }
}
