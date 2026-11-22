package cloud.aulasvirtuales.lms.enrollment;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Interface: CourseGroups
 *
 * Paralelos de un curso y la regla de quién ve a qué estudiantes. Es la única fuente de esa regla: ningún otro módulo la reimplementa,
 * y los listados de estudiantes para docentes la consultan aquí. Implementa {@code CourseGroupQueries}.
 *
 * About:
 *
 *    - *Restringido*: quien mira tiene su vista limitada a sus paralelos en el curso ({@link #isRestricted}). Sin restricción ve a todos.
 *    - Los métodos «con número fijo de consultas» resuelven la restricción una vez, para pintar listas sin una consulta por fila.
 */
public interface CourseGroups {
    /** Paralelos del curso, por orden y nombre. */
    List<GroupRef> of(UUID courseId);
    /** Paralelos de la persona en el curso. */
    List<GroupRef> groupsOf(UUID userId, UUID courseId);
    /** Paralelos por persona, para pintar una lista sin una consulta por fila. */
    Map<UUID, List<GroupRef>> groupsByUser(UUID courseId, Collection<UUID> userIds);
    /**
     * Function: isRestricted
     *
     * Indica si la persona tiene su vista limitada a sus paralelos en este curso.
     *
     * Parameters:
     *
     *    viewerId - Quien mira.
     *    courseId - Curso.
     */
    boolean isRestricted(UUID viewerId, UUID courseId);
    /**
     * Function: visibleStudentIds
     *
     * Estudiantes con matrícula vigente que quien mira puede ver.
     *
     * Parameters:
     *
     *    viewerId - Quien mira.
     *    courseId - Curso.
     *    group    - Filtro: null = todos los visibles, {@link #NO_GROUP} = los que no tienen paralelo, otro valor = ese paralelo.
     */
    List<UUID> visibleStudentIds(UUID viewerId, UUID courseId, UUID group);
    /** ¿Puede quien mira ver a este estudiante? */
    boolean canSeeStudent(UUID viewerId, UUID courseId, UUID studentId);
    /**
     * Function: canSeePerson
     *
     * Indica si quien mira puede ver a esta persona en el curso, sea cual sea el estado de su matrícula (también suspendida o ya baja).
     * Sin restricción, siempre; con ella, solo si la persona comparte algún paralelo con quien mira.
     */
    boolean canSeePerson(UUID viewerId, UUID courseId, UUID userId);
    /**
     * Function: visiblePeople
     *
     * De estas personas, las que quien mira ve en las listas del curso, como en la lista de participantes: sin restricción, todas; con
     * ella, las que comparten algún paralelo con quien mira ({@link #canSeePerson}) y el personal del curso (alguna matrícula con un rol
     * que no es de estudiante). Resuelve la restricción una vez y responde con un número fijo de consultas, no una por persona.
     */
    Set<UUID> visiblePeople(UUID viewerId, UUID courseId, Collection<UUID> userIds);
    /**
     * Function: visibleStudents
     *
     * Solo estudiantes: de estas personas, las que son estudiantes del curso (rol de arquetipo STUDENT, en cualquier estado de matrícula)
     * y quien mira ve. Sin restricción, todos los pedidos que sean estudiantes del curso; con restricción, los que comparten algún
     * paralelo con quien mira.
     *
     * A diferencia de {@link #visiblePeople}, sin la excepción del personal (Ruling 14): un estudiante de otro paralelo que además tiene
     * una matrícula de docente no se ve. Un número fijo de consultas, no una por persona.
     */
    Set<UUID> visibleStudents(UUID viewerId, UUID courseId, Collection<UUID> userIds);
    /**
     * Function: seesGroup
     *
     * Indica si quien mira ve este paralelo: es miembro, es docente no restringido, o es restringido y lo tiene asignado.
     */
    boolean seesGroup(UUID viewerId, UUID courseId, UUID groupId);
    /**
     * Function: enrolledWhoSeeGroup
     *
     * Las personas con matrícula vigente en el curso para las que {@link #seesGroup} es cierto: los miembros del paralelo y el personal
     * docente (matrícula con rol de arquetipo EDITING_TEACHER o TEACHER) que lo ve. Pensado para avisar a una audiencia con un número
     * acotado de consultas (miembros, matrículas docentes y el permiso de cada docente, nunca una pregunta por matriculado).
     *
     * Returns:
     *
     *    Ids de usuario; vacío si el paralelo no es de este curso.
     */
    List<UUID> enrolledWhoSeeGroup(UUID courseId, UUID groupId);

    /**
     * Constant: NO_GROUP
     *
     * Valor de {@code group} que pide los estudiantes sin paralelo (el UUID nulo, todo ceros).
     */
    UUID NO_GROUP = new UUID(0L, 0L);

    /**
     * Function: parseGroup
     *
     * Lee el parámetro {@code group} de una petición.
     *
     * Parameters:
     *
     *    group - Valor crudo: ausente o en blanco = todos, {@code none} = sin paralelo, o el id de un paralelo.
     *
     * Returns:
     *
     *    {@code null} (todos), {@link #NO_GROUP} o el id del paralelo.
     *
     * Throws:
     *
     *    DomainException con {@code VALIDATION} (422) si el valor no es ni {@code none} ni un UUID.
     */
    static UUID parseGroup(String group) {
        if (group == null || group.isBlank()) return null;
        if ("none".equals(group)) return NO_GROUP;
        try {
            return UUID.fromString(group);
        } catch (IllegalArgumentException e) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
    }
}
