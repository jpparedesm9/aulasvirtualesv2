package cloud.aulasvirtuales.lms.catalog;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: Periods
 *
 * API pública del catálogo sobre los periodos académicos. Implementa {@code PeriodService}. No comprueba permisos: quien llama lo hace.
 */
public interface Periods {
    Optional<PeriodRef> find(UUID id);
    /**
     * Function: require
     *
     * Como {@link #find} pero falla.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si no existe en la institución actual.
     */
    PeriodRef require(UUID id);
    /** Nombre de cada periodo existente entre {@code ids}; los que no existen no aparecen. */
    Map<UUID, String> names(Collection<UUID> ids);
}
