package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Endpoints de la institución para cancelar el cobro de un miembro: vista previa, motivos de bloqueo del reembolso y permisos. */
class MemberCancellationApiTest extends MembershipTestSupport {

    @Autowired MembershipPayments payments;
    @Autowired LedgerService ledger;

    @BeforeEach
    void openPaidOffer() {
        community();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", null);
    }

    private MemberSub reload(MemberSub s) { return memberSubs.byId(s.id()).orElseThrow(); }

    private MembershipPayments.LastSale sold(MemberSub s) {
        String saleId = "SALE-AA-" + UUID.randomUUID();
        lifecycle.recordSale(s, new PayPalSubscriptionHandler.Sale(saleId, 1500, Instant.now(), null));
        return payments.lastSale(s.id()).orElseThrow();
    }

    private String preview(UUID userId) { return "/api/tenant/membership/members/" + userId + "/cancel-preview"; }

    private String cancel(UUID userId) { return "/api/tenant/membership/members/" + userId + "/cancel"; }

    /** El POST con reembolso no permitido: 409 con el motivo y sin cancelar nada. */
    private void refusedWith(MemberSub s, String reason) {
        MvcTestResult p = api.get(admin, preview(s.userId()));
        assertThat(p.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Boolean>json(p, "$.refundable")).isFalse();
        assertThat(TenantApi.<String>json(p, "$.refundBlocked")).isEqualTo(reason);

        MvcTestResult r = api.post(admin, cancel(s.userId()), "{\"refundLastPayment\":true,\"note\":\"x\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(r, "$.reason")).isEqualTo(reason);
        assertThat(reload(s).cancellation()).isNull();
        assertThat(reload(s).cancelAtPeriodEnd()).isFalse();
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("ACTIVE");
    }

    @Test
    void thePreviewShowsTheExactDebitAndTheCancelAnswersMemberAndRefund() {
        MemberSub s = activeMember("socioaa1");
        sold(s);
        ledger.recordAdjustment(t.tenantId(), 10_000, "saldo de prueba");

        MvcTestResult p = api.get(admin, preview(s.userId()));
        assertThat(p.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Boolean>json(p, "$.cancellable")).isTrue();
        assertThat(TenantApi.<String>json(p, "$.periodEnd")).isNotNull();
        assertThat(TenantApi.<Boolean>json(p, "$.refundable")).isTrue();
        assertThat(TenantApi.<Integer>json(p, "$.refundDebitCents")).isEqualTo(1350);
        assertThat(TenantApi.<Object>json(p, "$.refundBlocked")).isNull();

        MvcTestResult r = api.post(admin, cancel(s.userId()), "{\"refundLastPayment\":true,\"note\":\"  por correo  \"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.refund")).isEqualTo("DONE");
        assertThat(TenantApi.<String>json(r, "$.member.subscriptionId")).isEqualTo(s.id().toString());
        assertThat(TenantApi.<String>json(r, "$.member.status")).isEqualTo("EXPIRED");
        assertThat(TenantApi.<String>json(r, "$.member.cancelOrigin")).isEqualTo("ADMIN");
        assertThat(reload(s).cancellation().note()).isEqualTo("por correo");

        MvcTestResult again = api.get(admin, preview(s.userId()));
        assertThat(again.getResponse().getStatus()).isEqualTo(404);   // ya no tiene suscripción abierta
    }

