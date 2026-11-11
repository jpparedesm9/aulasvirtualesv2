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
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Autorización del foro por curso y espacio (spec §4–§5, enmienda 14.e); única fuente de la regla, como {@code MaterialAccess}.
 * Ver = {@code forum:view} en el nodo del curso, curso no oculto para el usuario y (matrícula vigente o {@code forum:moderate}
 * en el nodo); si no, 404 (no revela el curso). Con un {@code spaceId}, el espacio debe existir y ser de ESE curso (si no, 404,
 * nunca 403) y quien pregunta debe poder verlo ({@link SpaceVisibility}, si no 404); sin él se resuelve el muro del curso. Las
 * escrituras exigen además su capability (si no, 403) y, salvo moderar y reabrir, un espacio escribible (si no, 409: primero
 * {@code COURSE_READ_ONLY} si el periodo del curso está cerrado, después {@code FORUM_READ_ONLY}). Reabrir tampoco se admite en
 * un curso de solo lectura (409 {@code COURSE_READ_ONLY}): el cierre del periodo manda sobre la reapertura del foro.
 */
@Component
public class ForumAccess {

    /**
     * Resultado de una autorización: el curso, quién pregunta, su espacio y lo que puede hacer en él. {@code canReopen} ya es falso en
     * un curso de solo lectura (no hay nada que reabrir); los demás indicadores son las capabilities, que no se rebajan.
     */
    public record Ctx(CourseView course, UUID userId, SpaceView space, boolean canPost, boolean canAnnounce,
                      boolean canModerate, boolean canReopen) { }

    private final Courses courses;
    private final Permissions permissions;
    private final Enrollments enrollments;
    private final SpaceStore spaces;
    private final SpaceVisibility visibility;
    private final Supplier<Instant> clock;

    @Autowired
    public ForumAccess(Courses courses, Permissions permissions, Enrollments enrollments, SpaceStore spaces,
                       SpaceVisibility visibility, ForumClock clock) {
        this(courses, permissions, enrollments, spaces, visibility, clock::now);
    }

    /** Para pruebas del muro con reloj fijo: todo espacio visible ({@link SpaceVisibility#ALWAYS}). */
    ForumAccess(Courses courses, Permissions permissions, Enrollments enrollments, SpaceStore spaces, Clock clock) {
        this(courses, permissions, enrollments, spaces, SpaceVisibility.ALWAYS, clock::instant);
    }

    ForumAccess(Courses courses, Permissions permissions, Enrollments enrollments, SpaceStore spaces, SpaceVisibility visibility,
                Clock clock) {
        this(courses, permissions, enrollments, spaces, visibility, clock::instant);
    }

    private ForumAccess(Courses courses, Permissions permissions, Enrollments enrollments, SpaceStore spaces, SpaceVisibility visibility,
                        Supplier<Instant> clock) {
        this.courses = courses;
        this.permissions = permissions;
        this.enrollments = enrollments;
        this.spaces = spaces;
        this.visibility = visibility;
        this.clock = clock;
    }

    // ---- muro del curso (rutas actuales)

    public Ctx requireView(UUID courseId) { return requireView(SpaceRef.wall(courseId)); }

    public Ctx requireWrite(UUID courseId) { return requireWrite(SpaceRef.wall(courseId)); }

    public Ctx requireModerate(UUID courseId) { return requireModerate(SpaceRef.wall(courseId)); }

    public Ctx requireReopen(UUID courseId) { return requireReopen(SpaceRef.wall(courseId)); }

    // ---- un espacio concreto del curso ({@code spaceId} nulo se rechaza)

    public Ctx requireView(UUID courseId, UUID spaceId) { return requireView(SpaceRef.of(courseId, spaceId)); }

    public Ctx requireWrite(UUID courseId, UUID spaceId) { return requireWrite(SpaceRef.of(courseId, spaceId)); }

    public Ctx requireModerate(UUID courseId, UUID spaceId) { return requireModerate(SpaceRef.of(courseId, spaceId)); }

    public Ctx requireReopen(UUID courseId, UUID spaceId) { return requireReopen(SpaceRef.of(courseId, spaceId)); }

    // ---- la regla

