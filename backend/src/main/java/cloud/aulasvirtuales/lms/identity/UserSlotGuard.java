package cloud.aulasvirtuales.lms.identity;

import java.util.OptionalInt;

/**
 * Puerta previa a dar de alta (o reactivar) una cuenta en la institución del contexto. La implementa el módulo de cobros (tope de
 * usuarios del plan); sin implementación no hay tope. Debe llamarse dentro de la transacción del alta.
 */
public interface UserSlotGuard {
    /** Lanza {@code DomainException(PLAN_LIMIT_REACHED)} si no cabe un usuario más. */
    void requireSlot();

    /**
     * Cupos libres ahora mismo: vacío si el plan no tiene tope (o la imposición está desactivada); si no, {@code max(0, tope - usados)}
     * con el mismo recuento sin caché que {@link #requireSlot()} (usuarios activos del mes, ADR-0101). Es solo lectura: no toma el
     * candado de cupos, así que es una vista orientativa (la comprobación que manda sigue siendo {@code requireSlot} al crear).
     */
    OptionalInt freeSeats();
}