    @Test
    void withoutRefundTheCancelKeepsAccessAndThePreviewSaysItIsNoLongerCancellable() {
        MemberSub s = activeMember("socioaa2");
        sold(s);
        MvcTestResult r = api.post(admin, cancel(s.userId()), "{\"refundLastPayment\":false}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.refund")).isEqualTo("NONE");
        assertThat(TenantApi.<String>json(r, "$.member.status")).isEqualTo("ACTIVE");
        assertThat(TenantApi.<Boolean>json(r, "$.member.cancelAtPeriodEnd")).isTrue();
        assertThat(reload(s).cancellation().note()).isNull();
        assertThat(TenantApi.<Boolean>json(api.get(admin, preview(s.userId())), "$.cancellable")).isFalse();
    }

    @Test
    void aNoteLongerThan500CharactersIsRejectedBeforeCancelling() {
        MemberSub s = activeMember("socioaa3");
        MvcTestResult r = api.post(admin, cancel(s.userId()), "{\"refundLastPayment\":false,\"note\":\"" + "x".repeat(501) + "\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(422);
        assertThat(reload(s).cancellation()).isNull();
    }

    /** Recién vendida, el saldo total es el neto (1239): no cubre los 1350 que debitaría el reembolso. */
    @Test
    void anInsufficientBalanceBlocksTheRefund() {
        MemberSub s = activeMember("socioaa4");
        sold(s);
        refusedWith(s, "INSUFFICIENT_BALANCE");
        assertThat(TenantApi.<Integer>json(api.get(admin, preview(s.userId())), "$.refundDebitCents")).isEqualTo(1350);
    }

    @Test
    void anEndedPeriodBlocksTheRefund() {
        MemberSub s = activeMember("socioaa5");
        sold(s);
        ledger.recordAdjustment(t.tenantId(), 10_000, "saldo de prueba");
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '1 day' WHERE id = '" + s.id() + "'");
        refusedWith(s, "PERIOD_ENDED");
    }

    /**
     * La venta del periodo en curso aún no llegó (webhook retrasado) pero un repaso ya movió el periodo: el último pago registrado es el
     * del mes anterior y no se puede reembolsar como si fuera el del periodo en curso.
     */
    @Test
    void theLastSaleOfAPreviousPeriodCannotBeRefundedWhenThePeriodAlreadyMoved() {
        MemberSub s = activeMember("socioaa9");
        lifecycle.recordSale(s, new PayPalSubscriptionHandler.Sale("SALE-AA-" + UUID.randomUUID(), 1500, Instant.now().minus(java.time.Duration.ofDays(31)), null));
        ledger.recordAdjustment(t.tenantId(), 10_000, "saldo de prueba");
        superuser("UPDATE member_subscription SET current_period_start = now() - interval '1 hour', current_period_end = now() + interval '29 days'"
                + " WHERE id = '" + s.id() + "'");
        refusedWith(s, "PERIOD_ENDED");
    }

    @Test
    void aPartlyRefundedPaymentBlocksTheRefund() {
        MemberSub s = activeMember("socioaa6");
        MembershipPayments.LastSale sale = sold(s);
        ledger.recordAdjustment(t.tenantId(), 10_000, "saldo de prueba");
        ledger.recordReversal(t.tenantId(), sale.paymentId(), LedgerService.REFUND, 100, "REF-PARCIAL-" + sale.paymentId(),
                new MembershipPayments.PaymentCharges(1500, 150));
        refusedWith(s, "ALREADY_REFUNDED");
        assertThat(FakePayPal.get().refundRequestIds(sale.paypalSaleId())).isEmpty();   // un reembolso parcial ajeno: ni se consulta a PayPal
    }

    @Test
    void aMemberWithoutPaymentsCannotBeRefunded() {
        MemberSub s = activeMember("socioaa7");
        refusedWith(s, "NO_PAYMENT");
        assertThat(TenantApi.<Object>json(api.get(admin, preview(s.userId())), "$.refundDebitCents")).isNull();
    }

    @Test
    void aMemberStillAwaitingApprovalOrWithoutMembershipCannotBeCancelled() {
        MemberSub pending = pendingPaid("socioaa8");
        assertThat(api.post(admin, cancel(pending.userId()), "{\"refundLastPayment\":false}").getResponse().getStatus()).isEqualTo(409);
        assertThat(memberSubs.byId(pending.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.PENDING);
        UUID nobody = UUID.randomUUID();
        assertThat(api.get(admin, preview(nobody)).getResponse().getStatus()).isEqualTo(404);
        assertThat(api.post(admin, cancel(nobody), "{\"refundLastPayment\":false}").getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void aFreeMembershipIsCancelledAtOnceWithoutRefund() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.FREE, 0);
        MvcTestResult r = api.post(admin, cancel(t.adminUserId()), "{\"refundLastPayment\":false}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(memberSubs.byId(sub).orElseThrow().status()).isEqualTo(SubscriptionStatus.EXPIRED);
    }

    @Test
    void withoutMembershipManageBothEndpointsAre403() {
        MemberSub s = activeMember("socioaa9");
        api.createUser(admin, "alumnoaa1");
        String student = api.login("alumnoaa1", "ClaveUser123");
        assertThat(api.get(student, preview(s.userId())).getResponse().getStatus()).isEqualTo(403);
        assertThat(api.post(student, cancel(s.userId()), "{\"refundLastPayment\":true}").getResponse().getStatus()).isEqualTo(403);
        assertThat(reload(s).cancellation()).isNull();
    }
}
