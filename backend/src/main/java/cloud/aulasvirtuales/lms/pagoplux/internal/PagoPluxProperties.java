package cloud.aulasvirtuales.lms.pagoplux.internal;

import jakarta.validation.constraints.Min;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Class: PagoPluxProperties
 *
 * PagoPlux parameters that are not portal settings. {@code hashPepper} is the pepper of the payer identification's HMAC (mandatory to
 * activate PagoPlux); {@code requireIdentificationMatch} requires the notice's identification to match that of the order; {@code intentTtl}
 * is the lifetime of a {@code PENDING} order; {@code settlingRetryAfter}, the wait before retrying a settlement left half done.
 * {@code intentsPerHourCheckout} and {@code intentsPerHourMembership} are the caps on orders that an institution can create in an hour
 * (spec §5), counted in the database: {@code PLAN} and {@code PACK} together, and {@code MEMBERSHIP} separately (public sign-ups arrive in
 * legitimate bursts); {@code intentsPerHourPerRef} is the cap per institution's {@code (purpose, reference)}, which is checked first (an
 * anonymous user with a single valid reference does not exhaust the whole institution's quota). {@code stuckClaimedAfter} and
 * {@code stuckSettlingAfter}: since when a {@code CLAIMED} or {@code SETTLING} order is shown as stuck in the portal's inbox.
 */
@Validated
@ConfigurationProperties("app.pagoplux")
public record PagoPluxProperties(@DefaultValue("") String hashPepper,
                                 @DefaultValue("true") boolean requireIdentificationMatch,
                                 @DefaultValue("PT2H") Duration intentTtl,
                                 @DefaultValue("PT2M") Duration settlingRetryAfter,
                                 @DefaultValue("10") @Min(1) int intentsPerHourCheckout,
                                 @DefaultValue("200") @Min(1) int intentsPerHourMembership,
                                 @DefaultValue("5") @Min(1) int intentsPerHourPerRef,
                                 @DefaultValue("PT15M") Duration stuckClaimedAfter,
                                 @DefaultValue("PT30M") Duration stuckSettlingAfter) {

    public boolean hasPepper() { return hashPepper != null && !hashPepper.isBlank(); }

    /**
     * Function: toString
     *
     * Without the pepper: the record can end up in a log (like {@link PagoPluxConfig#toString()} with the webhook secret).
     */
    @Override
    public String toString() {
        return "PagoPluxProperties[hashPepper=" + (hasPepper() ? "***" : null) + ", requireIdentificationMatch=" + requireIdentificationMatch
                + ", intentTtl=" + intentTtl + ", settlingRetryAfter=" + settlingRetryAfter + ", intentsPerHourCheckout=" + intentsPerHourCheckout
                + ", intentsPerHourMembership=" + intentsPerHourMembership + ", intentsPerHourPerRef=" + intentsPerHourPerRef + ", stuckClaimedAfter="
                + stuckClaimedAfter + ", stuckSettlingAfter=" + stuckSettlingAfter + "]";
    }
}
