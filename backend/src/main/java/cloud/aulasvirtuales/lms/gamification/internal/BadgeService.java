package cloud.aulasvirtuales.lms.gamification.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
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
 * <p>
 * Difiere del informe de participación del foro a propósito: aquél pasa por {@code ForumAccess.requireView} (exige matrícula o
 * {@code forum:moderate} y 404 si no ve el foro); esta vista solo exige {@code forum:moderate} o {@code course:update} en el curso
 * (spec §6), así que quien edita el curso sin estar matriculado entra (200) y quien no tiene ninguna capability recibe 403.
 * <p>
 * No hay interfaz pública {@code Badges}: ningún otro módulo lee insignias (YAGNI); se creará cuando alguno lo necesite.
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
    private final CourseGroups groups;

    BadgeService(BadgeStore store, Courses courses, Permissions permissions, Materials materials, CourseGroups groups) {
        this.store = store;
        this.courses = courses;
        this.permissions = permissions;
        this.materials = materials;
        this.groups = groups;
    }

    /** Orden estable por el texto del id y tope {@link #MAX_STUDENTS}. */
    static List<UUID> window(List<UUID> ids) {
        return ids.stream().sorted(Comparator.comparing(UUID::toString)).limit(MAX_STUDENTS).toList();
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

    /**
     * Insignias de los estudiantes del curso que quien mira puede ver ({@link CourseGroups}), ordenados por el texto del id (como el informe de participación). El tope de
     * {@value #MAX_STUDENTS} trunca EN SILENCIO: los ids que sobran por orden no se devuelven ni se avisa.
     */
    @Transactional(readOnly = true)
    public Students students(UUID courseId) {
        CourseView course = courses.require(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        if (courses.isHiddenFor(course.id(), me)) throw new DomainException(ErrorCode.NOT_FOUND);
        if (!permissions.has(me, Capabilities.FORUM_MODERATE, course.nodeId()) && !materials.canEdit(course.id())) {
            throw new DomainException(ErrorCode.FORBIDDEN);
        }
        List<UUID> ids = window(groups.visibleStudentIds(me, course.id(), null));
        Map<UUID, List<BadgeCode>> byUser = store.codesOf(ids);
        return new Students(ids.stream().map(id -> new StudentBadges(id,
                byUser.getOrDefault(id, List.of()).stream().sorted(Comparator.naturalOrder()).toList())).toList());
    }
}
