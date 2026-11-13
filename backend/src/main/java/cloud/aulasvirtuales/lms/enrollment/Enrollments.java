package cloud.aulasvirtuales.lms.enrollment;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Consultas de matrícula para otros módulos (actividades, calificaciones...). */
public interface Enrollments {
    /** ¿Tiene el usuario una matrícula vigente (activa y dentro de su ventana) en el curso? */
    boolean isEnrolled(UUID userId, UUID courseId);
    /** ¿Tiene el usuario una matrícula vigente en el curso con un rol de arquetipo estudiante? (p. ej. quien puede rendir un cuestionario) */
    boolean isEnrolledStudent(UUID userId, UUID courseId);
    /** Cursos en los que el usuario tiene una matrícula vigente. */
    List<UUID> courseIdsOf(UUID userId);
    /** Usuarios con una matrícula vigente en el curso (sin repetidos). */
    List<UUID> enrolledUserIds(UUID courseId);
    /** Usuarios con una matrícula vigente en el curso con un rol de arquetipo estudiante (sin repetidos). */
    List<UUID> enrolledStudentIds(UUID courseId);
    /** Estudiantes (roles de arquetipo STUDENT) con cualquier matrícula en el curso: vigente, vencida o suspendida. */
    List<UUID> studentIdsAnyState(UUID courseId);
    /** Cursos en los que el usuario es estudiante (rol de arquetipo STUDENT) con cualquier matrícula: vigente, vencida o suspendida. */
    List<UUID> studentCourseIdsAnyState(UUID userId);
    /** ¿Está el usuario en {@link #studentIdsAnyState} del curso? Una consulta, sin cargar a los demás estudiantes. */
    boolean isStudentAnyState(UUID userId, UUID courseId);
    /**
     * Estado de matrícula a la hora {@code now} de cada estudiante de {@link #studentIdsAnyState}: {@code "ACTIVE"} si alguna de sus
     * matrículas está vigente (activa, método habilitado y dentro de su ventana); si no, {@code "SUSPENDED"} si alguna está suspendida;
     * si no, {@code "EXPIRED"} (fuera de su ventana o con el método deshabilitado). Dos consultas, sea cual sea el número de estudiantes.
     */
    Map<UUID, String> studentEnrolmentStates(UUID courseId, Instant now);
}
