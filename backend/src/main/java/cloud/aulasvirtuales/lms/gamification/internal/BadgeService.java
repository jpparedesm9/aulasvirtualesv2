package cloud.aulasvirtuales.lms.gamification.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.gamification.BadgeCode;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lecturas de insignias (spec §6, §9). Las propias salen SIEMPRE del usuario autenticado (no hay parámetro de persona). La vista
 * del docente exige, en el nodo del curso, {@code forum:moderate} (como el informe de participación) o {@code course:update}
 * ({@link Materials#canEdit}); el curso inexistente, de otra institución u oculto para quien pregunta es 404, y quien no tiene
 * permiso, 403. Sin correos ni nombres: solo ids y códigos.
 */
@Service
public class BadgeService {

    /** Meta de {@link BadgeCode#ON_TIME_5}. */
    static final int ON_TIME_TARGET = 5;
    /** Tope de estudiantes de la vista del docente. */
    static final int MAX_STUDENTS = 5_000;

    public record Progress(int current, int target) { }

    public record BadgeItem(BadgeCode code, boolean earned, Instant awardedAt, Progress progress) { }

    public record Mine(List<BadgeItem> items) { }

    public record StudentBadges(UUID userId, List<BadgeCode> badges) { }

    public record Students(List<StudentBadges> items) { }

    private final BadgeStore store;
    private final Courses courses;
    private final Permissions permissions;
    private final Materials materials;
    private final Enrollments enrollments;

    BadgeService(BadgeStore store, Courses courses, Permissions permissions, Materials materials, Enrollments enrollments) {
        this.store = store;
        this.courses = courses;
        this.permissions = permissions;
        this.materials = materials;
        this.enrollments = enrollments;
    }

    /** El catálogo completo, en su orden, con lo ganado por quien llama y el avance de {@code ON_TIME_5}. */
    @Transactional(readOnly = true)
    public Mine mine() {
        BadgeStore.Own own = store.own(AuthenticatedPrincipal.current().userId());
        List<BadgeItem> items = Arrays.stream(BadgeCode.values()).map(code -> {
            Instant at = own.earned().get(code);
            Progress progress = code == BadgeCode.ON_TIME_5 ? new Progress(Math.min(own.onTimeMarks(), ON_TIME_TARGET), ON_TIME_TARGET) : null;
            return new BadgeItem(code, at != null, at, progress);
        }).toList();
        return new Mine(items);
    }

    /** Insignias de los estudiantes del curso, ordenados por id (máximo {@value #MAX_STUDENTS}). */
    @Transactional(readOnly = true)
    public Students students(UUID courseId) {
        CourseView course = courses.require(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        if (courses.isHiddenFor(course.id(), me)) throw new DomainException(ErrorCode.NOT_FOUND);
        if (!permissions.has(me, Capabilities.FORUM_MODERATE, course.nodeId()) && !materials.canEdit(course.id())) {
            throw new DomainException(ErrorCode.FORBIDDEN);
        }
        List<UUID> ids = enrollments.enrolledStudentIds(course.id()).stream().sorted().limit(MAX_STUDENTS).toList();
        Map<UUID, List<BadgeCode>> byUser = store.codesOf(ids);
        return new Students(ids.stream().map(id -> new StudentBadges(id,
                byUser.getOrDefault(id, List.of()).stream().sorted(Comparator.naturalOrder()).toList())).toList());
    }
}
