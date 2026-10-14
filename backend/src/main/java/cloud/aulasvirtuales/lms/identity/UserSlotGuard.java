package cloud.aulasvirtuales.lms.identity;

/**
 * Puerta previa a dar de alta (o reactivar) una cuenta en la institución del contexto. La implementa el módulo de cobros (tope de
 * usuarios del plan); sin implementación no hay tope. Debe llamarse dentro de la transacción del alta.
 */
public interface UserSlotGuard {
    /** Lanza {@code DomainException(PLAN_LIMIT_REACHED)} si no cabe un usuario más. */
    void requireSlot();
}
