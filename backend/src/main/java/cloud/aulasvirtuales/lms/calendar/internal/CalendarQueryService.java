package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.Deadline;
import cloud.aulasvirtuales.lms.calendar.DeadlineSource;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.EventView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lo que el usuario actual ve en el calendario: eventos de sus cursos visibles y de institución más las
 * fechas límite que aportan los {@link DeadlineSource}. Un curso que no ve no es un error: da listas vacías.
 */
@Service
public class CalendarQueryService {
    public record Page(List<EventView> events, List<Deadline> deadlines) { }
    static final Duration MAX_RANGE = Duration.ofDays(92);

    private final EventStore store; private final EventService events; private final EventAccess access; private final Enrollments enrollments;
    private final Courses courses; private final Materials materials; private final List<DeadlineSource> sources; private final CalendarClock clock;

    public CalendarQueryService(EventStore store, EventService events, EventAccess access, Enrollments enrollments, Courses courses,
                                Materials materials, List<DeadlineSource> sources, CalendarClock clock) {
        this.store = store; this.events = events; this.access = access; this.enrollments = enrollments; this.courses = courses;
        this.materials = materials; this.sources = sources; this.clock = clock;
    }

    /**
     * {@code [from, to)} de como mucho 92 días; si no, 400. Sin {@code courseId}: todos mis cursos; con él, solo ese curso. En ambos
     * casos con los eventos de institución, salvo un curso que no veo (listas vacías).
     */
    @Transactional(readOnly = true)
    public Page range(Instant from, Instant to, UUID courseId) {
        EventAudience.Viewer viewer = access.viewer();
        Rows r = rows(from, to, courseId, viewer);
        return new Page(events.views(r.events(), viewer), r.deadlines());
    }

    /** Lo próximo del curso desde ahora (92 días), cada lista recortada a {@code limit}; solo se construye la vista de lo que se devuelve. */
    @Transactional(readOnly = true)
    public Page upcoming(UUID courseId, int limit) {
        Instant now = clock.now();
        EventAudience.Viewer viewer = access.viewer();
        Rows r = rows(now, now.plus(MAX_RANGE), courseId, viewer);
        return new Page(events.views(r.events().stream().limit(limit).toList(), viewer), r.deadlines().stream().limit(limit).toList());
    }

    /**
     * Filas visibles (ya ordenadas por inicio) y fechas límite ordenadas, sin construir aún las vistas de los eventos. La visibilidad de
     * cada evento la decide {@link EventAccess#canSee} con el mismo {@code viewer} (sus cohortes se leen una vez por petición, R7), memorizada por (curso, cohorte).
     */
    private record Rows(List<EventStore.Row> events, List<Deadline> deadlines) { }

    private Rows rows(Instant from, Instant to, UUID courseId, EventAudience.Viewer viewer) {
        if (from == null || to == null || !to.isAfter(from) || Duration.between(from, to).compareTo(MAX_RANGE) > 0) {
            throw new DomainException(ErrorCode.CALENDAR_RANGE_INVALID);
        }
        UUID me = viewer.userId();
        List<UUID> candidates = courseId != null ? List.of(courseId) : enrollments.courseIdsOf(me);
        List<UUID> visible = candidates.stream()
                .filter(c -> courses.find(c).isPresent() && (materials.canEdit(c) || (!courses.isHiddenFor(c, me) && materials.canView(c))))
                .toList();
        // Los de institución van siempre, salvo cuando se pidió un curso que el usuario no ve (listas vacías).
        boolean includeInstitution = courseId == null || !visible.isEmpty();
        List<EventStore.Row> ev = store.between(from, to, visible, includeInstitution).stream().filter(access.visibleTo(viewer)).toList();
        List<Deadline> dl = visible.stream().flatMap(c -> sources.stream().flatMap(s -> s.upcoming(c, from, to).stream()))
                .sorted(Comparator.comparing(Deadline::at).thenComparing(Deadline::kind).thenComparing(Deadline::itemId)).toList();
        return new Rows(ev, dl);
    }
}
