package cloud.aulasvirtuales.lms.catalog;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** API pública del catálogo sobre los periodos académicos. No comprueba permisos: quien llama lo hace. */
public interface Periods {
    Optional<PeriodRef> find(UUID id);
    /** 404 {@code NOT_FOUND} si no existe en la institución actual. */
    PeriodRef require(UUID id);
    /** Nombre de cada periodo existente entre {@code ids}; los que no existen no aparecen. */
    Map<UUID, String> names(Collection<UUID> ids);
}
