package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionService;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * La plataforma suspende una institución (spec §4.5): en el mismo acto se cancela en PayPal su plan y se registra la baja de las
 * membresías de sus miembros con origen TENANT_SUSPENDED, cada miembro recibe su aviso y el tic de 10 minutos pide las bajas a PayPal
 * (500 por pasada). Nada se cierra: si la institución se reactiva antes del fin del periodo, sus miembros vuelven a ser vigentes sin
 * tocar nada, y ningún cobro se reanuda.
 */
class TenantSuspensionCancelsBillingTest extends MembershipTestSupport {

    private static final Logger log = LoggerFactory.getLogger(TenantSuspensionCancelsBillingTest.class);
    private static final String NOTICE = "membership.cancelled-by-tenant-suspension";

    @Autowired SubscriptionService plansService;
    @Autowired Memberships memberships;
    @Autowired MemberSubscriptionService memberService;
    @Autowired TenantLookup tenantLookup;

    /**
     * Los dos reintentos de bajas llamados directamente, como el repaso ({@link #sweep}): {@code BillingReconciler.retryCancels()} y
     * {@code tick()} omiten la pasada en silencio si el tic programado tiene el candado compartido, y eso volvía intermitentes estas pruebas.
     */
    private void retryCancels() {
        plansService.retryPendingCancels();
        memberService.retryPendingCancels();
    }

    /** El barrido de membresías del repaso, llamado directamente (ver {@link #retryCancels}). */
    private void sweep() { memberService.sweep(); }

    /** El catálogo es global: el checkout crea planes de PayPal perezosos; se deja como lo sembró V42. */
    @AfterEach
    void restoreCatalog() { superuser("UPDATE billing_plan SET paypal_plan_monthly_id = NULL, paypal_plan_annual_id = NULL"); }

    @BeforeEach
    void openPaidOffer() {
        community();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", null);
    }

    /** Plan Básico de PayPal aprobado y vigente (sustituye al plan Comunidad manual: la venta sigue permitida). */
    private UUID payPalPlan() {
        revokePlans(t.tenantId());
        UUID id = plansService.checkout(t.tenantId(), t.adminUserId(), "BASIC", SubscriptionPeriod.MONTHLY).subscriptionId();
        FakePayPal.get().activate(plan(id).paypalSubscriptionId());
        assertThat(plansService.reconcile(plan(id)).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        return id;
    }

    private Sub plan(UUID id) { return subs.byId(id).orElseThrow(); }

    private MemberSub reload(MemberSub s) { return memberSubs.byId(s.id()).orElseThrow(); }

    private String paypalStatus(String paypalId) { return FakePayPal.get().subscription(paypalId).orElseThrow().status(); }

    private long cancelCalls(MemberSub s) { return FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + s.paypalSubscriptionId() + "/cancel"); }

    private void suspend() { assertThat(platformPost("/api/platform/tenants/" + t.tenantId() + "/suspend", "{}").getResponse().getStatus()).isEqualTo(200); }

    private void reactivate() { assertThat(platformPost("/api/platform/tenants/" + t.tenantId() + "/activate", "{}").getResponse().getStatus()).isEqualTo(200); }

    private long pendingForTenant() {
        return superuserCount("SELECT count(*) FROM member_subscription WHERE tenant_id = '" + t.tenantId() + "' AND cancel_requested_at IS NOT NULL"
                + " AND cancel_confirmed_at IS NULL");
    }

