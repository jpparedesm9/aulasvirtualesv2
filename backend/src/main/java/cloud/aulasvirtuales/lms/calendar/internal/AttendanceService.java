package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.EventViews.Attendee;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.Attendees;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.EventView;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Asistencia a un evento («Asistiré» / «No asistiré»), por ocurrencia. Responde quien ve el evento (si no, 404) y es de su audiencia
 * (si no, 403; ver {@link EventAudience#includes}) mientras no haya terminado (si no, 422 {@code EVENT_ATTENDANCE_CLOSED}). {@code ALL} en
 * una serie: esta ocurrencia y las siguientes que aún no terminaron. Responder no avisa a nadie.
 */
@Service
public class AttendanceService {
    public enum Status {
        GOING, NOT_GOING;
        /** Desconocido ⇒ 422 {@code VALIDATION}. */
        public static Status parse(String v) {
            for (Status s : values()) if (s.name().equals(v)) return s;
            throw new DomainException(ErrorCode.VALIDATION);
        }
    }

    private static final Comparator<Attendee> BY_NAME = Comparator.comparing(Attendee::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Attendee::id);

    private final EventService events; private final EventStore store; private final AttendanceStore attendance; private final EventAccess access;
    private final EventAudience audience; private final UserAccounts users; private final CalendarClock clock; private final CourseGroups courseGroups;

    public AttendanceService(EventService events, EventStore store, AttendanceStore attendance, EventAccess access, EventAudience audience,
                             UserAccounts users, CalendarClock clock, CourseGroups courseGroups) {
        this.events = events; this.store = store; this.attendance = attendance; this.access = access; this.audience = audience;
        this.users = users; this.clock = clock; this.courseGroups = courseGroups;
    }

    @Transactional
    public EventView respond(UUID eventId, Status status, EventService.Scope scope) {
        EventAudience.Viewer v = access.viewer();
        EventStore.Row e = requireOpen(eventId, v);
        attendance.upsert(targets(e, scope, v), v.userId(), status.name(), clock.now());
        return events.views(List.of(e), v).get(0);
    }

    @Transactional
    public void withdraw(UUID eventId, EventService.Scope scope) {
        EventAudience.Viewer v = access.viewer();
        EventStore.Row e = requireOpen(eventId, v);
        attendance.delete(targets(e, scope, v), v.userId());
    }

    /**
     * Lista para quien edita el evento (si no, 403): nombres por orden alfabético y cuántos de la audiencia actual no respondieron. A quien
     * está restringido a sus paralelos, nombres y totales solo de las personas que ve ({@link CourseGroups#visiblePeople}, en bloque).
     */
    @Transactional(readOnly = true)
    public Attendees attendees(UUID eventId) {
        EventStore.Row e = events.require(eventId);
        if (!access.canEdit(e)) throw new DomainException(ErrorCode.FORBIDDEN);
        List<UUID> inAudience = audience.recipients(e, null);
        Set<UUID> current = Set.copyOf(inAudience);
        // Con paralelo, solo la audiencia actual: quien respondió antes de que el evento fuera de un paralelo ya no figura (y no se revelan sus
        // nombres a quien no los ve). Sin paralelo no se filtra: quien respondió y dejó el curso sigue en los totales (R5).
        List<AttendanceStore.Response> responses = attendance.responses(e.id()).stream()
                .filter(r -> e.groupId() == null || current.contains(r.userId())).toList();
        if (e.courseId() != null) {
            // Sin restricción visiblePeople las devuelve todas: quien respondió y dejó el curso sigue contando, como antes.
            Set<UUID> asked = new HashSet<>(inAudience);
            responses.forEach(r -> asked.add(r.userId()));
            Set<UUID> seen = courseGroups.visiblePeople(access.currentUser(), e.courseId(), asked);
            responses = responses.stream().filter(r -> seen.contains(r.userId())).toList();
            inAudience = inAudience.stream().filter(seen::contains).toList();
        }
        Map<UUID, String> names = users.findAllById(responses.stream().map(AttendanceStore.Response::userId).toList()).stream()
                .collect(Collectors.toMap(UserAccount::id, UserAccount::displayName));
        List<Attendee> going = attendeesWith(responses, names, Status.GOING), notGoing = attendeesWith(responses, names, Status.NOT_GOING);
        Set<UUID> answered = responses.stream().map(AttendanceStore.Response::userId).collect(Collectors.toSet());
        int noResponse = (int) inAudience.stream().filter(u -> !answered.contains(u)).count();
        return new Attendees(going, notGoing, noResponse);
    }

    private static List<Attendee> attendeesWith(List<AttendanceStore.Response> responses, Map<UUID, String> names, Status status) {
        return responses.stream().filter(r -> status.name().equals(r.status()))
                .map(r -> new Attendee(r.userId(), names.getOrDefault(r.userId(), ""))).sorted(BY_NAME).toList();
    }

    /** 404 si no lo ve, 403 si no es de la audiencia (un editor fuera de la cohorte lo ve pero no lo es, R4), 422 si ya terminó. */
    private EventStore.Row requireOpen(UUID eventId, EventAudience.Viewer v) {
        EventStore.Row e = events.require(eventId, v);
        if (!access.isAudience(e, v)) throw new DomainException(ErrorCode.FORBIDDEN);
        if (!clock.now().isBefore(e.endsAt())) throw new DomainException(ErrorCode.EVENT_ATTENDANCE_CLOSED);
        return e;
    }

    /**
     * {@code THIS} o evento suelto: solo él. {@code ALL} en una serie: él y las siguientes ocurrencias que aún no terminaron y de las que
     * {@code v} es audiencia (una posterior que pasó a otra cohorte no recibe su respuesta).
     */
    private List<UUID> targets(EventStore.Row e, EventService.Scope scope, EventAudience.Viewer v) {
        if (scope == EventService.Scope.THIS || e.seriesId() == null) return List.of(e.id());
        Instant now = clock.now();
        Map<EventAccess.AudienceKey, Boolean> member = new HashMap<>();
        return store.futureOfSeries(e.seriesId(), e.startsAt()).stream()
                .filter(o -> o.endsAt().isAfter(now) && member.computeIfAbsent(new EventAccess.AudienceKey(o.courseId(), o.cohortId(), o.groupId()), k -> audience.includes(o, v)))
                .map(EventStore.Row::id).toList();
    }
}
