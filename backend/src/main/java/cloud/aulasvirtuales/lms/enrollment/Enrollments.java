package cloud.aulasvirtuales.lms.enrollment;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Interface: Enrollments
 *
 * Consultas de matrícula para otros módulos (actividades, calificaciones, certificados...). Implementa {@code EnrollmentService}.
 * Todas las consultas se acotan a la institución del contexto y no comprueban permisos: quien llama ya los validó.
 *
 * About:
 *
 *    - *Vigente* (efectiva): matrícula activa, con su método habilitado y dentro de su ventana de fechas. La vigencia se mantiene en la
 *      columna {@code effective} y la reconcilia el trabajo periódico.
 *    - *Cualquier estado*: vigente, vencida o suspendida; solo deja fuera a quien ya no tiene ninguna matrícula (se borró).
 *    - *Estudiante*: rol de curso de arquetipo STUDENT; el personal docente no cuenta.
 */
public interface Enrollments {
    /**
     * Function: isEnrolled
     *
     * Indica si el usuario tiene una matrícula vigente (activa y dentro de su ventana) en el curso.
     *
     * Parameters:
     *
     *    userId   - Usuario a consultar.
     *    courseId - Curso a consultar.
     *
     * Returns:
     *
     *    {@code true} si tiene al menos una matrícula vigente, con cualquier rol.
     */
    boolean isEnrolled(UUID userId, UUID courseId);
    /**
     * Function: isEnrolledStudent
     *
     * Indica si el usuario tiene una matrícula vigente en el curso con un rol de arquetipo estudiante (p. ej. quien puede rendir un
     * cuestionario).
     *
     * Parameters:
     *
     *    userId   - Usuario a consultar.
     *    courseId - Curso a consultar.
     *
     * Returns:
     *
     *    {@code true} si alguna matrícula vigente suya tiene rol de estudiante.
     */
    boolean isEnrolledStudent(UUID userId, UUID courseId);
    /**
     * Function: courseIdsOf
     *
     * Cursos en los que el usuario tiene una matrícula vigente.
     *
     * Parameters:
     *
     *    userId - Usuario a consultar.
     *
     * Returns:
     *
     *    Ids de curso sin repetidos.
     */
    List<UUID> courseIdsOf(UUID userId);
    /**
     * Function: enrolledUserIds
     *
     * Usuarios con una matrícula vigente en el curso, con cualquier rol.
     *
     * Parameters:
     *
     *    courseId - Curso a consultar.
     *
     * Returns:
     *
     *    Ids de usuario sin repetidos.
     */
    List<UUID> enrolledUserIds(UUID courseId);
    /**
     * Function: enrolledStudentIds
     *
     * Usuarios con una matrícula vigente en el curso con un rol de arquetipo estudiante.
     *
     * Parameters:
     *
     *    courseId - Curso a consultar.
     *
     * Returns:
     *
     *    Ids de usuario sin repetidos.
     */
    List<UUID> enrolledStudentIds(UUID courseId);
    /**
     * Function: studentIdsAnyState
     *
     * Estudiantes (roles de arquetipo STUDENT) con cualquier matrícula en el curso: vigente, vencida o suspendida.
     *
     * Parameters:
     *
     *    courseId - Curso a consultar.
     *
     * Returns:
     *
     *    Ids de usuario.
     */
    List<UUID> studentIdsAnyState(UUID courseId);
    /**
     * Function: studentCourseIdsAnyState
     *
     * Cursos en los que el usuario es estudiante (rol de arquetipo STUDENT) con cualquier matrícula: vigente, vencida o suspendida.
     *
     * Parameters:
     *
     *    userId - Usuario a consultar.
     *
     * Returns:
     *
     *    Ids de curso.
     */
    List<UUID> studentCourseIdsAnyState(UUID userId);
    /**
     * Function: isStudentAnyState
     *
     * Indica si el usuario está en {@link #studentIdsAnyState} del curso. Es una sola consulta, sin cargar a los demás estudiantes.
     *
     * Parameters:
     *
     *    userId   - Usuario a consultar.
     *    courseId - Curso a consultar.
     */
    boolean isStudentAnyState(UUID userId, UUID courseId);
    /**
     * Function: studentEnrolmentStates
     *
     * Estado de matrícula a la hora {@code now} de cada estudiante de {@link #studentIdsAnyState}. Son dos consultas, sea cual sea el
     * número de estudiantes.
     *
     * Si el estudiante tiene varias matrículas gana la primera de esta lista:
     *
     *    - {@code "ACTIVE"} - alguna matrícula está vigente (activa, método habilitado y dentro de su ventana).
     *    - {@code "SUSPENDED"} - ninguna vigente y alguna suspendida.
     *    - {@code "EXPIRED"} - el resto: fuera de su ventana o con el método deshabilitado.
     *
     * Parameters:
     *
     *    courseId - Curso a consultar.
     *    now      - Instante con el que se evalúa la ventana de fechas.
     *
     * Returns:
     *
     *    Mapa {@code userId -> estado}; vacío si la institución no tiene roles de arquetipo estudiante.
     */
    Map<UUID, String> studentEnrolmentStates(UUID courseId, Instant now);
}
