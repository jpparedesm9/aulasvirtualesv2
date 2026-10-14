package cloud.aulasvirtuales.lms.membership;

import java.util.UUID;

/** Libro mayor de la institución para otros módulos (retiros, cobros C). */
public interface Ledger {
    /** Disponible = asientos con {@code available_at <= now()}; pendiente = el resto. Puede ser negativo. */
    LedgerBalance balance(UUID tenantId);
}