    @Test
    void suspendingCancelsThePlanAtOnceAndMarksEveryMembershipThatTheTickThenCancelsAtPayPal() {
        UUID planId = payPalPlan();
        List<MemberSub> members = List.of(activeMember("tsus1"), activeMember("tsus2"), activeMember("tsus3"));
        MemberSub checkout = pendingPaid("tsus4");   // checkout sin aprobar: no se marca, el barrido lo cierra como hoy
        mails.clear();

        suspend();

        Sub p = plan(planId);
        assertThat(p.cancellation().origin()).isEqualTo(CancelOrigin.TENANT_SUSPENDED);
        assertThat(paypalStatus(p.paypalSubscriptionId())).isEqualTo("CANCELLED");
        for (MemberSub m : members) {
            MemberSub cur = reload(m);
            assertThat(cur.cancellation().origin()).isEqualTo(CancelOrigin.TENANT_SUSPENDED);
            assertThat(cur.cancellation().pending()).isTrue();
            assertThat(cur.cancellation().reasonCode()).isNull();
            assertThat(cur.cancellation().actor()).isNull();
            assertThat(cur.cancelAtPeriodEnd()).isTrue();
            assertThat(cur.status()).isEqualTo(SubscriptionStatus.ACTIVE);   // conserva su periodo
            assertThat(cancelCalls(m)).isZero();   // la petición HTTP de suspender no llama a PayPal por los miembros
        }
        assertThat(reload(checkout).cancellation()).isNull();
        assertThat(notices(NOTICE)).isEqualTo(3);
        assertThat(mails.sent()).extracting(m -> m.to()).containsExactlyInAnyOrder("tsus1@x.test", "tsus2@x.test", "tsus3@x.test");

        retryCancels();

        for (MemberSub m : members) {
            assertThat(reload(m).cancellation().pending()).isFalse();
            assertThat(reload(m).status()).isEqualTo(SubscriptionStatus.ACTIVE);   // nunca CANCELLED: el periodo pagado se conserva
            assertThat(paypalStatus(m.paypalSubscriptionId())).isEqualTo("CANCELLED");
        }
        assertThat(notices(NOTICE)).isEqualTo(3);   // el reintento no repite el aviso

        sweep();   // el barrido cierra el checkout sin aprobar y no toca las marcadas
        assertThat(reload(checkout).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        for (MemberSub m : members) {
            assertThat(reload(m).status()).isEqualTo(SubscriptionStatus.ACTIVE);
            assertThat(cancelCalls(m)).isEqualTo(1);
        }
        assertThat(notices(NOTICE)).isEqualTo(3);
    }

    @Test
    void aCancellationPayPalRefusesStaysPendingAndTheNextTickConfirmsIt() {
        MemberSub a = activeMember("tsus5");
        MemberSub b = activeMember("tsus6");
        FakePayPal.get().refuseCancellation(b.paypalSubscriptionId());

        suspend();
        retryCancels();

        assertThat(reload(a).cancellation().pending()).isFalse();
        assertThat(reload(b).cancellation().pending()).isTrue();
        assertThat(paypalStatus(b.paypalSubscriptionId())).isEqualTo("ACTIVE");
        assertThat(reload(b).status()).isEqualTo(SubscriptionStatus.ACTIVE);

        FakePayPal.get().acceptCancellation(b.paypalSubscriptionId());
        retryCancels();

        assertThat(reload(b).cancellation().pending()).isFalse();
        assertThat(paypalStatus(b.paypalSubscriptionId())).isEqualTo("CANCELLED");
        assertThat(reload(b).cancellation().origin()).isEqualTo(CancelOrigin.TENANT_SUSPENDED);
    }

    @Test
    void reactivatingWithinThePeriodRestoresTheMembersWithoutAnyWriteAndNothingChargesAgain() {
        UUID planId = payPalPlan();
        List<MemberSub> members = List.of(activeMember("tsus7"), activeMember("tsus8"));
        suspend();
        retryCancels();
        List<Instant> updatedAt = members.stream().map(m -> reload(m).updatedAt()).toList();
        long paypalPosts = FakePayPal.get().count("POST", "/");

        reactivate();

        for (int i = 0; i < members.size(); i++) {
            MemberSub cur = reload(members.get(i));
            assertThat(memberships.isActiveMember(t.tenantId(), cur.userId())).isTrue();
            assertThat(cur.updatedAt()).isEqualTo(updatedAt.get(i));   // ninguna escritura al reactivar
            assertThat(cur.cancelAtPeriodEnd()).isTrue();
            assertThat(paypalStatus(cur.paypalSubscriptionId())).isEqualTo("CANCELLED");
        }
        assertThat(plan(planId).cancellation().origin()).isEqualTo(CancelOrigin.TENANT_SUSPENDED);
        assertThat(paypalStatus(plan(planId).paypalSubscriptionId())).isEqualTo("CANCELLED");
        assertThat(FakePayPal.get().count("POST", "/")).isEqualTo(paypalPosts);   // reactivar no crea ni reanuda cobros
    }

    @Test
    void sixHundredMembershipsAreAllCancelledAtPayPalInTwoTicks() {
        List<UUID> ids = new ArrayList<>();
        Instant now = Instant.now();
        for (int i = 0; i < 600; i++) {
            String paypalId = "I-BULK-" + UUID.randomUUID();
            FakePayPal.get().seedActive(paypalId);
            MemberSub s = new MemberSub(UUID.randomUUID(), t.tenantId(), UUID.randomUUID(), 1500, SubscriptionStatus.ACTIVE, MemberSource.PAYPAL,
                    paypalId, "P-SEEDED", now, now.plusSeconds(30L * 86_400), false, null, now, now);
            memberSubs.insert(s);
            ids.add(s.id());
        }

        long started = System.nanoTime();
        suspend();
        log.info("Suspender una institución con 600 membresías tardó {} ms", (System.nanoTime() - started) / 1_000_000);

        assertThat(pendingForTenant()).isEqualTo(600);
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions/I-BULK-")).isZero();

        retryCancels();
        // Evidence for the next failure on CI (99 instead of 100 was seen there twice and never locally or in a Linux container): how many
        // cancellations this pass sent and how many pending ones other institutions had, since the limit of a pass is global.
        assertThat(pendingForTenant())
                .as("pending after pass 1; PayPal cancels sent: %d; pending of other tenants: %d", FakePayPal.get().count("POST", "/v1/billing/subscriptions/I-BULK-"),
                        superuserCount("SELECT count(*) FROM member_subscription WHERE tenant_id <> '" + t.tenantId() + "' AND cancel_requested_at IS NOT NULL AND cancel_confirmed_at IS NULL"))
                .isEqualTo(100);

        retryCancels();
        assertThat(pendingForTenant()).isZero();
        assertThat(ids).allSatisfy(id -> {
            MemberSub s = memberSubs.byId(id).orElseThrow();
            assertThat(s.status()).isEqualTo(SubscriptionStatus.ACTIVE);
            assertThat(s.cancellation().origin()).isEqualTo(CancelOrigin.TENANT_SUSPENDED);
            assertThat(paypalStatus(s.paypalSubscriptionId())).isEqualTo("CANCELLED");
        });
    }

    @Test
    void theSweepRecordsTheSameCancellationWhenTheSuspensionEventWasLost() {
        MemberSub s = activeMember("tsus9");
        superuser("UPDATE tenant SET status = 'SUSPENDED' WHERE id = '" + t.tenantId() + "'");   // sin pasar por setStatus: no hay evento
        tenantLookup.evict(t.tenantId());

        sweep();

        MemberSub cur = reload(s);
        assertThat(cur.cancellation().origin()).isEqualTo(CancelOrigin.TENANT_SUSPENDED);
        assertThat(cur.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(paypalStatus(s.paypalSubscriptionId())).isEqualTo("CANCELLED");
        assertThat(notices(NOTICE)).isEqualTo(1);

        sweep();   // una segunda pasada no repite nada
        assertThat(cancelCalls(s)).isEqualTo(1);
        assertThat(notices(NOTICE)).isEqualTo(1);
    }
}
