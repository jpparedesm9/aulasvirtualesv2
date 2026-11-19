package cloud.aulasvirtuales.lms.pagoplux.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Parámetros de PagoPlux que no son ajustes del portal. {@code hashPepper} es la pimienta del HMAC de la identificación del pagador
 * (obligatoria para activar PagoPlux); {@code requireIdentificationMatch} exige que la identificación del aviso coincida con la del
 * pedido; {@code intentTtl} es la vida de un pedido {@code PENDING}; {@code settlingRetryAfter}, la espera antes de reintentar una
 * liquidación que quedó a medias. {@code intentsPerHourCheckout} y {@code intentsPerHourMembership} son los topes de pedidos que una
 * institución puede crear en una hora (spec §5), contados en la base: {@code PLAN} y {@code PACK} juntos, y {@code MEMBERSHIP} aparte (las
 * altas públicas llegan en ráfagas legítimas).
 */
@ConfigurationProperties("app.pagoplux")
public record PagoPluxProperties(@DefaultValue("") String hashPepper,
                                 @DefaultValue("true") boolean requireIdentificationMatch,
                                 @DefaultValue("PT2H") Duration intentTtl,
                                 @DefaultValue("PT2M") Duration settlingRetryAfter,
                                 @DefaultValue("10") int intentsPerHourCheckout,
                                 @DefaultValue("200") int intentsPerHourMembership) {

    public boolean hasPepper() { return hashPepper != null && !hashPepper.isBlank(); }

    /** Sin la pimienta: el registro puede acabar en un log (como {@link PagoPluxConfig#toString()} con el secreto del webhook). */
    @Override
    public String toString() {
        return "PagoPluxProperties[hashPepper=" + (hasPepper() ? "***" : null) + ", requireIdentificationMatch=" + requireIdentificationMatch
                + ", intentTtl=" + intentTtl + ", settlingRetryAfter=" + settlingRetryAfter + ", intentsPerHourCheckout=" + intentsPerHourCheckout
                + ", intentsPerHourMembership=" + intentsPerHourMembership + "]";
    }
}
