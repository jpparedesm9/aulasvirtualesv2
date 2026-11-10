package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.MembershipPayments;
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

    @Test
    void memberCancellationKeepsAccessUntilThePeriodEndAndIsOnlyMarkedAfterPayPalConfirms() {
        MemberSub s = activeMember("socio6");
        FakePayPal.get().failCancellation(true);
        assertThatThrownBy(() -> lifecycle.cancelByMember(t.tenantId(), s.userId())).isInstanceOf(DomainException.class);
        assertThat(reload(s).cancelAtPeriodEnd()).isFalse();
        FakePayPal.get().failCancellation(false);
        lifecycle.cancelByMember(t.tenantId(), s.userId());
        MemberSub c = reload(s);
        assertThat(c.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(c.cancelAtPeriodEnd()).isTrue();
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();
        assertThat(notices("membership.cancelled")).isEqualTo(1);
        superuser("UPDATE member_subscription SET current_period_end = now() + interval '2 days' WHERE id = '" + s.id() + "'");
        reconciler.tick();
        assertThat(notices("membership.expiring")).isEqualTo(1);
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + s.id() + "'");
        reconciler.tick();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(notices("membership.expiring")).isEqualTo(1);   // una sola vez
    }

    @Test
    void cancellingAtPayPalFlagsTheEndOfThePeriod() {
        MemberSub s = activeMember("socio7");
        FakePayPal.get().cancel(s.paypalSubscriptionId());
        webhook("BILLING.SUBSCRIPTION.CANCELLED", "{\"id\":\"" + s.paypalSubscriptionId() + "\"}");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(reload(s).cancelAtPeriodEnd()).isTrue();
        assertThat(notices("membership.cancelled")).isEqualTo(1);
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
        TenantContext.runAs(t.tenantId(), () -> userAccounts.update(userId, null, null, null, UserAccount.UserStatusView.PENDING));   // un admin la pone en PENDING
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

    /** F2: una institución suspendida no deja a PayPal cobrando a sus miembros: el repaso da de baja allí (confirmada) y cierra la fila. */
    @Test
    void aSuspendedInstitutionsPayPalMembershipsAreCancelledAtPayPalAndClosed() {
        MemberSub s = activeMember("socio13");
        webhook("PAYMENT.SALE.COMPLETED", sale(s, "SALE-M-" + UUID.randomUUID(), "15.00"));
        assertThat(membershipPayments(s)).isEqualTo(1);
        suspendInstitution();
        reconciler.tick();
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isFalse();
        reconciler.tick();   // ya cerrada: el repaso no la vuelve a tocar ni registra cobros
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(membershipPayments(s)).isEqualTo(1);
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + s.paypalSubscriptionId() + "/cancel")).isEqualTo(1);
    }

    @Test
    void aFailedCancellationForASuspendedInstitutionStaysOpenFlaggedAndIsRetried() {
        MemberSub s = activeMember("socio14");
        suspendInstitution();
        FakePayPal.get().failCancellation(true);
        reconciler.tick();
        MemberSub flagged = reload(s);
        assertThat(flagged.status()).isEqualTo(SubscriptionStatus.ACTIVE);   // nunca CANCELLED sin la baja confirmada
        assertThat(flagged.cancelAtPeriodEnd()).isTrue();
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("ACTIVE");
        FakePayPal.get().failCancellation(false);
        reconciler.tick();
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.CANCELLED);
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
