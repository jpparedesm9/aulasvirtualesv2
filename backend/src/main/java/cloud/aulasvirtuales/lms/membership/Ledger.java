package cloud.aulasvirtuales.lms.membership;

import java.util.UUID;

/**
 * Interface: Ledger
 *
 * Libro mayor de la institución para otros módulos (retiros, cobros C). Es de solo añadir: un error se corrige con un ajuste, nunca
 * editando asientos.
 */
public interface Ledger {
    /**
     * Function: balance
     *
     * Disponible = asientos con {@code available_at <= now()}; pendiente = el resto. Puede ser negativo.
     *
     * Parameters:
     *
     *    tenantId - Institución consultada.
     *
     * Returns:
     *
     *    El saldo disponible y el pendiente, en centavos USD.
     */
    LedgerBalance balance(UUID tenantId);

    /**
     * Function: adjust
     *
     * Ajuste manual firmado (nota obligatoria), disponible de inmediato. Devuelve el id del asiento. El libro mayor solo se enmienda así.
     *
     * Parameters:
     *
     *    tenantId    - Institución cuyo saldo se corrige.
     *    amountCents - Importe firmado en centavos: positivo acredita, negativo debita.
     *    note        - Motivo; obligatorio.
     *
     * Returns:
     *
     *    El id del asiento.
     *
     * Throws:
     *
     *    IllegalArgumentException - En la implementación, si la nota falta o está en blanco.
     */
    UUID adjust(UUID tenantId, long amountCents, String note);
}