    /**
     * Regla R-c; 404 si el curso no existe o el usuario no puede ver su foro. Luego resuelve el espacio: el muro se crea al primer
     * acceso (solo para quien puede verlo); un espacio por id que no existe o es de otro curso es 404. Por último
     * {@link SpaceVisibility} (404 si no lo ve).
     */
    public Ctx requireView(SpaceRef ref) {
        CourseView course = courses.require(ref.courseId());
        UUID me = AuthenticatedPrincipal.current().userId();
        long node = course.nodeId();
        boolean canModerate = requireCourseAccess(course, me);
        Ctx ctx = new Ctx(course, me, space(ref, course), permissions.has(me, Capabilities.FORUM_POST, node),
                permissions.has(me, Capabilities.FORUM_ANNOUNCE, node), canModerate,
                // requireReopen vuelve a preguntar forum:reopen: en un curso cerrado, 403 a quien no lo tiene y 409 a quien sí
                !course.readOnly() && permissions.has(me, Capabilities.FORUM_REOPEN, node));
        if (!visibility.visible(ctx)) throw notFound();
        return ctx;
    }

    /**
     * Solo la regla R-c del curso, sin resolver ningún espacio (no crea el muro ni toca el foro): 404 si el curso no existe o quien
     * pregunta no puede ver su foro. Para operaciones que deben decidir antes de crear un espacio (p. ej. el de un vídeo).
     */
    public CourseView requireCourseView(UUID courseId) {
        CourseView course = courses.require(courseId);
        requireCourseAccess(course, AuthenticatedPrincipal.current().userId());
        return course;
    }

    /** Aplica la regla R-c (404 si no puede ver) y devuelve si quien pregunta modera el foro del curso. */
    private boolean requireCourseAccess(CourseView course, UUID me) {
        long node = course.nodeId();
        boolean canModerate = permissions.has(me, Capabilities.FORUM_MODERATE, node);
        boolean canView = permissions.has(me, Capabilities.FORUM_VIEW, node)
                && !courses.isHiddenFor(course.id(), me)
                && (canModerate || enrollments.isEnrolled(me, course.id()));
        if (!canView) throw notFound();
        return canModerate;
    }

    /** Publicar: {@code forum:post} (403) en un espacio escribible ({@link #requireWritable}). */
    public Ctx requireWrite(SpaceRef ref) {
        Ctx ctx = requireView(ref);
        if (!ctx.canPost()) throw new DomainException(ErrorCode.FORBIDDEN);
        requireWritable(ctx);
        return ctx;
    }

    /**
     * El espacio admite escrituras ahora; quien llama ya comprobó el permiso (403). 409 {@code COURSE_READ_ONLY} si el periodo del
     * curso está cerrado (la causa que manda); si no, 409 {@code FORUM_READ_ONLY} si el curso terminó o la actividad cerró.
     */
    static void requireWritable(Ctx ctx) {
        ctx.course().requireWritable();
        if (!ctx.space().writable()) throw new DomainException(ErrorCode.FORUM_READ_ONLY);
    }

    /** Moderar: {@code forum:moderate} (403). No exige espacio escribible: ocultar y resolver reportes es mantenimiento. */
    public Ctx requireModerate(SpaceRef ref) {
        Ctx ctx = requireView(ref);
        if (!ctx.canModerate()) throw new DomainException(ErrorCode.FORBIDDEN);
        return ctx;
    }

    /**
     * Si OTRA persona (no quien llama) puede moderar el foro del curso: misma capacidad y nodo que {@link Ctx#canModerate()}. Lo usa
     * la respuesta aceptada para no acreditar a quien modera (spec de gamificación §5).
     */
    public boolean canModerate(UUID userId, CourseView course) {
        return permissions.has(userId, Capabilities.FORUM_MODERATE, course.nodeId());
    }

    /**
     * Reabrir el espacio de un curso terminado: {@code forum:reopen} (403) en un curso que no es de solo lectura (409
     * {@code COURSE_READ_ONLY}). El permiso se pregunta aquí porque {@link Ctx#canReopen()} ya es falso en un curso de solo lectura.
     */
    public Ctx requireReopen(SpaceRef ref) {
        Ctx ctx = requireView(ref);
        if (!ctx.canReopen()) {
            if (!permissions.has(ctx.userId(), Capabilities.FORUM_REOPEN, ctx.course().nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
            ctx.course().requireWritable();
        }
        return ctx;
    }

    private SpaceView space(SpaceRef ref, CourseView course) {
        Instant now = clock.get();
        if (ref.isWall()) return spaces.ensureWall(course.id(), course.endAt(), course.readOnly(), now);
        return spaces.find(ref.spaceId())
                .filter(row -> row.courseId().equals(course.id()))
                .orElseThrow(ForumAccess::notFound)
                .view(course.endAt(), course.readOnly(), now);
    }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
