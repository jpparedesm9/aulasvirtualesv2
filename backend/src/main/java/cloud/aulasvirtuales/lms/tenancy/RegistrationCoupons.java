package cloud.aulasvirtuales.lms.tenancy;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: RegistrationCoupons
 *
 * Redemption of an invitation coupon during the public registration of an institution (ADR-0102). It is implemented by the payments module; without an
 * implementation the code is ignored. It is called once the institution is active and must never prevent the registration: an
 * invalid code returns empty.
 */
public interface RegistrationCoupons {

    /**
     * Function: apply
     *
     * Parameters:
     *
     *    tenantId    - Newly activated institution.
     *    adminUserId - Its administrator.
     *    code        - Coupon code.
     *
     * Returns:
     *
     *    The plan granted and until when, or empty if the code could not be redeemed.
     */
    Optional<Granted> apply(UUID tenantId, UUID adminUserId, String code);

    /**
     * Class: Granted
     *
     * Plan granted by a coupon.
     *
     * Parameters:
     *
     *    planCode - Plan code.
     *    planName - Plan name.
     *    until    - Until when it applies.
     */
    record Granted(String planCode, String planName, Instant until) { }
}
