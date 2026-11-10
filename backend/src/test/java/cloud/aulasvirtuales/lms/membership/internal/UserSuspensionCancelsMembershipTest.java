package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Suspender a un usuario corta su cobro (spec §4.4): el evento lo publica {@code UserAccounts.update} tras el commit, sea quien sea el
 * llamador, y membresías pide la baja con origen USER_SUSPENDED. Levantar la suspensión no la deshace.
 *
 * <p>El aviso {@code membership.cancelled-by-suspension} declara que también llega a cuentas suspendidas (la cuenta ya lo está cuando
 * sale el aviso).
 */
class UserSuspensionCancelsMembershipTest extends MembershipTestSupport {

    @Autowired Memberships memberships;

    @BeforeEach
    void openPaidOffer() {
        community();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", null);
    }

    private MemberSub reload(MemberSub s) { return memberSubs.byId(s.id()).orElseThrow(); }

    private void setStatus(MemberSub s, String status) {
        assertThat(api.patch(admin, "/api/tenant/users/" + s.userId(), "{\"status\":\"" + status + "\"}")).hasStatusOk();
    }

    private String paypalStatus(MemberSub s) { return FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status(); }

    private long cancelCalls(MemberSub s) { return FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + s.paypalSubscriptionId() + "/cancel"); }

    @Test
    void suspendingByTheApiCancelsTheChargeAndNotifiesTheMember() {
        MemberSub s = activeMember("suspa1");
        mails.clear();   // sin el correo de bienvenida del alta

        setStatus(s, "SUSPENDED");

        assertThat(paypalStatus(s)).isEqualTo("CANCELLED");
        MemberSub cur = reload(s);
        assertThat(cur.cancellation().origin()).isEqualTo(CancelOrigin.USER_SUSPENDED);
        assertThat(cur.cancellation().pending()).isFalse();
        assertThat(cur.cancelAtPeriodEnd()).isTrue();
        assertThat(cur.status()).isEqualTo(SubscriptionStatus.ACTIVE);   // lo pagado sigue hasta su fin
        assertThat(notices("membership.cancelled-by-suspension")).isEqualTo(1);   // el tipo llega también a cuentas suspendidas
        assertThat(notices("membership.cancelled")).isZero();
        assertThat(mails.sent()).extracting(m -> m.to()).containsExactly("suspa1@x.test");
        assertThat(mails.sent().get(0).subject()).contains("cancel");
    }

    @Test
    void whenPayPalFailsTheSuspensionStandsTheCancelIsPendingAndTheTickConfirmsIt() {
        MemberSub s = activeMember("suspa2");
        FakePayPal.get().failCancellation(true);

        setStatus(s, "SUSPENDED");

        assertThat(reload(s).cancellation().origin()).isEqualTo(CancelOrigin.USER_SUSPENDED);
        assertThat(reload(s).cancellation().pending()).isTrue();
        assertThat(paypalStatus(s)).isEqualTo("ACTIVE");

        FakePayPal.get().failCancellation(false);
        lifecycle.retryPendingCancels();

        assertThat(paypalStatus(s)).isEqualTo("CANCELLED");
        assertThat(reload(s).cancellation().pending()).isFalse();
        assertThat(notices("membership.cancelled-by-suspension")).isEqualTo(1);   // se avisó al registrar la baja; el reintento no repite
    }

    @Test
    void liftingTheSuspensionDoesNothing() {
        MemberSub s = activeMember("suspa3");
        setStatus(s, "SUSPENDED");
        long calls = cancelCalls(s);

        setStatus(s, "ACTIVE");

        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();
        assertThat(cancelCalls(s)).isEqualTo(calls);
        assertThat(reload(s).cancelAtPeriodEnd()).isTrue();
        assertThat(reload(s).cancellation().origin()).isEqualTo(CancelOrigin.USER_SUSPENDED);
        assertThat(paypalStatus(s)).isEqualTo("CANCELLED");
        assertThat(notices("membership.cancelled-by-suspension")).isEqualTo(1);   // levantar la suspensión no avisa de nuevo
    }

    @Test
    void activatingAPublicSignUpAccountDoesNotCancelAnything() {
        MemberSub s = activeMember("suspa4");   // la conciliación pasa la cuenta PENDING a ACTIVE con accounts.update

        assertThat(reload(s).cancellation()).isNull();
        assertThat(reload(s).cancelAtPeriodEnd()).isFalse();
        assertThat(paypalStatus(s)).isEqualTo("ACTIVE");
        assertThat(cancelCalls(s)).isZero();
        assertThat(notices("membership.cancelled-by-suspension")).isZero();
    }

    @Test
    void theSweepCancelsTheChargeOfASuspendedUserWhoseEventWasLost() {
        MemberSub s = activeMember("suspa5");
        superuser("UPDATE app_user SET status = 'SUSPENDED' WHERE id = '" + s.userId() + "'");   // sin pasar por update: el evento no existe
        assertThat(reload(s).cancellation()).isNull();

        lifecycle.sweep();

        assertThat(paypalStatus(s)).isEqualTo("CANCELLED");
        assertThat(reload(s).cancellation().origin()).isEqualTo(CancelOrigin.USER_SUSPENDED);

        lifecycle.sweep();   // una segunda pasada no repite nada
        assertThat(cancelCalls(s)).isEqualTo(1);
        assertThat(notices("membership.cancelled-by-suspension")).isEqualTo(1);   // el barrido también avisa, una sola vez
    }

    @Test
    void aPendingCheckoutOfASuspendedUserIsClosedNotLeftOpen() {
        MemberSub s = pendingPaid("suspa6");

        setStatus(s, "SUSPENDED");

        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(cancelCalls(s)).isZero();
        assertThat(notices("membership.cancelled-by-suspension")).isZero();
    }
}
