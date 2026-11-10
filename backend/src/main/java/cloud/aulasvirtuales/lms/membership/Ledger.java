package cloud.aulasvirtuales.lms.membership;

import java.util.UUID;

/** Libro mayor de la institución para otros módulos (retiros, cobros C). */
public interface Ledger {
    /** Disponible = asientos con {@code available_at <= now()}; pendiente = el resto. Puede ser negativo. */
    LedgerBalance balance(UUID tenantId);

    /** Ajuste manual firmado (nota obligatoria), disponible de inmediato. Devuelve el id del asiento. El libro mayor solo se enmienda así. */
    UUID adjust(UUID tenantId, long amountCents, String note);
}
