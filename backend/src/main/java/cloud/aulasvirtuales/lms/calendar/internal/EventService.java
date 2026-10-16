package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.EventViews.Author;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.EventView;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EventService {
    public record Spec(UUID courseId, String title, String description, Instant startsAt, Integer durationMinutes, String timezone,
                       String locationKind, String locationUrl, String locationAddress, UUID coverAssetId) { }

    private final EventStore store; private final EventAccess access; private final Courses courses; private final UserAccounts users;
    private final Assets assets; private final CalendarClock clock; private final EventNotifier notifier;

    public EventService(EventStore store, EventAccess access, Courses courses, UserAccounts users, Assets assets, CalendarClock clock,
                        EventNotifier notifier) {
        this.store = store; this.access = access; this.courses = courses; this.users = users; this.assets = assets; this.clock = clock; this.notifier = notifier;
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
        UUID id = store.insert(row);
        EventStore.Row saved = store.find(id).orElseThrow();
        notifier.created(saved);
        return view(saved);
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
        return new EventView(e.id(), e.courseId(), courseName, e.title(), e.description(), e.startsAt(), e.endsAt(), e.durationMinutes(), e.timezone(),
                e.locationKind(), e.locationUrl(), e.locationAddress(), cover, new Author(e.createdBy(), author), access.canEdit(e), e.sequence());
    }
}
