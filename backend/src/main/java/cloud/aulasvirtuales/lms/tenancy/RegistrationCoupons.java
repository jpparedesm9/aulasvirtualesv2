package cloud.aulasvirtuales.lms.tenancy;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Canje de un cupón de invitación durante el registro público de una institución (ADR-0102). La implementa el módulo de cobros; sin
 * implementación el código se ignora. Se llama una vez que la institución está activa y nunca debe impedir el registro: un código
 * inválido devuelve vacío.
 */
public interface RegistrationCoupons {

    /** @return el plan concedido y hasta cuándo, o vacío si el código no se pudo canjear */
    Optional<Granted> apply(UUID tenantId, UUID adminUserId, String code);

    record Granted(String planCode, String planName, Instant until) { }
}
