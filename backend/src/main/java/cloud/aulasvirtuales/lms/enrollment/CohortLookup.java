package cloud.aulasvirtuales.lms.enrollment;

import java.util.UUID;

/**
 * Class: CohortLookup
 *
 * Resultado de buscar una cohorte por su referencia ({@link Roster#resolveCohort}). Con {@code problem} nulo, {@code cohortId} es la
 * cohorte; si no, {@code cohortId} es nulo y {@code problem} es {@link #NOT_FOUND} o {@link #AMBIGUOUS} (varias con el mismo nombre).
 */
public record CohortLookup(UUID cohortId, String problem) {
    public static final String NOT_FOUND = "cohort-not-found";
    public static final String AMBIGUOUS = "cohort-ambiguous";

    public static CohortLookup found(UUID cohortId) { return new CohortLookup(cohortId, null); }
    public static CohortLookup problem(String problem) { return new CohortLookup(null, problem); }
}
