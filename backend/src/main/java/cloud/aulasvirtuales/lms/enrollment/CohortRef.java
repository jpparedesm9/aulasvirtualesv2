package cloud.aulasvirtuales.lms.enrollment;

import java.util.UUID;

/** Identificador y nombre de una cohorte, para otros módulos. */
public record CohortRef(UUID id, String name) { }
