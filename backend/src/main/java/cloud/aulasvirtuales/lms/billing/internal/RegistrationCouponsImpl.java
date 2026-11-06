package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.tenancy.RegistrationCoupons;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Canje del cupón de invitación al registrar la institución (ADR-0102): el mismo canje que el panel, sin romper nunca el registro. */
@Component
public class RegistrationCouponsImpl implements RegistrationCoupons {

    private static final Logger log = LoggerFactory.getLogger(RegistrationCouponsImpl.class);

    private final CouponService coupons;
    private final BillingPlanStore plans;

    RegistrationCouponsImpl(CouponService coupons, BillingPlanStore plans) {
        this.coupons = coupons;
        this.plans = plans;
    }

    @Override
    public Optional<Granted> apply(UUID tenantId, UUID adminUserId, String code) {
        try {
            Sub s = coupons.redeem(tenantId, adminUserId, code);
            return plans.byId(s.planId()).map(p -> new Granted(p.code(), p.name(), s.currentPeriodEnd()));
        } catch (DomainException e) {
            log.info("Cupón de invitación no aplicado al registrar la institución {}: {}", tenantId, e.code());
            return Optional.empty();
        }
    }
}
