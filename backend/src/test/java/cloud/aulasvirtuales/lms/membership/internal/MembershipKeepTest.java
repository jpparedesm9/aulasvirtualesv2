package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.billing.SaleRecovery;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * «Mantener mi suscripción» (spec cancelación §4.3): una sucesora PENDING que releva a la cancelada, creada en PayPal con el primer
 * cobro el día en que termina lo ya pagado. Sin hueco de acceso, sin dos cobros por el mismo periodo, sin avisos de alta ni de baja en
 * el relevo. Incluye el cobro legítimo de la renovación que llega tras la baja (Ruling 15): nunca queda sin su periodo.
 */
class MembershipKeepTest extends MembershipTestSupport {

    private static final String ME = "/api/tenant/membership/me";
    private static final String KEEP = "/api/tenant/membership/me/keep";
    private static final String CANCEL = "/api/tenant/membership/me/cancel";
    private static final Duration GRACE = Duration.ofDays(7);

    @Autowired Memberships memberships;
    @Autowired MembershipJoinService join;
    @Autowired LedgerService ledger;
    @Autowired SaleRecovery sales;

    private record Member(String token, MemberSub sub) { }

    @BeforeEach
    void openPaidOffer() {
        community();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", null);
    }

    /** Usuario con sesión que se une a la membresía de pago y la aprueba en PayPal (ACTIVE). */
    private Member member(String username) {
        api.createUser(admin, username);
        String token = api.login(username, "ClaveUser123");
        String id = TenantApi.json(api.post(token, "/api/tenant/membership/join", "{}"), "$.subscriptionId");
        MemberSub s = memberSubs.byId(UUID.fromString(id)).orElseThrow();
        FakePayPal.get().activate(s.paypalSubscriptionId());
        return new Member(token, lifecycle.reconcile(s));
    }

    private MemberSub reload(MemberSub s) { return memberSubs.byId(s.id()).orElseThrow(); }

    private MemberSub successorOf(MemberSub s) { return memberSubs.successorOf(s.id()).orElseThrow(); }

    private boolean active(UUID userId) { return memberships.isActiveMember(t.tenantId(), userId); }

    private String paypalStatus(MemberSub s) { return FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status(); }

    private MvcTestResult me(Member m) { return api.get(m.token(), ME); }

    /** Cancela, mantiene y aprueba en PayPal: devuelve la sucesora ya ACTIVE. */
    private MemberSub keptAndApproved(Member m) {
        assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatusOk();
        MemberSub succ = successorOf(m.sub());
        FakePayPal.get().activate(succ.paypalSubscriptionId());
        assertThat(join.afterReturn(t.tenantId(), succ.id())).isEqualTo(SubscriptionStatus.ACTIVE);
        return reload(succ);
    }

