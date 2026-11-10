package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.Cancellation;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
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

    private static Cancellation request(Instant at) {
        return new Cancellation(at, CancelOrigin.SELF, "PRICE", "caro", UUID.randomUUID(), "nota", null);
    }

    private UUID paypalRow(UUID userId, SubscriptionStatus status, String paypalId) {
        UUID id = memberRow(userId, status, MemberSource.PAYPAL, 1500);
        if (paypalId != null) memberSubs.attachPayPal(id, paypalId, "P-x");
        return id;
    }

    @Test
    void requestCancelWritesOnceMarksThePeriodEndAndUpdateKeepsTheCancelColumns() {
        UUID id = paypalRow(t.adminUserId(), SubscriptionStatus.ACTIVE, "I-mc-" + UUID.randomUUID());
        assertThat(memberSubs.byId(id).orElseThrow().cancellation()).isNull();
        Cancellation first = request(Instant.now().truncatedTo(ChronoUnit.MILLIS));
        assertThat(memberSubs.requestCancel(id, first)).isTrue();
        assertThat(memberSubs.requestCancel(id, new Cancellation(Instant.now(), CancelOrigin.ADMIN, null, null, null, null, null))).isFalse();
        MemberSub read = memberSubs.byId(id).orElseThrow();
        assertThat(read.cancelAtPeriodEnd()).isTrue();
        assertThat(read.cancellation()).isEqualTo(first);
        // update(...) no pisa los campos de la baja aunque el registro leído antes no los llevara
        memberSubs.update(new MemberSub(id, read.tenantId(), read.userId(), read.priceCents(), SubscriptionStatus.PAST_DUE, read.source(), read.paypalSubscriptionId(),
                read.paypalPlanId(), read.currentPeriodStart(), read.currentPeriodEnd(), true, null, read.createdAt(), read.updatedAt()));
        assertThat(memberSubs.byId(id).orElseThrow().cancellation()).isEqualTo(first);
    }

    @Test
    void confirmCancelOnlyActsOnAPendingCancellation() {
        UUID id = paypalRow(t.adminUserId(), SubscriptionStatus.ACTIVE, "I-mcc-" + UUID.randomUUID());
        Instant at = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        memberSubs.confirmCancel(id, at);   // sin baja pedida: no cambia nada
        assertThat(memberSubs.byId(id).orElseThrow().cancellation()).isNull();
        memberSubs.requestCancel(id, request(at));
        memberSubs.confirmCancel(id, at.plusSeconds(5));
        memberSubs.confirmCancel(id, at.plusSeconds(99));   // ya confirmada: no cambia
        Cancellation c = memberSubs.byId(id).orElseThrow().cancellation();
        assertThat(c.confirmedAt()).isEqualTo(at.plusSeconds(5));
        assertThat(c.pending()).isFalse();
    }

    @Test
    void pendingCancelsReturnsOpenOrExpiredPayPalRowsWithAnIdAndAnUnconfirmedRequest() {
        UUID pending = paypalRow(t.adminUserId(), SubscriptionStatus.ACTIVE, "I-mp-" + UUID.randomUUID());
        UUID confirmed = paypalRow(UUID.fromString(api.createUser(admin, "pc1")), SubscriptionStatus.ACTIVE, "I-mpc-" + UUID.randomUUID());
        UUID terminal = paypalRow(UUID.fromString(api.createUser(admin, "pc2")), SubscriptionStatus.CANCELLED, "I-mpt-" + UUID.randomUUID());
        UUID noId = paypalRow(UUID.fromString(api.createUser(admin, "pc3")), SubscriptionStatus.PENDING, null);
        UUID notAsked = paypalRow(UUID.fromString(api.createUser(admin, "pc4")), SubscriptionStatus.ACTIVE, "I-mpn-" + UUID.randomUUID());
        UUID refunded = paypalRow(UUID.fromString(api.createUser(admin, "pc5")), SubscriptionStatus.EXPIRED, "I-mpe-" + UUID.randomUUID());   // vencida por un reembolso
        Instant now = Instant.now();
        memberSubs.requestCancel(pending, request(now));
        memberSubs.requestCancel(confirmed, request(now));
        memberSubs.confirmCancel(confirmed, now);
        memberSubs.requestCancel(terminal, request(now));
        memberSubs.requestCancel(noId, request(now));
        memberSubs.requestCancel(refunded, request(now));
        List<UUID> ids = memberSubs.pendingCancels(1000).stream().map(MemberSub::id).toList();
        assertThat(ids).contains(pending, refunded).doesNotContain(confirmed, terminal, noId, notAsked);
    }

    @Test
    void aMarkedRowAndItsSuccessorCoexistButAThirdUnmarkedOpenOneIsRejected() {
        UUID marked = paypalRow(t.adminUserId(), SubscriptionStatus.ACTIVE, "I-ms-" + UUID.randomUUID());
        Instant now = Instant.now().minusSeconds(10);
        memberSubs.requestCancel(marked, request(now));
        MemberSub successor = MemberSub.pending(t.tenantId(), t.adminUserId(), 1500, MemberSource.PAYPAL).succeeding(marked);
        memberSubs.insert(successor);
        assertThatThrownBy(() -> memberSubs.insert(MemberSub.pending(t.tenantId(), t.adminUserId(), 1500, MemberSource.PAYPAL)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(memberSubs.openAllOf(t.tenantId(), t.adminUserId())).map(MemberSub::id).containsExactly(marked, successor.id());
        assertThat(memberSubs.openOf(t.tenantId(), t.adminUserId())).map(MemberSub::id).contains(marked);
        assertThat(memberSubs.successorOf(marked)).map(MemberSub::id).contains(successor.id());
        assertThat(memberSubs.byId(successor.id()).orElseThrow().succeedsId()).isEqualTo(marked);
        assertThat(memberSubs.successorOf(successor.id())).isEmpty();
    }
}
