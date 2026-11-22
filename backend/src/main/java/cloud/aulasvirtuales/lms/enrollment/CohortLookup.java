package cloud.aulasvirtuales.lms.enrollment;

import java.util.UUID;

/**
 * Class: CohortLookup
 *
 * Result of looking up a cohort by its reference ({@link Roster#resolveCohort}). With a null {@code problem}, {@code cohortId} is the
 * cohort; otherwise {@code cohortId} is null and {@code problem} is {@link #NOT_FOUND} or {@link #AMBIGUOUS} (several with the same name).
 */
public record CohortLookup(UUID cohortId, String problem) {
    public static final String NOT_FOUND = "cohort-not-found";
    public static final String AMBIGUOUS = "cohort-ambiguous";

    public static CohortLookup found(UUID cohortId) { return new CohortLookup(cohortId, null); }
    public static CohortLookup problem(String problem) { return new CohortLookup(null, problem); }
}
