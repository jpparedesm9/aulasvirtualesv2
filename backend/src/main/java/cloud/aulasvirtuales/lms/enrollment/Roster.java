package cloud.aulasvirtuales.lms.enrollment;

import java.util.UUID;

/**
 * Interface: Roster
 *
 * Altas en cohortes, cursos y paralelos para otros módulos (la carga masiva de usuarios). Cada escritura pasa por las mismas puertas
 * que su acción a mano, con los permisos del usuario actual ({@code AuthenticatedPrincipal.current()}): quien llama fija la
 * institución y el usuario. Implementa {@code RosterService}, que delega en los servicios de cohortes, matrícula y paralelos.
 *
 * Los fallos son las {@code DomainException} de siempre ({@code FORBIDDEN}, {@code NOT_FOUND}, {@code COURSE_READ_ONLY},
 * {@code GROUP_MEMBERSHIP_PROTECTED}...) y marcan la transacción en curso como solo-reversión: quien llama decide en qué transacción
 * los recibe.
 */
public interface Roster {

    /**
     * Function: resolveCohort
     *
     * Busca una cohorte por su referencia. No comprueba permisos: solo resuelve la referencia.
     *
     * Parameters:
     *
     *    ref - Valor del archivo; en blanco o nulo cuenta como no encontrada.
     *
     * Returns:
     *
     *    La cohorte por su {@code id_number} y, si no, por su nombre exacto; varias con ese nombre es {@link CohortLookup#AMBIGUOUS}.
     */
    CohortLookup resolveCohort(String ref);

    /**
     * Function: resolveGroup
     *
     * Busca un paralelo del curso por su referencia. No comprueba permisos: solo resuelve la referencia.
     *
     * Parameters:
     *
     *    courseId - Curso al que pertenece el paralelo.
     *    ref      - Valor del archivo; en blanco o nulo cuenta como no encontrado.
     *
     * Returns:
     *
     *    El paralelo por su {@code id_number} y, si no, por su nombre sin distinguir mayúsculas (como la importación de matrículas).
     */
    GroupLookup resolveGroup(UUID courseId, String ref);

    /**
     * Function: addToCohort
     *
     * Añade a la persona a la cohorte (exige {@code cohort:manage}); si ya es miembro no hace nada. Dispara la matrícula por cohorte
     * en los cursos conectados a ella.
     *
     * Parameters:
     *
     *    cohortId - Cohorte destino.
     *    userId   - Persona a añadir.
     */
    void addToCohort(UUID cohortId, UUID userId);

    /**
     * Function: enrol
     *
     * Matrícula manual de la persona en el curso, con las puertas de matricular a mano: {@code enrol:manage} sin restricción de
     * paralelo, {@code group:manage} si lleva paralelo y, después del permiso, el 409 {@code COURSE_READ_ONLY} de un periodo cerrado.
     *
     * Si ya tiene la matrícula manual, no crea otra ni la cambia (rol, fechas y estado quedan como estaban). Con paralelo, la pone en él
     * con las reglas de siempre: un estudiante se mueve desde el suyo y una pertenencia puesta por un método lo impide
     * ({@code GROUP_MEMBERSHIP_PROTECTED}).
     *
     * Parameters:
     *
     *    courseId        - Curso destino.
     *    userId          - Persona a matricular.
     *    courseRoleCode  - Rol de curso; nulo usa el rol del método manual.
     *    groupIdOrNull   - Paralelo en el que ponerla; nulo no toca paralelos.
     */
    void enrol(UUID courseId, UUID userId, String courseRoleCode, UUID groupIdOrNull);
}
