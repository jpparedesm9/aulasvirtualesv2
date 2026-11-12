package cloud.aulasvirtuales.lms.enrollment;

import java.util.List;
import java.util.UUID;

/** Consultas de matrícula para otros módulos (actividades, calificaciones...). */
public interface Enrollments {
    /** ¿Tiene el usuario una matrícula vigente (activa y dentro de su ventana) en el curso? */
    boolean isEnrolled(UUID userId, UUID courseId);
    /** Cursos en los que el usuario tiene una matrícula vigente. */
    List<UUID> courseIdsOf(UUID userId);
    /** Usuarios con una matrícula vigente en el curso (sin repetidos). */
    List<UUID> enrolledUserIds(UUID courseId);
    /** Usuarios con una matrícula vigente en el curso con un rol de arquetipo estudiante (sin repetidos). */
    List<UUID> enrolledStudentIds(UUID courseId);
    /** Estudiantes (roles de arquetipo STUDENT) con cualquier matrícula en el curso: vigente, vencida o suspendida. */
    List<UUID> studentIdsAnyState(UUID courseId);
}