    private void periodEndsNow(MemberSub s) {
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + s.id() + "'");
    }

    /** El relevo llega: la cancelada termina y su sucesora empieza en ese mismo instante (su primer cobro aún sin aviso). */
    private void handOverNow(MemberSub pred, MemberSub succ) {
        // Microseconds, like the column: a Linux JDK reads the clock in nanoseconds and the compare-after-reload would fail by the rest.
        Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(60);
        superuser("UPDATE member_subscription SET current_period_end = '" + at + "' WHERE id = '" + pred.id() + "'");
        superuser("UPDATE member_subscription SET current_period_start = '" + at + "', current_period_end = '" + at + "' WHERE id = '" + succ.id() + "'");
        FakePayPal.get().started(succ.paypalSubscriptionId(), at);   // en PayPal el inicio también pasó
    }

    private long membershipEnrollments(UUID userId, String status) {
        return superuserCount("""
                SELECT count(*) FROM enrollment e JOIN enrol_method m ON m.id = e.method_id
                 WHERE m.type = 'MEMBERSHIP' AND e.user_id = '%s' AND e.status = '%s'""".formatted(userId, status));
    }

    // ------------------------------------------------------------------ mantener y aprobar

    @Test
    void keepingAndApprovingHandsOverWithoutAGapAndWithoutChargingTwice() {
        Member m = member("keep1");
        MemberSub pred = m.sub();
        assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();
        pred = reload(pred);
        assertThat(active(pred.userId())).isTrue();   // antes del relevo
        MvcTestResult view = me(m);
        assertThat(TenantApi.<Boolean>json(view, "$.subscription.keepAvailable")).isTrue();
        assertThat(TenantApi.<Integer>json(view, "$.subscription.keepPriceCents")).isEqualTo(1500);
        assertThat(TenantApi.<Object>json(view, "$.subscription.successor")).isNull();

        MvcTestResult kept = api.post(m.token(), KEEP, "{}");
        assertThat(kept).hasStatusOk();
        assertThat(TenantApi.<String>json(kept, "$.approveUrl")).isNotBlank();
        MemberSub succ = successorOf(pred);
        assertThat(succ.status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(succ.succeedsId()).isEqualTo(pred.id());
        assertThat(succ.priceCents()).isEqualTo(1500);
        assertThat(FakePayPal.get().subscription(succ.paypalSubscriptionId()).orElseThrow().startTime()).isEqualTo(pred.currentPeriodEnd());
        assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE id = '" + succ.id() + "' AND NOT created_account")).isEqualTo(1);

        FakePayPal.get().activate(succ.paypalSubscriptionId());
        assertThat(join.afterReturn(t.tenantId(), succ.id())).isEqualTo(SubscriptionStatus.ACTIVE);
        succ = reload(succ);
        assertThat(succ.currentPeriodStart()).isEqualTo(pred.currentPeriodEnd());   // el primer periodo termina en el primer cobro
        assertThat(succ.currentPeriodEnd()).isEqualTo(pred.currentPeriodEnd());
        assertThat(memberSubs.openAllOf(t.tenantId(), pred.userId())).hasSize(2);
        assertThat(active(pred.userId())).isTrue();   // durante
        assertThat(notices("membership.welcome")).isEqualTo(1);   // solo la del alta original
        assertThat(notices("membership.member-joined")).isEqualTo(1);
        assertThat(notices("membership.kept")).isEqualTo(1);
        view = me(m);
        assertThat(TenantApi.<String>json(view, "$.subscription.id")).isEqualTo(pred.id().toString());
        assertThat(TenantApi.<String>json(view, "$.subscription.successor.status")).isEqualTo("ACTIVE");
        assertThat(TenantApi.<Integer>json(view, "$.subscription.successor.priceCents")).isEqualTo(1500);
        assertThat(Instant.parse(TenantApi.<String>json(view, "$.subscription.successor.firstChargeAt"))).isEqualTo(pred.currentPeriodEnd());
        assertThat(TenantApi.<Boolean>json(view, "$.subscription.keepAvailable")).isFalse();
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("BILLING_STATE");

        // relevo: la cancelada vence y la sucesora cobra su primer periodo con una venta normal
        handOverNow(pred, succ);
        assertThat(lifecycle.expireIfDue(reload(pred), GRACE).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(active(pred.userId())).isTrue();   // después
        String saleId = "SALE-K-" + UUID.randomUUID();
        assertThat(lifecycle.recordSale(succ, new PayPalSubscriptionHandler.Sale(saleId, 1500, Instant.now(), null))).isNull();
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE member_subscription_id = '" + succ.id() + "' AND NOT late_charge")).isEqualTo(1);
        assertThat(paypalStatus(pred)).isEqualTo("CANCELLED");   // la cancelada nunca vuelve a cobrar
        assertThat(active(pred.userId())).isTrue();
        assertThat(TenantApi.<String>json(me(m), "$.subscription.id")).isEqualTo(succ.id().toString());
    }

    @Test
    void theSuccessorUsesTodaysOfferPriceShownBeforehand() {
        Member m = member("keep2");
        assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();
        offerService.update(t.tenantId(), true, 2500, "Comunidad", null);

        assertThat(TenantApi.<Integer>json(me(m), "$.subscription.keepPriceCents")).isEqualTo(2500);
        assertThat(TenantApi.<Integer>json(me(m), "$.subscription.priceCents")).isEqualTo(1500);   // lo que pagaba
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatusOk();

        MemberSub succ = successorOf(m.sub());
        assertThat(succ.priceCents()).isEqualTo(2500);
        assertThat(FakePayPal.get().planPrice(FakePayPal.get().subscription(succ.paypalSubscriptionId()).orElseThrow().planId())).contains("25.00");
    }

    @Test
    void notApprovingLeavesTheCancelledSubscriptionAsItWasAndTheSuccessorIsClosedAfter24Hours() {
        Member m = member("keep3");
        assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();
        MemberSub pred = reload(m.sub());
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatusOk();
        MemberSub succ = successorOf(pred);
        superuser("UPDATE member_subscription SET created_at = now() - interval '25 hours' WHERE id = '" + succ.id() + "'");

        lifecycle.sweep();

        assertThat(reload(succ).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        MemberSub after = reload(pred);
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.cancelAtPeriodEnd()).isTrue();
        assertThat(after.currentPeriodEnd()).isEqualTo(pred.currentPeriodEnd());
        assertThat(active(pred.userId())).isTrue();
        // la cuenta ya existía: cerrar la sucesora nunca la borra
        assertThat(TenantContext.runAs(t.tenantId(), () -> userAccounts.findById(pred.userId())).map(UserAccount::status))
                .contains(UserAccount.UserStatusView.ACTIVE);
        assertThat(TenantApi.<Boolean>json(me(m), "$.subscription.keepAvailable")).isTrue();
    }

    @Test
    void keepingAgainClosesThePreviousUnapprovedSuccessorFirst() {
        Member m = member("keep4");
        assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatusOk();
        MemberSub first = successorOf(m.sub());

        assertThat(api.post(m.token(), KEEP, "{}")).hasStatusOk();

        assertThat(reload(first).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        MemberSub second = successorOf(m.sub());
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(second.status()).isEqualTo(SubscriptionStatus.PENDING);
    }

    @Test
    void cancellingTheSuccessorBeforeItStartsClosesItAndPutsTheMemberBackToCancelled() {
        Member m = member("keep5");
        MemberSub succ = keptAndApproved(m);
        MemberSub pred = reload(m.sub());

        assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();

        MemberSub closed = reload(succ);
        assertThat(closed.status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(closed.cancellation().origin()).isEqualTo(CancelOrigin.SELF);
        assertThat(paypalStatus(succ)).isEqualTo("CANCELLED");
        MemberSub after = reload(pred);
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.currentPeriodEnd()).isEqualTo(pred.currentPeriodEnd());
        assertThat(after.cancellation().requestedAt()).isEqualTo(pred.cancellation().requestedAt());
        assertThat(active(pred.userId())).isTrue();
        MvcTestResult view = me(m);
        assertThat(TenantApi.<String>json(view, "$.subscription.id")).isEqualTo(pred.id().toString());
        assertThat(TenantApi.<Boolean>json(view, "$.subscription.keepAvailable")).isTrue();
        assertThat(TenantApi.<Object>json(view, "$.subscription.successor")).isNull();
    }

    @Test
    void cancellingTheSuccessorWhenPayPalFailsIsRecordedFirstAndTheTickClosesIt() {
        Member m = member("keep6");
        MemberSub succ = keptAndApproved(m);
        FakePayPal.get().failCancellation(true);

        assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();   // nunca 502

        assertThat(reload(succ).cancellation().pending()).isTrue();
        assertThat(reload(succ).cancelAtPeriodEnd()).isTrue();
        FakePayPal.get().failCancellation(false);
        lifecycle.retryPendingCancels();
        assertThat(reload(succ).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(paypalStatus(succ)).isEqualTo("CANCELLED");
        assertThat(TenantApi.<Boolean>json(me(m), "$.subscription.keepAvailable")).isTrue();
    }

    @Test
    void whenTheCancelledOneEndsWithAnApprovedSuccessorThereIsNoExpiredOrLeftNoticeAndEnrollmentsStay() {
        course("KEEP-A", true);
        Member m = member("keep7");
        UUID userId = m.sub().userId();
        assertThat(membershipEnrollments(userId, "ACTIVE")).isEqualTo(1);
        MemberSub succ = keptAndApproved(m);
        MemberSub pred = reload(m.sub());
        superuser("UPDATE member_subscription SET current_period_end = now() + interval '1 day' WHERE id = '" + pred.id() + "'");
        lifecycle.markExpiring(reload(pred));
        assertThat(notices("membership.expiring")).isZero();   // no termina: la sucesora toma el relevo

        handOverNow(pred, succ);
        lifecycle.sweep();

        assertThat(reload(pred).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(reload(succ).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(notices("membership.expired")).isZero();
        assertThat(notices("membership.member-left")).isZero();
        assertThat(membershipEnrollments(userId, "ACTIVE")).isEqualTo(1);
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isZero();
        assertThat(active(userId)).isTrue();
    }

    // ------------------------------------------------------------------ suspensiones (Review Focus 5)

    @Test
    void suspendingTheUserCancelsBothTheCancelledOneAndItsApprovedSuccessor() {
        Member m = member("keep8");
        MemberSub succ = keptAndApproved(m);
        MemberSub pred = reload(m.sub());

        assertThat(api.patch(admin, "/api/tenant/users/" + pred.userId(), "{\"status\":\"SUSPENDED\"}")).hasStatusOk();

        assertThat(reload(pred).cancelAtPeriodEnd()).isTrue();
        assertThat(reload(pred).cancellation().origin()).isEqualTo(CancelOrigin.SELF);   // ya tenía su baja: no se pisa
        MemberSub s = reload(succ);
        assertThat(s.cancellation().origin()).isEqualTo(CancelOrigin.USER_SUSPENDED);
        assertThat(s.cancellation().pending()).isFalse();
        assertThat(s.status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(paypalStatus(succ)).isEqualTo("CANCELLED");
        assertThat(paypalStatus(pred)).isEqualTo("CANCELLED");
        assertThat(notices("membership.cancelled-by-suspension")).isEqualTo(1);

        assertThat(api.patch(admin, "/api/tenant/users/" + pred.userId(), "{\"status\":\"ACTIVE\"}")).hasStatusOk();
        assertThat(active(pred.userId())).isTrue();   // lo pagado sigue hasta su fin
    }

    @Test
    void suspendingTheInstitutionReachesTheSuccessorAndTheTickCancelsItAtPayPal() {
        Member m = member("keep9");
        MemberSub succ = keptAndApproved(m);
        MemberSub pred = reload(m.sub());

        assertThat(platformPost("/api/platform/tenants/" + t.tenantId() + "/suspend", "{}").getResponse().getStatus()).isEqualTo(200);

        assertThat(reload(succ).cancellation().origin()).isEqualTo(CancelOrigin.TENANT_SUSPENDED);
        assertThat(reload(pred).cancellation().origin()).isEqualTo(CancelOrigin.SELF);
        lifecycle.retryPendingCancels();
        assertThat(reload(succ).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(paypalStatus(succ)).isEqualTo("CANCELLED");

        assertThat(platformPost("/api/platform/tenants/" + t.tenantId() + "/activate", "{}").getResponse().getStatus()).isEqualTo(200);
        assertThat(active(pred.userId())).isTrue();
    }

    // ------------------------------------------------------------------ cuándo no se puede mantener

    @Test
    void withTheOfferDisabledOrFreeThereIsNoKeepAndTheEndpointAnswers409() {
        Member m = member("keep10");
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("BILLING_STATE");   // sin baja pedida
        assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();

        offers.upsert(t.tenantId(), false, 1500, "Comunidad", null);
        assertThat(TenantApi.<Boolean>json(me(m), "$.subscription.keepAvailable")).isFalse();
        assertThat(TenantApi.<Object>json(me(m), "$.subscription.keepPriceCents")).isNull();
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("BILLING_STATE");

        offers.upsert(t.tenantId(), true, 0, "Comunidad", null);
        assertThat(TenantApi.<Boolean>json(me(m), "$.subscription.keepAvailable")).isFalse();
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("BILLING_STATE");

        offers.upsert(t.tenantId(), true, 1500, "Comunidad", null);
        periodEndsNow(m.sub());   // sin periodo por delante
        assertThat(TenantApi.<Boolean>json(me(m), "$.subscription.keepAvailable")).isFalse();
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("BILLING_STATE");
        assertThat(memberSubs.successorOf(m.sub().id())).isEmpty();
    }

    // ------------------------------------------------------------------ la institución cancela con una sucesora

    @Test
    void theAdminCancelStopsBothChargesAndRefundsTheLastPaymentOfThePaidOne() {
        Member m = member("keep11");
        String saleId = "SALE-K-" + UUID.randomUUID();
        FakePayPal.get().registerSale(saleId, "15.00");
        lifecycle.recordSale(m.sub(), new PayPalSubscriptionHandler.Sale(saleId, 1500, Instant.now(), null));
        MemberSub succ = keptAndApproved(m);
        MemberSub pred = reload(m.sub());
        ledger.recordAdjustment(t.tenantId(), 10_000, "saldo de prueba");

        MvcTestResult r = api.post(admin, "/api/tenant/membership/members/" + pred.userId() + "/cancel", "{\"refundLastPayment\":true}");

        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.refund")).isEqualTo("DONE");
        assertThat(FakePayPal.get().refundIds(saleId)).hasSize(1);
        assertThat(reload(pred).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(reload(succ).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(reload(succ).cancellation().origin()).isEqualTo(CancelOrigin.ADMIN);
        assertThat(paypalStatus(succ)).isEqualTo("CANCELLED");
        assertThat(active(pred.userId())).isFalse();
    }

    @Test
    void theAdminCancelWithoutRefundClosesTheSuccessorAndKeepsThePaidPeriod() {
        Member m = member("keep12");
        MemberSub succ = keptAndApproved(m);
        MemberSub pred = reload(m.sub());
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/membership/members/" + pred.userId() + "/cancel-preview"), "$.cancellable")).isTrue();

        assertThat(api.post(admin, "/api/tenant/membership/members/" + pred.userId() + "/cancel", "{\"refundLastPayment\":false}")).hasStatusOk();

        assertThat(reload(succ).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(paypalStatus(succ)).isEqualTo("CANCELLED");
        assertThat(reload(pred).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(active(pred.userId())).isTrue();
        assertThat(notices("membership.cancelled-by-admin")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ Ruling 15: la renovación cobrada justo antes de la baja

    @Test
    void theCancelPathDoesNotExpireAnActivePayPalRowWhoseRenewalWasChargedMomentsAgo() {
        MemberSub s = activeMember("keep13");
        periodEndsNow(s);   // PayPal cobró la renovación hace un momento; su aviso aún no llegó
        lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        MemberSub c = reload(s);
        assertThat(c.cancellation().pending()).isFalse();
        assertThat(c.status()).isEqualTo(SubscriptionStatus.ACTIVE);   // no vence en el acto
        Instant oldEnd = c.currentPeriodEnd();

        String saleId = "SALE-K-" + UUID.randomUUID();
        assertThat(lifecycle.recordSale(s, new PayPalSubscriptionHandler.Sale(saleId, 1500, c.cancellation().requestedAt().minusSeconds(60), null))).isNull();

        MemberSub after = reload(s);
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.currentPeriodEnd()).isAfter(oldEnd.plus(Duration.ofDays(27)));
        assertThat(after.cancelAtPeriodEnd()).isTrue();
        assertThat(active(s.userId())).isTrue();
    }

    @Test
    void aLegitimateRenewalArrivingAfterTheSweepExpiredTheCancelledRowReopensIt() {
        course("KEEP-B", true);
        MemberSub s = activeMember("keep14");
        periodEndsNow(s);
        lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        assertThat(lifecycle.expireIfDue(reload(s), GRACE).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(active(s.userId())).isFalse();
        assertThat(membershipEnrollments(s.userId(), "SUSPENDED")).isEqualTo(1);
        MemberSub expired = reload(s);

        PayPalSubscriptionHandler.Sale sale = new PayPalSubscriptionHandler.Sale("SALE-K-" + UUID.randomUUID(), 1500,
                expired.cancellation().requestedAt().minusSeconds(60), null);
        assertThat(lifecycle.recordSale(s, sale)).isNull();

        MemberSub reopened = reload(s);
        assertThat(reopened.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(reopened.cancelAtPeriodEnd()).isTrue();
        assertThat(reopened.currentPeriodEnd()).isAfter(Instant.now().plus(Duration.ofDays(27)));
        assertThat(active(s.userId())).isTrue();
        assertThat(membershipEnrollments(s.userId(), "ACTIVE")).isEqualTo(1);   // MembershipChanged: la matrícula vuelve
        assertThat(lifecycle.recordSale(s, sale)).isNull();   // reenvío: no la alarga otra vez
        assertThat(reload(s).currentPeriodEnd()).isEqualTo(reopened.currentPeriodEnd());
    }

    // ------------------------------------------------------------------ relleno de ventas perdidas (ADR-0121)

    private long ledgerEntries(UUID memberSubscriptionId) {
        return superuserCount("SELECT count(*) FROM ledger_entry l JOIN billing_payment p ON p.id = l.payment_id WHERE p.member_subscription_id = '"
                + memberSubscriptionId + "' AND NOT p.late_charge");
    }

    /** La renovación se cobró antes de la baja y su webhook se perdió: el repaso la encuentra en PayPal, la asienta y no la vence. */
    @Test
    void aLostRenewalOfTheCancelledRowIsRecoveredByTheSweepWithItsLedgerEntry() {
        MemberSub s = activeMember("keep30");
        periodEndsNow(s);
        Instant renewal = reload(s).currentPeriodEnd();
        lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        long entries = ledgerEntries(s.id());
        String saleId = "SALE-KR-" + UUID.randomUUID();
        FakePayPal.get().charged(s.paypalSubscriptionId(), saleId, "15.00", "0.80", renewal);   // cobrada, sin webhook

        lifecycle.sweep();

        MemberSub after = reload(s);
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.currentPeriodEnd()).isAfter(Instant.now().plus(Duration.ofDays(27)));
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE paypal_sale_id = '" + saleId + "' AND NOT late_charge")).isEqualTo(1);
        assertThat(ledgerEntries(s.id())).isGreaterThan(entries);
        assertThat(active(s.userId())).isTrue();

        long recorded = ledgerEntries(s.id());
        lifecycle.sweep();   // otra pasada: nada nuevo
        assertThat(ledgerEntries(s.id())).isEqualTo(recorded);
    }

    /** La sucesora ya empezó y su primer cobro solo se ve en PayPal: el repaso lo asienta y la sucesora recibe su periodo. */
    @Test
    void aStartedSuccessorWhoseFirstSaleWasLostGetsItsPeriodFromTheSweep() {
        Member m = member("keep31");
        MemberSub succ = keptAndApproved(m);
        MemberSub pred = reload(m.sub());
        handOverNow(pred, succ);
        Instant at = reload(succ).currentPeriodStart();
        String saleId = "SALE-KS-" + UUID.randomUUID();
        FakePayPal.get().charged(succ.paypalSubscriptionId(), saleId, "15.00", null, at.plusSeconds(5));

        lifecycle.sweep();

        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE member_subscription_id = '" + succ.id() + "' AND NOT late_charge")).isEqualTo(1);
        assertThat(ledgerEntries(succ.id())).isPositive();
        MemberSub s = reload(succ);
        assertThat(s.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(s.currentPeriodEnd()).isAfter(Instant.now().plus(Duration.ofDays(27)));
        assertThat(active(pred.userId())).isTrue();
    }

    /** Revisión del relleno: una venta legítima que aparece en PayPal después de que la fila venciera la reabre con su periodo y su asiento. */
    @Test
    void anExpiredRowIsReopenedByARecoveredLegitimateRenewal() {
        MemberSub s = activeMember("keep32");
        periodEndsNow(s);
        Instant renewal = reload(s).currentPeriodEnd();
        lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        lifecycle.expireIfDue(reload(s), GRACE);
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        String saleId = "SALE-KX-" + UUID.randomUUID();
        FakePayPal.get().charged(s.paypalSubscriptionId(), saleId, "15.00", "0.80", renewal);   // cobrada antes de la baja, sin webhook

        assertThat(sales.recover(s.paypalSubscriptionId())).isEqualTo(1);

        MemberSub after = reload(s);
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.cancelAtPeriodEnd()).isTrue();   // la baja sigue pedida para el fin del periodo nuevo
        assertThat(after.currentPeriodEnd()).isAfter(Instant.now().plus(Duration.ofDays(27)));
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE paypal_sale_id = '" + saleId + "' AND NOT late_charge")).isEqualTo(1);
        assertThat(ledgerEntries(s.id())).isPositive();
        assertThat(active(s.userId())).isTrue();
    }

    /** Revisión del relleno: una transacción no COMPLETED de una membresía no se registra ni asienta (solo un aviso para revisarla). */
    @Test
    void aNonCompletedMembershipTransactionIsNeitherRecordedNorBooked() {
        MemberSub s = activeMember("keep33");
        long entries = ledgerEntries(s.id());
        String saleId = "SALE-KP-" + UUID.randomUUID();
        FakePayPal.get().transactionsOf(s.paypalSubscriptionId(), saleId, "PENDING", "15.00", "0.80", Instant.now().minusSeconds(60));

        assertThat(sales.recover(s.paypalSubscriptionId())).isZero();

        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE paypal_sale_id = '" + saleId + "'")).isZero();
        assertThat(ledgerEntries(s.id())).isEqualTo(entries);
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    /** Revisión del relleno: el webhook y el repaso procesan la misma venta a la vez; queda un solo pago y una sola venta en el libro mayor. */
    @Test
    void theWebhookAndTheSweepRacingOnTheSameSaleBookItOnce() throws Exception {
        MemberSub s = activeMember("keep34");
        String saleId = "SALE-KR2-" + UUID.randomUUID();
        Instant paidAt = Instant.now().minusSeconds(30);
        FakePayPal.get().charged(s.paypalSubscriptionId(), saleId, "15.00", "0.80", paidAt);
        String resource = "{\"id\":\"%s\",\"billing_agreement_id\":\"%s\",\"amount\":{\"total\":\"15.00\"},\"transaction_fee\":{\"value\":\"0.80\"},\"create_time\":\"%s\"}"
                .formatted(saleId, s.paypalSubscriptionId(), paidAt);
        java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var hook = pool.submit(() -> { start.await(); return webhook("PAYMENT.SALE.COMPLETED", resource).getResponse().getStatus(); });
            var sweep = pool.submit(() -> { start.await(); return sales.recover(s.paypalSubscriptionId()); });
            assertThat(hook.get(30, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(sweep.get(30, java.util.concurrent.TimeUnit.SECONDS)).isBetween(0, 1);
        } finally {
            pool.shutdownNow();
        }

        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE paypal_sale_id = '" + saleId + "'")).isEqualTo(1);
        assertThat(superuserCount("SELECT count(*) FROM ledger_entry l JOIN billing_payment p ON p.id = l.payment_id WHERE p.paypal_sale_id = '"
                + saleId + "' AND l.kind = 'SALE'")).isEqualTo(1);
        assertThat(sales.recover(s.paypalSubscriptionId())).isZero();   // ya consta: otra pasada no hace nada
    }

    @Test
    void aLateChargeOrARowExpiredLongAgoIsNeverReopened() {
        MemberSub late = activeMember("keep15");
        periodEndsNow(late);
        lifecycle.cancelByMember(t.tenantId(), late.userId(), null);
        lifecycle.expireIfDue(reload(late), GRACE);
        String lateSale = "SALE-K-" + UUID.randomUUID();
        FakePayPal.get().registerSale(lateSale, "15.00");
        assertThat(lifecycle.recordSale(late, new PayPalSubscriptionHandler.Sale(lateSale, 1500, Instant.now().plusSeconds(1), null)))
                .isEqualTo(MemberSubscriptionService.LATE_CHARGE);
        assertThat(reload(late).status()).isEqualTo(SubscriptionStatus.EXPIRED);

        MemberSub old = activeMember("keep16");
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '40 days' WHERE id = '" + old.id() + "'");
        lifecycle.cancelByMember(t.tenantId(), old.userId(), null);
        lifecycle.expireIfDue(reload(old), GRACE);
        assertThat(reload(old).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        lifecycle.recordSale(old, new PayPalSubscriptionHandler.Sale("SALE-K-" + UUID.randomUUID(), 1500,
                reload(old).cancellation().requestedAt().minusSeconds(60), null));
        assertThat(reload(old).status()).isEqualTo(SubscriptionStatus.EXPIRED);   // el periodo que pagaría ya terminó
    }

    // ------------------------------------------------------------------ ronda de correcciones 1

    /** Important: con un reembolso de la institución y PayPal sin cancelar la sucesora, la sucesora (sin empezar) no da acceso gratis. */
    @Test
    void anAdminRefundEndsAccessEvenIfPayPalFailsToCancelTheSuccessor() {
        Member m = member("keep17");
        String saleId = "SALE-K-" + UUID.randomUUID();
        FakePayPal.get().registerSale(saleId, "15.00");
        lifecycle.recordSale(m.sub(), new PayPalSubscriptionHandler.Sale(saleId, 1500, Instant.now(), null));
        MemberSub succ = keptAndApproved(m);
        MemberSub pred = reload(m.sub());
        ledger.recordAdjustment(t.tenantId(), 10_000, "saldo de prueba");
        FakePayPal.get().failCancellation(true);

        MvcTestResult r = api.post(admin, "/api/tenant/membership/members/" + pred.userId() + "/cancel", "{\"refundLastPayment\":true}");

        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.refund")).isEqualTo("DONE");
        assertThat(reload(pred).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(reload(succ).status()).isEqualTo(SubscriptionStatus.ACTIVE);   // baja pendiente en PayPal
        assertThat(reload(succ).cancellation().pending()).isTrue();
        assertThat(active(pred.userId())).isFalse();
        FakePayPal.get().failCancellation(false);
        lifecycle.retryPendingCancels();
        assertThat(reload(succ).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(active(pred.userId())).isFalse();
    }

    /** Sin hueco: en el instante del relevo la cancelada (hasta su fin) y la sucesora (desde su inicio) están en vigor. */
    @Test
    void atTheExactHandOverInstantBothAreInForceAndAfterItTheSuccessorAloneCovers() {
        Member m = member("keep18");
        MemberSub succ = keptAndApproved(m);
        MemberSub pred = reload(m.sub());
        Instant e = pred.currentPeriodEnd();
        assertThat(succ.currentPeriodStart()).isEqualTo(e);
        assertThat(MemberSubscriptionService.inForce(pred, e, GRACE)).isTrue();
        assertThat(MemberSubscriptionService.inForce(succ, e, GRACE)).isTrue();
        assertThat(MemberSubscriptionService.inForce(succ, e.minusSeconds(1), GRACE)).isFalse();   // antes, la cubre la cancelada
        assertThat(MemberSubscriptionService.inForce(succ, e.plus(GRACE), GRACE)).isTrue();

        // la cancelada acaba de vencer y la venta de la sucesora aún no llegó
        superuser("UPDATE member_subscription SET current_period_start = now() - interval '1 second', current_period_end = now() - interval '1 second'"
                + " WHERE id IN ('" + pred.id() + "','" + succ.id() + "')");
        assertThat(lifecycle.expireIfDue(reload(pred), GRACE).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(active(pred.userId())).isTrue();
        assertThat(reload(succ).status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    /** Minor 3: con la baja de la sucesora pendiente en PayPal no se ofrece mantener ni se crea una sucesora de la sucesora. */
    @Test
    void thereIsNoKeepWhileTheSuccessorsOwnCancelIsPending() {
        Member m = member("keep19");
        MemberSub succ = keptAndApproved(m);
        FakePayPal.get().failCancellation(true);
        assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();
        assertThat(reload(succ).cancellation().pending()).isTrue();

        assertThat(TenantApi.<Boolean>json(me(m), "$.subscription.keepAvailable")).isFalse();
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("BILLING_STATE");
        assertThat(memberSubs.successorOf(succ.id())).isEmpty();
        assertThat(successorOf(m.sub()).id()).isEqualTo(succ.id());
    }

    /** Minor 4: si PayPal no deja leer la sucesora PENDING, cancelar nunca responde 502 (la retira el repaso después). */
    @Test
    void cancellingNeverAnswers502WhenThePendingSuccessorCannotBeRead() {
        Member m = member("keep20");
        assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatusOk();
        MemberSub succ = successorOf(m.sub());
        FakePayPal.get().failSubscriptionReads(true);
        try {
            assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();
            assertThat(api.post(admin, "/api/tenant/membership/members/" + succ.userId() + "/cancel", "{\"refundLastPayment\":false}")).hasStatusOk();
        } finally {
            FakePayPal.get().failSubscriptionReads(false);
        }
        assertThat(reload(succ).status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(reload(m.sub()).cancelAtPeriodEnd()).isTrue();
    }

    /** Minor 5: sin próximo cobro en la aprobación, la sucesora termina su primer periodo en su inicio (sin un mes sin cobrar en vigor). */
    @Test
    void anApprovedSuccessorWithoutNextBillingTimeEndsAtItsStart() {
        Member m = member("keep21");
        assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatusOk();
        MemberSub succ = successorOf(m.sub());
        FakePayPal.get().omitNextBillingTime(true);
        try {
            FakePayPal.get().activate(succ.paypalSubscriptionId());
            assertThat(join.afterReturn(t.tenantId(), succ.id())).isEqualTo(SubscriptionStatus.ACTIVE);
        } finally {
            FakePayPal.get().omitNextBillingTime(false);
        }
        MemberSub a = reload(succ);
        assertThat(a.currentPeriodStart()).isEqualTo(reload(m.sub()).currentPeriodEnd());
        assertThat(a.currentPeriodEnd()).isEqualTo(a.currentPeriodStart());
    }

    // ------------------------------------------------------------------ ronda de correcciones 2

    /**
     * Una sucesora nunca recibe un periodo que no se le cobró: hasta su primera venta su fin es su inicio, por muchas conciliaciones
     * que haya y venga o no el próximo cobro de PayPal (también pasado el inicio). Solo una venta registrada la alarga.
     */
    @Test
    void untilItsFirstSaleASuccessorsEndStaysAtItsStartWhateverTheReconciles() {
        Member m = member("keep22");
        assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatusOk();
        MemberSub succ = successorOf(m.sub());
        FakePayPal.get().omitNextBillingTime(true);
        try {
            FakePayPal.get().activate(succ.paypalSubscriptionId());
            join.afterReturn(t.tenantId(), succ.id());
            Instant start = reload(succ).currentPeriodStart();
            lifecycle.reconcile(succ);
            lifecycle.reconcile(succ);
            lifecycle.sweep();
            assertThat(reload(succ).currentPeriodStart()).isEqualTo(start);
            assertThat(reload(succ).currentPeriodEnd()).isEqualTo(start);

            // pasado el inicio y sin venta aún: tampoco
            // Microseconds, like the column: a Linux JDK reads the clock in nanoseconds and the compare-after-reload would fail by the rest.
        Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(60);
            superuser("UPDATE member_subscription SET current_period_end = '" + at + "' WHERE id = '" + m.sub().id() + "'");
            superuser("UPDATE member_subscription SET current_period_start = '" + at + "', current_period_end = '" + at + "' WHERE id = '" + succ.id() + "'");
            lifecycle.reconcile(succ);
            lifecycle.sweep();
            assertThat(reload(succ).currentPeriodEnd()).isEqualTo(at);
            assertThat(active(succ.userId())).isTrue();   // sin baja: en vigor hasta su fin más la gracia

            // la primera venta registrada sí la alarga
            lifecycle.recordSale(succ, new PayPalSubscriptionHandler.Sale("SALE-K-" + UUID.randomUUID(), 1500, Instant.now(), null));
            assertThat(reload(succ).currentPeriodEnd()).isAfter(Instant.now().plus(Duration.ofDays(27)));
        } finally {
            FakePayPal.get().omitNextBillingTime(false);
        }
    }

    /** Además, con el próximo cobro informado (= inicio) y la conciliación de cada pasada, el fin sigue en el inicio. */
    @Test
    void anUnchargedSuccessorReconciledByTheSweepKeepsItsEndAtItsStart() {
        Member m = member("keep23");
        MemberSub succ = keptAndApproved(m);
        Instant start = succ.currentPeriodStart();
        // Microseconds, like the column: a Linux JDK reads the clock in nanoseconds and the compare-after-reload would fail by the rest.
        Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(60);
        superuser("UPDATE member_subscription SET current_period_end = '" + at + "' WHERE id = '" + m.sub().id() + "'");
        superuser("UPDATE member_subscription SET current_period_start = '" + at + "', current_period_end = '" + at + "' WHERE id = '" + succ.id() + "'");
        FakePayPal.get().started(succ.paypalSubscriptionId(), at);   // PayPal informa el próximo cobro a un mes: aún no cobró

        lifecycle.reconcile(succ);

        assertThat(start).isAfter(at);
        assertThat(reload(succ).currentPeriodEnd()).isEqualTo(at);
    }

    /**
     * PayPal devuelve un inicio un segundo posterior al fin de la cancelada: el inicio local de la sucesora es el fin de la cancelada,
     * así que en ningún instante del relevo falta una fila en vigor y no se suspende ninguna matrícula.
     */
    @Test
    void aStartEchoedLaterByPayPalLeavesNoInstantWithoutAccess() {
        course("KEEP-C", true);
        Member m = member("keep24");
        UUID userId = m.sub().userId();
        assertThat(api.post(m.token(), CANCEL, "{}")).hasStatusOk();
        assertThat(api.post(m.token(), KEEP, "{}")).hasStatusOk();
        MemberSub pred = reload(m.sub());
        Instant e = pred.currentPeriodEnd();
        MemberSub succ = successorOf(pred);
        FakePayPal.get().started(succ.paypalSubscriptionId(), e.plusSeconds(1));
        FakePayPal.get().activate(succ.paypalSubscriptionId());   // próximo cobro = inicio devuelto (e + 1 s)

        assertThat(join.afterReturn(t.tenantId(), succ.id())).isEqualTo(SubscriptionStatus.ACTIVE);
        lifecycle.reconcile(succ);
        lifecycle.sweep();

        MemberSub s = reload(succ);
        assertThat(s.currentPeriodStart()).isEqualTo(e);
        assertThat(s.currentPeriodEnd()).isEqualTo(e);
        MemberSub p = reload(pred);
        for (long ms : new long[] {-1000, 0, 1, 500, 999, 1000, 1001, 60_000}) {
            Instant at = e.plusMillis(ms);
            assertThat(MemberSubscriptionService.inForce(p, at, GRACE) || MemberSubscriptionService.inForce(s, at, GRACE)).as("en vigor en e%+d ms", ms).isTrue();
        }
        assertThat(membershipEnrollments(userId, "ACTIVE")).isEqualTo(1);
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isZero();
    }
}
