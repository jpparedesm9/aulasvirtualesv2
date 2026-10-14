package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class MembershipStoresTest extends MembershipTestSupport {

    @Test
    void memberSubscriptionsRoundTripAndAUserHasAtMostOneOpen() {
        MemberSub p = MemberSub.pending(t.tenantId(), t.adminUserId(), 1500, MemberSource.PAYPAL);
        memberSubs.insert(p);
        memberSubs.attachPayPal(p.id(), "I-store-1", "P-store-1");
        MemberSub read = memberSubs.byPayPalId("I-store-1").orElseThrow();
        assertThat(read.id()).isEqualTo(p.id());
        assertThat(read.paypalPlanId()).isEqualTo("P-store-1");
        assertThat(memberSubs.openOf(t.tenantId(), t.adminUserId())).map(MemberSub::id).contains(p.id());
        assertThatThrownBy(() -> memberSubs.insert(MemberSub.pending(t.tenantId(), t.adminUserId(), 1500, MemberSource.FREE)))
                .isInstanceOf(DataIntegrityViolationException.class);
        Instant end = Instant.now().plusSeconds(3600);
        memberSubs.update(read.with(SubscriptionStatus.CANCELLED, null, end, true));
        assertThat(memberSubs.openOf(t.tenantId(), t.adminUserId())).isEmpty();
        assertThat(memberSubs.latestOf(t.tenantId(), t.adminUserId())).map(MemberSub::status).contains(SubscriptionStatus.CANCELLED);
        assertThat(memberSubs.createdLastHour(t.tenantId())).isEqualTo(1);
    }

    @Test
    void theOfferKeepsItsPayPalPlanOnlyWhileThePriceDoesNotChange() {
        assertThat(offers.get(t.tenantId()).enabled()).isFalse();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", "Todos los cursos");
        assertThat(offers.setPayPalPlan(t.tenantId(), 1500, "P-1")).isTrue();
        assertThat(offers.setPayPalPlan(t.tenantId(), 2000, "P-2")).isFalse();   // condicionado al precio vigente
        offers.upsert(t.tenantId(), false, 1500, "Comunidad", "Todos los cursos");
        assertThat(offers.get(t.tenantId()).paypalPlanId()).isEqualTo("P-1");
        offers.upsert(t.tenantId(), true, 2500, "Comunidad", null);
        MembershipOfferStore.Offer o = offers.get(t.tenantId());
        assertThat(o.paypalPlanId()).isNull();
        assertThat(o.paypalPlanPrice()).isNull();
        assertThat(o.benefits()).isNull();
    }

    @Test
    void mrrCountsOnlyRenewingPaidMembers() {
        String other = api.createUser(admin, "mrr1");
        memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        UUID flagged = memberRow(UUID.fromString(other), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 900);
        MemberSub f = memberSubs.byId(flagged).orElseThrow();
        memberSubs.update(f.with(f.status(), f.currentPeriodStart(), f.currentPeriodEnd(), true));
        assertThat(memberSubs.mrrCents(t.tenantId())).isEqualTo(1500);
        assertThat(memberSubs.count(t.tenantId(), null)).isEqualTo(2);
        assertThat(memberSubs.page(t.tenantId(), SubscriptionStatus.ACTIVE, 0, 10)).hasSize(2);
        assertThat(memberSubs.activeOrPastDue(t.tenantId())).hasSize(2);
    }
}
