package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class MembershipNotifierTest extends MembershipTestSupport {

    @Autowired MembershipNotifier notifier;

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
        notifier.expired(s);
        notifier.memberJoined(s);
        notifier.memberLeft(s);
        notifier.refund(t.tenantId(), 1500);
        for (String type : new String[] {"membership.welcome", "membership.payment-failed", "membership.expiring", "membership.cancelled", "membership.expired"}) {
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
    }
}
