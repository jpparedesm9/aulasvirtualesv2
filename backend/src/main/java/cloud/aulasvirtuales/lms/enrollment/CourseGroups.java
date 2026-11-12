package cloud.aulasvirtuales.lms.enrollment;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Paralelos de un curso y la regla de quién ve a qué estudiantes. Es la única fuente de esa regla: ningún otro módulo la
 * reimplementa, y los listados de estudiantes para docentes la consultan aquí.
 */
public interface CourseGroups {
    /** Paralelos del curso, por orden y nombre. */
    List<GroupRef> of(UUID courseId);
    /** Paralelos de la persona en el curso. */
    List<GroupRef> groupsOf(UUID userId, UUID courseId);
    /** Paralelos por persona, para pintar una lista sin una consulta por fila. */
    Map<UUID, List<GroupRef>> groupsByUser(UUID courseId, Collection<UUID> userIds);
    /** ¿Tiene esta persona su vista limitada a sus paralelos en este curso? */
    boolean isRestricted(UUID viewerId, UUID courseId);
    /**
     * Estudiantes con matrícula vigente que quien mira puede ver. {@code group}: null = todos los visibles,
     * {@link #NO_GROUP} = los que no tienen paralelo, otro valor = ese paralelo.
     */
    List<UUID> visibleStudentIds(UUID viewerId, UUID courseId, UUID group);
    /** ¿Puede quien mira ver a este estudiante? */
    boolean canSeeStudent(UUID viewerId, UUID courseId, UUID studentId);
    /**
     * ¿Puede quien mira ver a esta persona en el curso, sea cual sea el estado de su matrícula (también suspendida o ya baja)?
     * Sin restricción, siempre; con ella, solo si la persona comparte algún paralelo con quien mira.
     */
    boolean canSeePerson(UUID viewerId, UUID courseId, UUID userId);
    /**
     * De estas personas, las que quien mira ve en las listas del curso, como en la lista de participantes: sin restricción, todas; con
     * ella, las que comparten algún paralelo con quien mira ({@link #canSeePerson}) y el personal del curso (alguna matrícula con un rol
     * que no es de estudiante). Resuelve la restricción una vez y responde con un número fijo de consultas, no una por persona.
     */
    Set<UUID> visiblePeople(UUID viewerId, UUID courseId, Collection<UUID> userIds);
    /**
     * Solo estudiantes: de estas personas, las que son estudiantes del curso (rol de arquetipo STUDENT, en cualquier estado de matrícula)
     * y quien mira ve. Sin restricción, todos los pedidos que sean estudiantes del curso; con restricción, los que comparten algún
     * paralelo con quien mira. A diferencia de {@link #visiblePeople}, sin la excepción del personal (Ruling 14): un estudiante de otro
     * paralelo que además tiene una matrícula de docente no se ve. Un número fijo de consultas, no una por persona.
     */
    Set<UUID> visibleStudents(UUID viewerId, UUID courseId, Collection<UUID> userIds);
    /** ¿Ve quien mira este paralelo? Miembro, docente no restringido, o restringido que lo tiene asignado. */
    boolean seesGroup(UUID viewerId, UUID courseId, UUID groupId);
    /**
     * Las personas con matrícula vigente en el curso para las que {@link #seesGroup} es cierto: los miembros del paralelo y el
     * personal docente (matrícula con rol de arquetipo EDITING_TEACHER o TEACHER) que lo ve. Pensado para avisar a una audiencia con un
     * número acotado de consultas (miembros, matrículas docentes y el permiso de cada docente, nunca una pregunta por matriculado).
     * Vacío si el paralelo no es de este curso.
     */
    List<UUID> enrolledWhoSeeGroup(UUID courseId, UUID groupId);

    /** Valor de {@code group} que pide los estudiantes sin paralelo. */
    UUID NO_GROUP = new UUID(0L, 0L);

    /** Lee el parámetro {@code group} de una petición: ausente = null (todos), {@code none} = {@link #NO_GROUP}, o el id de un paralelo; otra cosa ⇒ 422. */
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
