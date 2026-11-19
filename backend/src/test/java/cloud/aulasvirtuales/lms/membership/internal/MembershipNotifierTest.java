package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class MembershipNotifierTest extends MembershipTestSupport {

    @Autowired MembershipNotifier notifier;
    @Autowired Notifications notifications;
    @Autowired Permissions permissions;
    @Autowired TenantLookup tenantLookup;
    @Autowired UserAccounts accounts;

    private long noticesTo(String userId, String type) {
        return superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '%s' AND user_id = '%s' AND type = '%s'".formatted(t.tenantId(), userId, type));
    }

    @Test
    void memberNoticesGoToTheMemberAndInstitutionNoticesToTheAdmins() {
        String member = api.createUser(admin, "socio1");
        MemberSub s = memberSubs.byId(memberRow(UUID.fromString(member), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500)).orElseThrow();
        notifier.welcome(s);
        notifier.paymentFailed(s);
        notifier.expiring(s);
        notifier.cancelled(s);
        notifier.cancelledBySuspension(s);
        notifier.expired(s);
        notifier.memberJoined(s);
        notifier.memberLeft(s);
        notifier.refund(t.tenantId(), 1500);
        for (String type : new String[] {"membership.welcome", "membership.payment-failed", "membership.expiring", "membership.cancelled", "membership.cancelled-by-suspension", "membership.expired"}) {
            assertThat(noticesTo(member, type)).as(type).isEqualTo(1);
            assertThat(noticesTo(t.adminUserId().toString(), type)).as(type).isZero();
        }
        for (String type : new String[] {"membership.member-joined", "membership.member-left", "membership.refund"}) {
            assertThat(noticesTo(t.adminUserId().toString(), type)).as(type).isEqualTo(1);
        }
    }

    @Test
    void aNoticeThatCannotBeSentNeverThrows() {
        MemberSub ghost = MemberSub.pending(UUID.randomUUID(), UUID.randomUUID(), 0, MemberSource.FREE);
        assertThatCode(() -> notifier.welcome(ghost)).doesNotThrowAnyException();
        assertThatCode(() -> notifier.refund(UUID.randomUUID(), 1)).doesNotThrowAnyException();
        assertThatCode(() -> notifier.paymentFailed(ghost)).doesNotThrowAnyException();
        assertThatCode(() -> notifier.memberJoined(ghost)).doesNotThrowAnyException();
        assertThatCode(() -> notifier.memberLeft(null)).doesNotThrowAnyException();
        assertThatCode(() -> notifier.welcome(null)).doesNotThrowAnyException();
    }

    @Test
    void aFailingGracePeriodLookupDoesNotEscapeThePaymentFailedNotice() {
        BillingTerms broken = new BillingTerms() {
            @Override public int graceDays() { throw new IllegalStateException("ajustes no disponibles"); }
            @Override public int holdDays() { return 7; }
            @Override public int commissionPct(UUID tenantId) { return 10; }
            @Override public int estimateProcessorFeeCents(int grossCents) { return 0; }
            @Override public int estimateFeeCents(String provider, int grossCents) { return 0; }
        };
        MembershipNotifier fragile = new MembershipNotifier(notifications, permissions, tenantLookup, accounts, broken);
        String member = api.createUser(admin, "socio2");
        MemberSub s = memberSubs.byId(memberRow(UUID.fromString(member), SubscriptionStatus.PAST_DUE, MemberSource.PAYPAL, 1500)).orElseThrow();
        assertThat(s.currentPeriodEnd()).isAfter(Instant.now());   // con fin del periodo: se consulta la gracia
        assertThatCode(() -> fragile.paymentFailed(s)).doesNotThrowAnyException();
        assertThat(noticesTo(member, "membership.payment-failed")).isZero();
        assertThatCode(() -> fragile.memberJoined(s)).doesNotThrowAnyException();
        assertThat(noticesTo(t.adminUserId().toString(), "membership.member-joined")).isEqualTo(1);
    }
}
