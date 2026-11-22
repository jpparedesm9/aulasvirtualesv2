package cloud.aulasvirtuales.lms.tenancy;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: RegistrationCoupons
 *
 * Canje de un cupón de invitación durante el registro público de una institución (ADR-0102). La implementa el módulo de cobros; sin
 * implementación el código se ignora. Se llama una vez que la institución está activa y nunca debe impedir el registro: un código
 * inválido devuelve vacío.
 */
public interface RegistrationCoupons {

    /**
     * Function: apply
     *
     * Parameters:
     *
     *    tenantId    - Institución recién activada.
     *    adminUserId - Su administrador.
     *    code        - Código de cupón.
     *
     * Returns:
     *
     *    El plan concedido y hasta cuándo, o vacío si el código no se pudo canjear.
     */
    Optional<Granted> apply(UUID tenantId, UUID adminUserId, String code);

    /**
     * Class: Granted
     *
     * Plan concedido por un cupón.
     *
     * Parameters:
     *
     *    planCode - Código del plan.
     *    planName - Nombre del plan.
     *    until    - Hasta cuándo rige.
     */
    record Granted(String planCode, String planName, Instant until) { }
}
