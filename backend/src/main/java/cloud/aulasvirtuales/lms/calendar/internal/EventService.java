package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.EventViews.Author;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.EventView;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.SeriesView;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EventService {
    public record Spec(UUID courseId, String title, String description, Instant startsAt, Integer durationMinutes, String timezone,
                       String locationKind, String locationUrl, String locationAddress, UUID coverAssetId, Recurrence recurrence) { }

    private final EventStore store; private final SeriesStore seriesStore; private final EventAccess access; private final Courses courses; private final UserAccounts users;
    private final Assets assets; private final CalendarClock clock; private final EventNotifier notifier;

    public EventService(EventStore store, SeriesStore seriesStore, EventAccess access, Courses courses, UserAccounts users, Assets assets, CalendarClock clock,
                        EventNotifier notifier) {
        this.store = store; this.seriesStore = seriesStore; this.access = access; this.courses = courses; this.users = users; this.assets = assets; this.clock = clock; this.notifier = notifier;
    }

    @Transactional
    public EventView create(Spec s) {
        if (s.courseId() == null) access.requireCreateInInstitution(); else access.requireCreateInCourse(s.courseId());
        Instant now = clock.now();
        EventRules.requireWindow(s.startsAt(), now);
        EventRules.requireDuration(s.durationMinutes() == null ? -1 : s.durationMinutes());
        String[] loc = EventRules.requireLocation(s.locationKind(), s.locationUrl(), s.locationAddress());
        requireCover(s.coverAssetId());
        var row = new EventStore.Row(null, s.courseId(), EventRules.requireTitle(s.title()), EventRules.description(s.description()), s.startsAt(),
                s.durationMinutes(), EventRules.requireZone(s.timezone()), s.locationKind(), loc[0], loc[1], s.coverAssetId(), access.currentUser(),
                null, null, 0, null, null, null, false);
        if (s.recurrence() == null) {
            UUID id = store.insert(row);
            EventStore.Row saved = store.find(id).orElseThrow();
            notifier.created(saved, null);
            return view(saved);
        }
        return createSeries(s, row, now);
    }

    /**
     * Serie nueva: las fechas se calculan y se validan todas (regla, tope de ocurrencias y ventana de la fase 1) antes de escribir
     * nada, así un 422 no deja filas a medias. La regla se guarda con el día de inicio ya incluido; el aviso es uno solo, de la primera.
     */
    private EventView createSeries(Spec s, EventStore.Row row, Instant now) {
        ZoneId zone = ZoneId.of(row.timezone());
        LocalDateTime local = LocalDateTime.ofInstant(row.startsAt(), zone);
        Recurrence rule = s.recurrence().withStartDay(local.toLocalDate());
        List<LocalDate> days = OccurrenceGenerator.dates(rule, local.toLocalDate(), Set.of());
        for (LocalDate d : days) EventRules.requireWindow(OccurrenceGenerator.at(d, local.toLocalTime(), zone), now);
        UUID seriesId = seriesStore.insert(s.courseId(), rule, row.timezone(), row.createdBy());
        UUID firstId = null;
        for (LocalDate d : days) {
            UUID id = store.insert(new EventStore.Row(null, row.courseId(), row.title(), row.description(), OccurrenceGenerator.at(d, local.toLocalTime(), zone),
                    row.durationMinutes(), row.timezone(), row.locationKind(), row.locationUrl(), row.locationAddress(), row.coverAssetId(), row.createdBy(),
                    null, null, 0, null, seriesId, d, false));
            if (firstId == null) firstId = id;
        }
        EventStore.Row first = store.find(firstId).orElseThrow();
        notifier.created(first, repeatsText(rule, local.toLocalDate()));
        return view(first);
    }

    private static String repeatsText(Recurrence r, LocalDate start) {
        String t = RecurrenceText.es(r);
        return r.freq() == Recurrence.Freq.MONTHLY ? t + " (día " + start.getDayOfMonth() + ")" : t;
    }

    @Transactional
    public EventView update(UUID id, Spec p) {
        EventStore.Row e = require(id);
        if (!access.canEdit(e)) throw new DomainException(ErrorCode.FORBIDDEN);
        Instant now = clock.now();
        Instant startsAt = p.startsAt() != null ? p.startsAt() : e.startsAt();
        int duration = p.durationMinutes() != null ? p.durationMinutes() : e.durationMinutes();
        String kind = p.locationKind() != null ? p.locationKind() : e.locationKind();
        boolean sameKind = kind.equals(e.locationKind());
        String url = p.locationUrl() != null ? p.locationUrl() : (sameKind ? e.locationUrl() : null);
        String address = p.locationAddress() != null ? p.locationAddress() : (sameKind ? e.locationAddress() : null);
        EventRules.requireWindow(startsAt, now);
        EventRules.requireDuration(duration);
        String[] loc = EventRules.requireLocation(kind, url, address);
        if (p.coverAssetId() != null && !p.coverAssetId().equals(e.coverAssetId())) requireCover(p.coverAssetId());
        boolean moved = !startsAt.equals(e.startsAt()) || duration != e.durationMinutes() || !sameKind
                || !Objects.equals(loc[0], e.locationUrl()) || !Objects.equals(loc[1], e.locationAddress());
        var next = new EventStore.Row(e.id(), e.courseId(), p.title() != null ? EventRules.requireTitle(p.title()) : e.title(),
                p.description() != null ? EventRules.description(p.description()) : e.description(), startsAt, duration,
                p.timezone() != null ? EventRules.requireZone(p.timezone()) : e.timezone(), kind, loc[0], loc[1],
                p.coverAssetId() != null ? p.coverAssetId() : e.coverAssetId(), e.createdBy(), e.createdAt(), e.updatedAt(),
                moved ? e.sequence() + 1 : e.sequence(), e.reminderSentAt(), e.seriesId(), e.seriesDate(), e.detached());
        store.update(next);
        // Cambió la hora de un evento ya recordado que sigue en el futuro: se desarma el recordatorio. Si queda dentro del aviso
        // previo, la siguiente pasada lo reenvía con la hora nueva; si queda más lejos, saldrá por el camino normal.
        if (!startsAt.equals(e.startsAt()) && e.reminderSentAt() != null && startsAt.isAfter(now)) store.clearReminder(id);
        return view(store.find(id).orElseThrow());
    }

    @Transactional
    public void delete(UUID id) {
        EventStore.Row e = require(id);
        if (!access.canEdit(e)) throw new DomainException(ErrorCode.FORBIDDEN);
        store.delete(id);
        notifier.cancelled(e);
    }

    /** La portada, si la hay: un asset de esta institución (la RLS oculta los ajenos), READY y de propósito {@code EVENT_COVER}; si no, 422. */
    private void requireCover(UUID assetId) {
        if (assetId == null) return;
        boolean ok = assets.find(assetId)
                .filter(a -> "READY".equals(a.status()) && AssetPurpose.EVENT_COVER.name().equals(a.purpose())).isPresent();
        if (!ok) throw new DomainException(ErrorCode.EVENT_COVER_INVALID);
    }

    @Transactional(readOnly = true)
    public EventView get(UUID id) { return view(require(id)); }

    /** 404 si no existe o el usuario actual no puede verlo (no se distingue, como el resto de la plataforma). */
    public EventStore.Row require(UUID id) {
        EventStore.Row e = store.find(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!access.canSee(e)) throw new DomainException(ErrorCode.NOT_FOUND);
        return e;
    }

    public EventView view(EventStore.Row e) {
        String courseName = e.courseId() == null ? null : courses.find(e.courseId()).map(CourseView::fullName).orElse(null);
        String author = users.findById(e.createdBy()).map(UserAccount::displayName).orElse("");
        String cover = e.coverAssetId() == null ? null : assets.publicUrl(e.coverAssetId()).orElse(null);
        SeriesView series = e.seriesId() == null ? null : seriesStore.find(e.seriesId())
                .map(sr -> new SeriesView(sr.id(), sr.rule().freq().name(), sr.rule().interval(), sr.rule().dayCodes(), sr.rule().until(), sr.rule().count()))
                .orElse(null);
        return new EventView(e.id(), e.courseId(), courseName, e.title(), e.description(), e.startsAt(), e.endsAt(), e.durationMinutes(), e.timezone(),
                e.locationKind(), e.locationUrl(), e.locationAddress(), cover, new Author(e.createdBy(), author), access.canEdit(e), e.sequence(),
                series, e.detached());
    }
}
