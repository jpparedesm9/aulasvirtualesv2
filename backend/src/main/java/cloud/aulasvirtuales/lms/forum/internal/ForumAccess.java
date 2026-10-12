package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.time.Clock;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Autorización del foro por curso (spec §4, enmienda 14.e); única fuente de la regla, como {@code MaterialAccess}.
 * Ver = {@code forum:view} en el nodo del curso, curso no oculto para el usuario y (matrícula vigente o {@code forum:moderate}
 * en el nodo); si no, 404 (no revela el curso). Las escrituras exigen además su capability (si no, 403) y, salvo moderar y
 * reabrir, un espacio escribible (si no, 409 {@code FORUM_READ_ONLY}).
 */
@Component
public class ForumAccess {

    /** Resultado de una autorización: el curso, quién pregunta, su espacio y lo que puede hacer en él. */
    public record Ctx(CourseView course, UUID userId, SpaceView space, boolean canPost, boolean canAnnounce,
                      boolean canModerate, boolean canReopen) { }

    private final Courses courses;
    private final Permissions permissions;
    private final Enrollments enrollments;
    private final SpaceStore spaces;
    private final Clock clock;

    @Autowired
    public ForumAccess(Courses courses, Permissions permissions, Enrollments enrollments, SpaceStore spaces) {
        this(courses, permissions, enrollments, spaces, Clock.systemUTC());
    }

    ForumAccess(Courses courses, Permissions permissions, Enrollments enrollments, SpaceStore spaces, Clock clock) {
        this.courses = courses;
        this.permissions = permissions;
        this.enrollments = enrollments;
        this.spaces = spaces;
        this.clock = clock;
    }

    /** Regla R-c; 404 si el curso no existe o el usuario no puede ver su foro. Crea el espacio al primer acceso. */
    public Ctx requireView(UUID courseId) {
        CourseView course = courses.require(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        long node = course.nodeId();
        boolean canModerate = permissions.has(me, Capabilities.FORUM_MODERATE, node);
        boolean canView = permissions.has(me, Capabilities.FORUM_VIEW, node)
                && !courses.isHiddenFor(courseId, me)
                && (canModerate || enrollments.isEnrolled(me, courseId));
        if (!canView) throw new DomainException(ErrorCode.NOT_FOUND);
        SpaceView space = spaces.ensure(courseId, course.endAt(), clock.instant());
        return new Ctx(course, me, space, permissions.has(me, Capabilities.FORUM_POST, node),
                permissions.has(me, Capabilities.FORUM_ANNOUNCE, node), canModerate,
                permissions.has(me, Capabilities.FORUM_REOPEN, node));
    }

    /** Publicar: {@code forum:post} (403) en un espacio escribible (409 {@code FORUM_READ_ONLY}). */
    public Ctx requireWrite(UUID courseId) {
        Ctx ctx = requireView(courseId);
        if (!ctx.canPost()) throw new DomainException(ErrorCode.FORBIDDEN);
        if (!ctx.space().writable()) throw new DomainException(ErrorCode.FORUM_READ_ONLY);
        return ctx;
    }

    /** Moderar: {@code forum:moderate} (403). No exige espacio escribible: ocultar y resolver reportes es mantenimiento. */
    public Ctx requireModerate(UUID courseId) {
        Ctx ctx = requireView(courseId);
        if (!ctx.canModerate()) throw new DomainException(ErrorCode.FORBIDDEN);
        return ctx;
    }

    /** Reabrir el espacio de un curso terminado: {@code forum:reopen} (403). */
    public Ctx requireReopen(UUID courseId) {
        Ctx ctx = requireView(courseId);
        if (!ctx.canReopen()) throw new DomainException(ErrorCode.FORBIDDEN);
        return ctx;
    }
}
