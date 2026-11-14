package cloud.aulasvirtuales.lms.scorm.internal;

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
 * Autorización de las actividades SCORM por curso; única fuente de la regla en este módulo, como {@code QuizAccess} para los
 * cuestionarios. Sin capacidades nuevas: configurar, el paquete y borrar intentos piden {@code course:update}; el informe y el CSV,
 * {@code assignment:grade} limitado a los paralelos de quien mira (403 en ambos casos; curso inexistente o de otra institución, 404).
 * Jugar exige matrícula vigente de estudiante sin poder editar ni calificar (el personal juega en vista previa). Las escrituras llaman
 * además a {@link CourseView#requireWritable()} (409 {@code COURSE_READ_ONLY}).
 */
@Component
public class ScormAccess {

    /** Quién pregunta y el curso. */
    public record Ctx(CourseView course, UUID userId) { }

    /** Personal del curso que ve la configuración: puede editarla ({@code course:update}) y/o calificar ({@code assignment:grade}). */
    public record Staff(CourseView course, UUID userId, boolean canEdit, boolean canGrade) { }

    private final Courses courses;
    private final Permissions permissions;
    private final Enrollments enrollments;
    private final CourseGroups groups;

    ScormAccess(Courses courses, Permissions permissions, Enrollments enrollments, CourseGroups groups) {
        this.courses = courses;
        this.permissions = permissions;
        this.enrollments = enrollments;
        this.groups = groups;
    }

    /** {@code course:update} en el curso: configuración, paquete y borrar intentos. */
    public Ctx requireEdit(UUID courseId) {
        return require(courseId, Capabilities.COURSE_UPDATE);
    }

    /**
     * El personal del curso: {@code course:update} o {@code assignment:grade}. Cualquier otra persona recibe 404, como si el curso no
     * existiera (los estudiantes tienen su propia vista de la actividad).
     */
    public Staff requireStaff(UUID courseId) {
        return staff(courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /**
     * Quien pregunta, si es del personal del curso ({@code course:update} o {@code assignment:grade}); vacío si no (el lanzamiento decide
     * así entre la vista previa y el intento). Curso inexistente o de otra institución, 404.
     */
    public Optional<Staff> staff(UUID courseId) {
        CourseView course = course(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        boolean edit = permissions.has(me, Capabilities.COURSE_UPDATE, course.nodeId());
        boolean grade = permissions.has(me, Capabilities.ASSIGNMENT_GRADE, course.nodeId());
        return edit || grade ? Optional.of(new Staff(course, me, edit, grade)) : Optional.empty();
    }

    /** {@code assignment:grade} en el curso: informe y CSV. */
    public Ctx requireGrade(UUID courseId) {
        return require(courseId, Capabilities.ASSIGNMENT_GRADE);
    }

    /**
     * Quien juega guardando seguimiento: matrícula vigente de estudiante en el curso y sin {@code course:update} ni
     * {@code assignment:grade} (el personal usa la vista previa). Curso inexistente, 404; si no, 403.
     */
    public Ctx requireLearner(UUID courseId) {
        CourseView course = course(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        if (!isLearner(course, me)) throw new DomainException(ErrorCode.FORBIDDEN);
        return new Ctx(course, me);
    }

    /** ¿Es un estudiante con matrícula vigente del curso que {@code viewer} puede ver ({@link CourseGroups#canSeeStudent})? */
    public boolean canSeeStudent(UUID viewer, UUID courseId, UUID studentId) {
        return groups.canSeeStudent(viewer, courseId, studentId);
    }

    /**
     * Los estudiantes con matrícula vigente que {@code viewer} ve, del paralelo pedido ({@link CourseGroups#parseGroup}): nulo = todos,
     * {@link CourseGroups#NO_GROUP} = los sin paralelo ({@link CourseGroups#visibleStudentIds}). La lista de personas del informe.
     */
    public List<UUID> visibleStudentIds(UUID viewer, UUID courseId, UUID group) {
        return groups.visibleStudentIds(viewer, courseId, group);
    }

    /** Los paralelos de cada persona, en una consulta ({@link CourseGroups#groupsByUser}). */
    public Map<UUID, List<GroupRef>> groupsByUser(UUID courseId, Collection<UUID> userIds) {
        return groups.groupsByUser(courseId, userIds);
    }

    /** De estas personas, los estudiantes del curso que {@code viewer} puede ver ({@link CourseGroups#visibleStudents}). */
    public Set<UUID> visibleStudents(UUID viewer, UUID courseId, Collection<UUID> userIds) {
        return groups.visibleStudents(viewer, courseId, userIds);
    }

    /**
     * De {@code visible} (ya filtradas por {@link #visibleStudents}), las del paralelo pedido ({@link CourseGroups#parseGroup}): nulo =
     * todas, {@link CourseGroups#NO_GROUP} = las que no tienen paralelo, otro valor = las de ese paralelo.
     */
    public Set<UUID> inGroup(UUID courseId, Set<UUID> visible, UUID group) {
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

    private boolean isLearner(CourseView course, UUID userId) {
        long node = course.nodeId();
        return enrollments.isEnrolledStudent(userId, course.id()) && !permissions.has(userId, Capabilities.COURSE_UPDATE, node)
                && !permissions.has(userId, Capabilities.ASSIGNMENT_GRADE, node);
    }

    private CourseView course(UUID courseId) {
        return courses.find(courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    private Ctx require(UUID courseId, String capability) {
        CourseView course = course(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        if (!permissions.has(me, capability, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        return new Ctx(course, me);
    }
}
