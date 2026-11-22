package cloud.aulasvirtuales.lms.catalog;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: Periods
 *
 * Public catalog API over academic periods. Implements {@code PeriodService}. It does not check permissions: the caller does.
 */
public interface Periods {
    Optional<PeriodRef> find(UUID id);
    /**
     * Function: require
     *
     * Like {@link #find} but fails.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} if it does not exist in the current institution.
     */
    PeriodRef require(UUID id);
    /** Name of each existing period among {@code ids}; those that do not exist do not appear. */
    Map<UUID, String> names(Collection<UUID> ids);
}
