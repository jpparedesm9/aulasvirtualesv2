package cloud.aulasvirtuales.lms.enrollment;

import java.util.UUID;

/**
 * Altas en cohortes, cursos y paralelos para otros módulos (la carga masiva de usuarios). Cada escritura pasa por las mismas
 * puertas que su acción a mano, con los permisos del usuario actual ({@code AuthenticatedPrincipal.current()}): quien llama fija
 * la institución y el usuario. Los fallos son las {@code DomainException} de siempre ({@code FORBIDDEN}, {@code NOT_FOUND},
 * {@code COURSE_READ_ONLY}, {@code GROUP_MEMBERSHIP_PROTECTED}...) y marcan la transacción en curso como solo-reversión: quien
 * llama decide en qué transacción los recibe.
 */
public interface Roster {

    /** La cohorte por su {@code id_number} y, si no, por su nombre exacto; varias con ese nombre es {@link CohortLookup#AMBIGUOUS}. */
    CohortLookup resolveCohort(String ref);

    /** El paralelo del curso por su {@code id_number} y, si no, por su nombre sin distinguir mayúsculas (como la importación de matrículas). */
    GroupLookup resolveGroup(UUID courseId, String ref);

    /** Añade a la persona a la cohorte (exige {@code cohort:manage}); si ya es miembro no hace nada. Dispara la matrícula por cohorte. */
    void addToCohort(UUID cohortId, UUID userId);

    /**
     * Matrícula manual de la persona en el curso, con las puertas de matricular a mano: {@code enrol:manage} sin restricción de
     * paralelo, {@code group:manage} si lleva paralelo y, después del permiso, el 409 {@code COURSE_READ_ONLY} de un periodo cerrado.
     * {@code courseRoleCode} nulo usa el rol del método manual. Si ya tiene la matrícula manual, no crea otra ni la cambia (rol,
     * fechas y estado quedan como estaban). Con {@code groupIdOrNull}, la pone en ese paralelo con las reglas de siempre: un
     * estudiante se mueve desde el suyo y una pertenencia puesta por un método lo impide ({@code GROUP_MEMBERSHIP_PROTECTED}).
     */
    void enrol(UUID courseId, UUID userId, String courseRoleCode, UUID groupIdOrNull);
}
