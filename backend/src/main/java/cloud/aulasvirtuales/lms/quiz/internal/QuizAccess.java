package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.enrollment.GroupRef;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: QuizAccess
 *
 * Autorización de los cuestionarios por curso; única fuente de la regla en este módulo, como {@code AssignmentAccess} para las
 * tareas. Sin capacidades nuevas: el banco, configurar y recalificar piden {@code course:update}; el informe y calificar,
 * {@code assignment:grade} (403 en ambos casos; curso inexistente o de otra institución, 404). Rendir exige matrícula vigente sin
 * poder editar ni calificar. Las escrituras llaman además a {@link CourseView#requireWritable()} (409 {@code COURSE_READ_ONLY}).
 */
@Component
public class QuizAccess {

    /** Quién pregunta y el curso. */
    public record Ctx(CourseView course, UUID userId) { }

    private final Courses courses;
    private final Permissions permissions;
    private final Enrollments enrollments;
    private final CourseGroups groups;

    QuizAccess(Courses courses, Permissions permissions, Enrollments enrollments, CourseGroups groups) {
        this.courses = courses;
        this.permissions = permissions;
        this.enrollments = enrollments;
        this.groups = groups;
    }

    /** {@code course:update} en el curso: banco de preguntas, configuración, excepciones y recalificar. */
    public Ctx requireEdit(UUID courseId) {
        return require(courseId, Capabilities.COURSE_UPDATE);
    }

    /** Personal del curso que ve la configuración: puede editarla ({@code course:update}) y/o calificar ({@code assignment:grade}). */
    public record Staff(CourseView course, UUID userId, boolean canEdit, boolean canGrade) { }

    /**
     * El personal del curso: {@code course:update} o {@code assignment:grade}. Cualquier otra persona recibe 404, como si el curso no
     * existiera (los estudiantes tienen su propia vista del cuestionario).
     */
    public Staff requireStaff(UUID courseId) {
        CourseView course = courses.find(courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        UUID me = AuthenticatedPrincipal.current().userId();
        boolean edit = permissions.has(me, Capabilities.COURSE_UPDATE, course.nodeId());
        boolean grade = permissions.has(me, Capabilities.ASSIGNMENT_GRADE, course.nodeId());
        if (!edit && !grade) throw new DomainException(ErrorCode.NOT_FOUND);
        return new Staff(course, me, edit, grade);
    }

    /** {@code assignment:grade} en el curso: informe, calificar a mano y CSV. */
    Ctx requireGrade(UUID courseId) {
        return require(courseId, Capabilities.ASSIGNMENT_GRADE);
    }

    /**
     * ¿Puede rendir? Matrícula vigente de estudiante (rol de arquetipo STUDENT) en el curso y sin {@code course:update} ni
     * {@code assignment:grade} (el personal no rinde: usa la vista previa).
     */
    boolean canAttempt(UUID courseId, UUID userId) {
        Optional<CourseView> course = courses.find(courseId);
        return course.isPresent() && canAttempt(course.get(), userId);
    }

    private boolean canAttempt(CourseView course, UUID userId) {
        long node = course.nodeId();
        return enrollments.isEnrolledStudent(userId, course.id()) && !permissions.has(userId, Capabilities.COURSE_UPDATE, node)
                && !permissions.has(userId, Capabilities.ASSIGNMENT_GRADE, node);
    }

    /** Quien rinde (spec §7, comprobación 1): el curso (404 si no existe) y {@link #canAttempt}; si no, 403. */
    Ctx requireAttempter(UUID courseId) {
        CourseView course = courses.find(courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        UUID me = AuthenticatedPrincipal.current().userId();
        if (!canAttempt(course, me)) throw new DomainException(ErrorCode.FORBIDDEN);
        return new Ctx(course, me);
    }

    /** El curso (404 si no existe) y quien pregunta, sin más permisos: para sus propios intentos, que se comprueban por dueño. */
    Ctx requireCourse(UUID courseId) {
        CourseView course = courses.find(courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return new Ctx(course, AuthenticatedPrincipal.current().userId());
    }

    /** ¿Tiene {@code userId} {@code course:update} en el nodo de un curso? (p. ej. los cursos de los que se puede copiar). */
    boolean canEdit(UUID userId, long courseNodeId) {
        return permissions.has(userId, Capabilities.COURSE_UPDATE, courseNodeId);
    }

    /** De estas personas, los estudiantes del curso que {@code viewer} puede ver ({@link CourseGroups#visibleStudents}). */
    Set<UUID> visibleStudents(UUID viewer, UUID courseId, Collection<UUID> userIds) {
        return groups.visibleStudents(viewer, courseId, userIds);
    }

    /**
     * De {@code visible} (ya filtradas por {@link #visibleStudents}), las del paralelo pedido ({@link CourseGroups#parseGroup}): nulo =
     * todas, {@link CourseGroups#NO_GROUP} = las que no tienen paralelo, otro valor = las de ese paralelo.
     */
    Set<UUID> inGroup(UUID courseId, Set<UUID> visible, UUID group) {
        if (group == null || visible.isEmpty()) return visible;
        Map<UUID, List<GroupRef>> byUser = groups.groupsByUser(courseId, visible);
        Set<UUID> out = new HashSet<>();
        for (UUID u : visible) {
            List<GroupRef> mine = byUser.getOrDefault(u, List.of());
            boolean match = CourseGroups.NO_GROUP.equals(group) ? mine.isEmpty() : mine.stream().anyMatch(g -> g.id().equals(group));
            if (match) out.add(u);
        }
        return out;
    }

    /** ¿Es un estudiante con matrícula vigente del curso que {@code viewer} puede ver ({@link CourseGroups#canSeeStudent})? */
    boolean canSeeStudent(UUID viewer, UUID courseId, UUID studentId) {
        return groups.canSeeStudent(viewer, courseId, studentId);
    }

    private Ctx require(UUID courseId, String capability) {
        CourseView course = courses.find(courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        UUID me = AuthenticatedPrincipal.current().userId();
        if (!permissions.has(me, capability, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        return new Ctx(course, me);
    }
}
