package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.EventViews.Author;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.EventView;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.SeriesView;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfigProvider;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Cohorts;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.SectionRef;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class EventService {
    private static final Logger log = LoggerFactory.getLogger(EventService.class);
    /**
     * {@code audience}: nulo = sin cambio (al crear, sin cohorte ni paralelo); si viene, es la audiencia completa. {@code meetingProvider}: nulo = sin reunión en la plataforma (al editar, sin
     * cambio); vacío = quitarla; {@code REALTIMEKIT}, {@code NEXORA} o {@code PLATFORM} (el proveedor vigente de la institución, que un evento ya con proveedor conserva). {@code section}: nulo = sin cambio (al crear, sin unidad).
     */
    public record Spec(UUID courseId, String title, String description, Instant startsAt, Integer durationMinutes, String timezone,
                       String locationKind, String locationUrl, String locationAddress, UUID coverAssetId, Recurrence recurrence, AudienceChange audience,
                       String meetingProvider, SectionChange section) { }
    /**
     * La audiencia pedida, completa: {@code cohortId} nulo = sin cohorte (todo el curso o toda la institución), {@code groupId} nulo = sin
     * paralelo. A lo sumo uno de los dos; pedir los dos es 422 {@code EVENT_GROUP_INVALID}.
     */
    public record AudienceChange(UUID cohortId, UUID groupId) { }
    /** La unidad (sección del curso) pedida: {@code sectionId} nulo = sin unidad. */
    public record SectionChange(UUID sectionId) { }

    private final EventStore store; private final SeriesStore seriesStore; private final EventAccess access; private final Courses courses; private final UserAccounts users;
    private final Assets assets; private final CalendarClock clock; private final EventNotifier notifier; private final AttendanceStore attendance;
    private final EventCohorts eventCohorts; private final EventGroups eventGroups; private final Cohorts cohorts; private final CourseGroups courseGroups; private final Materials materials; private final TenantLookup tenants;
    private final RecordingStore recordings; private final TransactionTemplate isolated; private final NexoraConfigProvider nexora;

    public EventService(EventStore store, SeriesStore seriesStore, EventAccess access, Courses courses, UserAccounts users, Assets assets, CalendarClock clock,
                        EventNotifier notifier, AttendanceStore attendance, EventCohorts eventCohorts, EventGroups eventGroups, Cohorts cohorts,
                        CourseGroups courseGroups, Materials materials,
                        TenantLookup tenants, RecordingStore recordings, PlatformTransactionManager txm, NexoraConfigProvider nexora) {
        this.store = store; this.seriesStore = seriesStore; this.access = access; this.courses = courses; this.users = users; this.assets = assets; this.clock = clock; this.notifier = notifier;
        this.attendance = attendance; this.eventCohorts = eventCohorts; this.eventGroups = eventGroups; this.cohorts = cohorts;
        this.courseGroups = courseGroups; this.materials = materials; this.tenants = tenants;
        this.recordings = recordings;
        this.nexora = nexora;
        this.isolated = new TransactionTemplate(txm);
        this.isolated.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional
    public EventView create(Spec s) {
        if (s.courseId() == null) access.requireCreateInInstitution(); else access.requireCreateInCourse(s.courseId());
        access.requireCourseWritable(s.courseId());
        requireWeekdays(s.recurrence());
        Instant now = clock.now();
        EventRules.requireWindow(s.startsAt(), now);
        EventRules.requireDuration(s.durationMinutes() == null ? -1 : s.durationMinutes());
        String provider = EventRules.requireMeetingProvider(s.meetingProvider(), s.locationKind());
        if (provider != null) requireMeetingsEnabled();
        provider = resolveProvider(provider, null);
        UUID id = UUID.randomUUID();
        // Con reunión en la plataforma la URL la fija el servidor (con el id del evento); la que llegue se ignora.
        String[] loc = provider != null ? new String[] { meetingUrl(id), null }
                : EventRules.requireLocation(s.locationKind(), s.locationUrl(), s.locationAddress());
        requireCover(s.coverAssetId());
        UUID group = s.audience() == null ? null : eventGroups.requireValid(s.courseId(), s.audience().cohortId(), s.audience().groupId());
        UUID cohort = s.audience() == null ? null : eventCohorts.requireValid(s.courseId(), s.audience().cohortId());
        UUID section = s.section() == null ? null : requireSection(s.courseId(), s.section().sectionId(), now);
        var row = new EventStore.Row(id, s.courseId(), EventRules.requireTitle(s.title()), EventRules.description(s.description()), s.startsAt(),
                s.durationMinutes(), EventRules.requireZone(s.timezone()), s.locationKind(), loc[0], loc[1], s.coverAssetId(), access.currentUser(),
                null, null, 0, null, null, null, false, cohort, group, section, provider, null, null);
        if (s.recurrence() == null) {
            store.insert(row);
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
        UUID seriesId = seriesStore.insert(s.courseId(), rule, row.timezone(), local.toLocalDate(), row.createdBy(), row.cohortId(), row.groupId());
        UUID firstId = null;
        for (LocalDate d : days) {
            UUID id = insertOccurrence(row, seriesId, d, local.toLocalTime(), zone);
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

    /** Alcance de una edición de una ocurrencia: solo esa fila, o toda la serie (sus ocurrencias futuras y no desprendidas). */
    public enum Scope {
        THIS, ALL;
        /** Desconocido ⇒ 422 {@code EVENT_SCOPE_INVALID}. */
        public static Scope parse(String v) {
            for (Scope s : values()) if (s.name().equals(v)) return s;
            throw new DomainException(ErrorCode.EVENT_SCOPE_INVALID);
        }
    }

    /**
     * Edita un evento. {@code THIS}: esa fila (si es de una serie, queda desprendida); ni la regla ni la audiencia (cohorte o paralelo) de una serie se cambian así. {@code ALL} sin serie:
     * igual que THIS, o lo convierte en serie si trae regla. {@code ALL} con serie: desplaza o regenera (ver {@link #updateSeries}). Editar no avisa.
     */
    @Transactional
    public EventView update(UUID id, Spec p, Scope scope) {
        EventStore.Row e = require(id);
        if (!access.canEdit(e)) throw new DomainException(ErrorCode.FORBIDDEN);
        if (!(e.seriesId() != null && scope == Scope.ALL)) access.requireCourseWritable(e.courseId());   // «Todos» de una serie: tras requireEditsSeries
        if (scope == Scope.THIS && p.recurrence() != null) throw new DomainException(ErrorCode.EVENT_SCOPE_INVALID);
        requireWeekdays(p.recurrence());
        Instant now = clock.now();
        if (e.seriesId() == null) return p.recurrence() != null ? convertToSeries(e, p, now) : save(e, applyChanges(e, p, now), now);
        // Toda edición de una ocurrencia bloquea antes su serie: las de toda la serie se serializan entre sí y con las de una sola. La fila
        // se relee bajo el bloqueo, porque otra edición pudo moverla o borrarla mientras se esperaba.
        SeriesStore.SeriesRow series = seriesStore.lockForUpdate(e.seriesId()).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        e = require(id);
        if (scope == Scope.ALL) requireEditsSeries(e, series);
        if (scope == Scope.THIS) {
            // La audiencia de una serie es una sola: la cohorte o el paralelo de una ocurrencia solo cambia con «Todos» (R1).
            if (p.audience() != null) throw new DomainException(ErrorCode.EVENT_SCOPE_INVALID);
            EventStore.Row next = applyChanges(e, p, now);
            return save(e, next.withSeries(next.seriesId(), next.seriesDate(), true), now);
        }
        return updateSeries(e, p, series, now);
    }

    /**
     * «Todos» actúa sobre las ocurrencias futuras de la serie, que tienen la audiencia ACTUAL de la serie y no la de la fila abierta (una
     * pasada conserva su paralelo viejo). Quien edita debe poder editar con esa audiencia; si no, 404 como si no existiera.
     */
    private void requireEditsSeries(EventStore.Row opened, SeriesStore.SeriesRow series) {
        if (!access.canEdit(opened.withAudience(series.cohortId(), series.groupId()))) throw new DomainException(ErrorCode.NOT_FOUND);
        access.requireCourseWritable(opened.courseId());
    }

    /** Evento suelto ⇒ primera ocurrencia de una serie nueva anclada en su día local; se añaden los días siguientes que aún no pasaron. */
    private EventView convertToSeries(EventStore.Row e, Spec p, Instant now) {
        EventStore.Row next = applyChanges(e, p, now);
        ZoneId zone = ZoneId.of(next.timezone());
        LocalDateTime local = LocalDateTime.ofInstant(next.startsAt(), zone);
        LocalDate anchor = local.toLocalDate();
        Recurrence rule = p.recurrence().withStartDay(anchor);
        List<LocalDate> days = upcoming(OccurrenceGenerator.dates(rule, anchor, Set.of()), anchor, local.toLocalTime(), zone, now);
        UUID seriesId = seriesStore.insert(e.courseId(), rule, next.timezone(), anchor, e.createdBy(), next.cohortId(), next.groupId());
        write(e, next, now);
        // Dos conversiones simultáneas del mismo evento: la segunda espera el bloqueo de la fila, ya no la encuentra suelta y se deshace entera.
        if (!store.attachToSeries(e.id(), seriesId, anchor)) throw new DomainException(ErrorCode.CONFLICT);
        for (LocalDate d : days) insertOccurrence(next, seriesId, d, local.toLocalTime(), zone);
        return view(store.find(e.id()).orElseThrow());
    }

    /**
     * Toda la serie, con la serie ya bloqueada. La fila editada vuelve a la serie aunque estuviera desprendida. Se regenera si cambia la
     * regla (comparada ya normalizada con el día original), el día local del evento editado o la zona (la que venga en el PATCH frente a la
     * de la serie: una edición «solo este» pudo cambiar la de la fila); si no, se copia el contenido conservando los ids (ver {@link #shift}).
     * Una audiencia pedida (cohorte o paralelo) se escribe antes en la serie y en todas sus ocurrencias desde ahora, desprendidas incluidas
     * (R2): no regenera, y las pasadas conservan la suya; la editada también la recibe. Solo se valida si cambia la de la SERIE (R3): pedir
     * la que ya tiene no se revalida aunque la editada (p. ej. una pasada) tenga otra.
     * Sin audiencia pedida, la de la serie es la que manda: lo que se regenere nace con ella, no con la de la editada (una pasada puede
     * conservar una anterior).
     */
    private EventView updateSeries(EventStore.Row e, Spec p, SeriesStore.SeriesRow series, Instant now) {
        EventStore.Row next = applyChanges(e, withoutAudience(p), now).withSeries(e.seriesId(), e.seriesDate(), false);
        UUID seriesCohort = series.cohortId(), seriesGroup = series.groupId();
        if (p.audience() != null) {
            seriesCohort = p.audience().cohortId();
            seriesGroup = p.audience().groupId();
            // El paralelo se valida siempre que cambie o venga con cohorte (a lo sumo una audiencia limitada); la cohorte, solo si cambia.
            if (!Objects.equals(seriesGroup, series.groupId()) || seriesCohort != null) eventGroups.requireValid(e.courseId(), seriesCohort, seriesGroup);
            if (!Objects.equals(seriesCohort, series.cohortId())) eventCohorts.requireValid(e.courseId(), seriesCohort);
            next = next.withAudience(seriesCohort, seriesGroup);
            seriesStore.setAudience(series.id(), seriesCohort, seriesGroup);
            store.setAudienceFrom(series.id(), now, seriesCohort, seriesGroup);
        }
        // La unidad pedida con «Todos» (ya validada en applyChanges si cambia) la reciben también las ocurrencias futuras no desprendidas,
        // como el título: una desprendida conserva la suya.
        if (p.section() != null) store.setSectionFrom(series.id(), now, next.sectionId());
        LocalDate originalDay = LocalDate.ofInstant(e.startsAt(), ZoneId.of(e.timezone()));
        ZoneId zone = ZoneId.of(next.timezone());
        LocalDateTime local = LocalDateTime.ofInstant(next.startsAt(), zone);
        boolean ruleChanged = p.recurrence() != null && !p.recurrence().withStartDay(originalDay).equals(series.rule());
        boolean zoneChanged = p.timezone() != null && !next.timezone().equals(series.timezone());
        boolean regenerate = ruleChanged || !local.toLocalDate().equals(originalDay) || zoneChanged;
        return regenerate ? regenerate(e, next, ruleChanged ? p.recurrence() : null, series, seriesCohort, seriesGroup, originalDay, local, zone, now)
                : shift(e, next, p, series, now);
    }

    /** {@code p} sin audiencia: la de una serie la resuelve {@link #updateSeries} frente a la serie, no frente a la fila editada. */
    private static Spec withoutAudience(Spec p) {
        return p.audience() == null ? p : new Spec(p.courseId(), p.title(), p.description(), p.startsAt(), p.durationMinutes(), p.timezone(),
                p.locationKind(), p.locationUrl(), p.locationAddress(), p.coverAssetId(), p.recurrence(), null, p.meetingProvider(), p.section());
    }

    /**
     * Misma regla, mismo día y misma zona: cada ocurrencia futura no desprendida recibe los campos editados. Solo si la hora del evento
     * editado cambió de verdad pasan todas a esa hora de pared (en la zona de la serie) en su propio día; si no, cada una conserva su
     * inicio (una desprendida que ya estaba a otra hora no arrastra a las demás).
     */
    private EventView shift(EventStore.Row e, EventStore.Row next, Spec p, SeriesStore.SeriesRow series, Instant now) {
        write(e, next, now);
        boolean timeChanged = !next.startsAt().equals(e.startsAt());
        ZoneId zone = ZoneId.of(series.timezone());
        LocalTime time = LocalDateTime.ofInstant(next.startsAt(), zone).toLocalTime();
        for (EventStore.Row o : store.futureOfSeries(series.id(), now)) {
            if (o.detached() || o.id().equals(e.id())) continue;
            EventStore.Row moved = copyEdited(o, next, p, timeChanged ? OccurrenceGenerator.at(o.seriesDate(), time, zone) : o.startsAt());
            EventRules.requireWindow(moved.startsAt(), now);
            write(o, visibleChange(o, moved) ? moved.withSequence(o.sequence() + 1) : moved, now);
        }
        return view(store.find(e.id()).orElseThrow());
    }

    /**
     * El evento editado es el ancla nueva y la regeneración se aplica desde él: las ocurrencias anteriores (pasadas o futuras) se quedan.
     * La regla y los huecos se calculan y validan antes de escribir (una regla inválida no borra nada). Sin regla nueva ({@code newRule}
     * nulo), una regla por {@code count} se reescala para que el total planificado no cambie (ver {@link #rescaled}); con regla nueva,
     * {@code count} cuenta desde el ancla. Las futuras no desprendidas desde la editada (o desde su hora nueva, si es anterior) se borran
     * antes de escribirla, para que su día nuevo no choque con la ocurrencia que lo ocupaba (UNIQUE (series_id, series_date)); si ese día
     * lo sigue ocupando una fila que se queda (anterior, desprendida o pasada), 409 y la transacción se deshace. Después se insertan los
     * días generados que no ocupe ya una fila que queda. Lo regenerado nace con {@code seriesCohort} o {@code seriesGroup} (la audiencia de
     * la serie tras la edición), y el ancla también si queda en el futuro; un ancla que sigue en el pasado conserva la suya (R2).
     */
    private EventView regenerate(EventStore.Row e, EventStore.Row next, Recurrence newRule, SeriesStore.SeriesRow series, UUID seriesCohort,
                                 UUID seriesGroup, LocalDate originalDay, LocalDateTime local, ZoneId zone, Instant now) {
        if (!next.startsAt().isBefore(now)) next = next.withAudience(seriesCohort, seriesGroup);
        LocalDate anchor = local.toLocalDate();
        Recurrence rule = (newRule != null ? newRule : rescaled(series, originalDay, anchor)).withStartDay(anchor);
        List<LocalDate> days = upcoming(OccurrenceGenerator.dates(rule, anchor, series.excludedDates()), anchor, local.toLocalTime(), zone, now);
        Instant from = e.startsAt().isBefore(next.startsAt()) ? e.startsAt() : next.startsAt();
        store.deleteFutureOfSeries(series.id(), from.isAfter(now) ? from : now, true, e.id());
        Set<LocalDate> taken = store.allOfSeries(series.id()).stream().filter(r -> !r.id().equals(e.id()))
                .map(EventStore.Row::seriesDate).collect(Collectors.toCollection(HashSet::new));
        if (taken.contains(anchor)) throw new DomainException(ErrorCode.CONFLICT);
        taken.add(anchor);
        seriesStore.updateRule(series.id(), rule, next.timezone(), anchor);
        write(e, next.withSeries(series.id(), anchor, false), now);
        EventStore.Row content = next.withAudience(seriesCohort, seriesGroup);
        for (LocalDate d : days) if (!taken.contains(d)) insertOccurrence(content, series.id(), d, local.toLocalTime(), zone);
        return view(store.find(e.id()).orElseThrow());
    }

    /**
     * La regla de la serie para regenerar sin regla nueva (solo cambió el día o la zona). Con fin por {@code count}, este pasa a contar desde
     * el ancla nuevo descontando los huecos de la regla vieja (desde su {@code start_date}, excluidos incluidos) anteriores al primer día que
     * se regenera, el original o el nuevo si es anterior (los que se quedan); mínimo 1. Así el total planificado no cambia.
     */
    private static Recurrence rescaled(SeriesStore.SeriesRow series, LocalDate originalDay, LocalDate anchor) {
        Recurrence r = series.rule();
        if (r.count() == null) return r;
        LocalDate firstRegenerated = anchor.isBefore(originalDay) ? anchor : originalDay;
        int before = OccurrenceGenerator.slotsBefore(r, series.startDate(), firstRegenerated);
        return new Recurrence(r.freq(), r.interval(), r.weekdays(), r.until(), Math.max(1, r.count() - before));
    }

    /** Los días posteriores al ancla cuyo hueco aún no pasó, cada uno dentro de la ventana de la fase 1 (si no, 422). */
    private static List<LocalDate> upcoming(List<LocalDate> days, LocalDate anchor, LocalTime time, ZoneId zone, Instant now) {
        List<LocalDate> out = days.stream().filter(d -> d.isAfter(anchor) && !OccurrenceGenerator.at(d, time, zone).isBefore(now)).toList();
        for (LocalDate d : out) EventRules.requireWindow(OccurrenceGenerator.at(d, time, zone), now);
        return out;
    }

    /** Cada ocurrencia nace con su propio id y, si lleva reunión en la plataforma, con su propia URL (una reunión perezosa por ocurrencia). */
    private UUID insertOccurrence(EventStore.Row content, UUID seriesId, LocalDate day, LocalTime time, ZoneId zone) {
        UUID id = UUID.randomUUID();
        boolean platform = content.meetingProvider() != null;
        return store.insert(new EventStore.Row(id, content.courseId(), content.title(), content.description(), OccurrenceGenerator.at(day, time, zone),
                content.durationMinutes(), content.timezone(), content.locationKind(), platform ? meetingUrl(id) : content.locationUrl(),
                platform ? null : content.locationAddress(), content.coverAssetId(), content.createdBy(), null, null, 0, null, seriesId, day, false,
                content.cohortId(), content.groupId(), content.sectionId(), content.meetingProvider(), null, null));
    }

    /**
     * La fila {@code e} con los cambios de {@code p} validados, sin escribir; {@code sequence + 1} si el cambio es visible. La cohorte solo
     * se valida si cambia (R3): una que dejó de ser elegible se conserva mientras no se toque. La audiencia pedida reemplaza a la anterior
     * entera: pedir un paralelo en un evento con cohorte la quita (equivale a {@code cohortId} nulo); pedir cohorte y paralelo a la vez es 422 {@code EVENT_GROUP_INVALID}.
     */
    private EventStore.Row applyChanges(EventStore.Row e, Spec p, Instant now) {
        Instant startsAt = p.startsAt() != null ? p.startsAt() : e.startsAt();
        int duration = p.durationMinutes() != null ? p.durationMinutes() : e.durationMinutes();
        String kind = p.locationKind() != null ? p.locationKind() : e.locationKind();
        boolean sameKind = kind.equals(e.locationKind());
        // Proveedor: nulo = el que tenía; vacío = quitarlo. Activarlo en un evento que no lo tenía exige el interruptor de la institución
        // (uno ya activado sigue editable aunque se apague después).
        String requested = p.meetingProvider();
        String provider = EventRules.requireMeetingProvider(requested == null ? e.meetingProvider() : requested, kind);
        if (provider != null && e.meetingProvider() == null) requireMeetingsEnabled();
        provider = resolveProvider(provider, e.meetingProvider());
        // Al quitar la reunión, la URL de la plataforma no se conserva: hace falta la que mande el cuerpo.
        boolean dropping = provider == null && e.meetingProvider() != null;
        String url = p.locationUrl() != null ? p.locationUrl() : (sameKind && !dropping ? e.locationUrl() : null);
        String address = p.locationAddress() != null ? p.locationAddress() : (sameKind ? e.locationAddress() : null);
        EventRules.requireWindow(startsAt, now);
        EventRules.requireDuration(duration);
        String[] loc = provider != null ? new String[] { meetingUrl(e.id()), null } : EventRules.requireLocation(kind, url, address);
        if (p.coverAssetId() != null && !p.coverAssetId().equals(e.coverAssetId())) requireCover(p.coverAssetId());
        UUID group = p.audience() == null || Objects.equals(p.audience().groupId(), e.groupId()) && p.audience().cohortId() == null ? e.groupId()
                : eventGroups.requireValid(e.courseId(), p.audience().cohortId(), p.audience().groupId());
        UUID cohort = p.audience() == null || Objects.equals(p.audience().cohortId(), e.cohortId()) ? e.cohortId()
                : eventCohorts.requireValid(e.courseId(), p.audience().cohortId());
        UUID section = p.section() == null || Objects.equals(p.section().sectionId(), e.sectionId()) ? e.sectionId()
                : requireSection(e.courseId(), p.section().sectionId(), now);
        var next = new EventStore.Row(e.id(), e.courseId(), p.title() != null ? EventRules.requireTitle(p.title()) : e.title(),
                p.description() != null ? EventRules.description(p.description()) : e.description(), startsAt, duration,
                p.timezone() != null ? EventRules.requireZone(p.timezone()) : e.timezone(), kind, loc[0], loc[1],
                p.coverAssetId() != null ? p.coverAssetId() : e.coverAssetId(), e.createdBy(), e.createdAt(), e.updatedAt(),
                e.sequence(), e.reminderSentAt(), e.seriesId(), e.seriesDate(), e.detached(), cohort, group, section, provider, e.meetingId(), e.meetingLiveSince());
        return visibleChange(e, next) ? next.withSequence(e.sequence() + 1) : next;
    }

    /** {@code o} con los campos que vinieron en {@code p}, tal como quedaron validados en {@code next}, y el inicio {@code startsAt}. */
    private EventStore.Row copyEdited(EventStore.Row o, EventStore.Row next, Spec p, Instant startsAt) {
        boolean providerChanged = p.meetingProvider() != null;
        boolean location = providerChanged || p.locationKind() != null || p.locationUrl() != null || p.locationAddress() != null;
        // PLATFORM never rewrites an occurrence that already has a provider (it only gives one to those that have none).
        boolean platform = providerChanged && EventRules.PLATFORM.equals(p.meetingProvider());
        // PLATFORM on an occurrence that has none gives it the institution's current provider (not the edited occurrence's, which may be older).
        String provider = !providerChanged ? o.meetingProvider() : !platform ? next.meetingProvider()
                : o.meetingProvider() != null ? o.meetingProvider() : resolveProvider(EventRules.PLATFORM, null);
        // Cada ocurrencia con reunión en la plataforma conserva su propia URL (con su id), no la de la editada.
        String url = provider != null ? meetingUrl(o.id()) : location ? next.locationUrl() : o.locationUrl();
        String address = provider != null ? null : location ? next.locationAddress() : o.locationAddress();
        return new EventStore.Row(o.id(), o.courseId(), p.title() != null ? next.title() : o.title(), p.description() != null ? next.description() : o.description(),
                startsAt, p.durationMinutes() != null ? next.durationMinutes() : o.durationMinutes(), p.timezone() != null ? next.timezone() : o.timezone(),
                location ? next.locationKind() : o.locationKind(), url, address, p.coverAssetId() != null ? next.coverAssetId() : o.coverAssetId(),
                o.createdBy(), o.createdAt(), o.updatedAt(), o.sequence(), o.reminderSentAt(), o.seriesId(), o.seriesDate(), o.detached(),
                p.audience() != null ? next.cohortId() : o.cohortId(), p.audience() != null ? next.groupId() : o.groupId(), p.section() != null ? next.sectionId() : o.sectionId(), provider, o.meetingId(), o.meetingLiveSince());
    }

    /**
     * La unidad de un evento: una sección del curso del evento ({@code sectionId} nulo = sin unidad). Un evento de institución no lleva unidad,
     * y una sección inexistente, de otra institución (la RLS la oculta) o de otro curso ⇒ 422 {@code VALIDATION}.
     */
    private UUID requireSection(UUID courseId, UUID sectionId, Instant now) {
        if (sectionId == null) return null;
        if (courseId == null) throw new DomainException(ErrorCode.VALIDATION);
        boolean ok = materials.section(sectionId, now).filter(ref -> ref.courseId().equals(courseId)).isPresent();
        if (!ok) throw new DomainException(ErrorCode.VALIDATION);
        return sectionId;
    }

    /**
     * Function: resolveProvider
     *
     * Turns the validated request into the provider the event will store. {@code PLATFORM} means "the institution's current provider"
     * for an event that has none yet; an event that already has one keeps it, so changing the institution's provider never rewrites
     * existing events. Adopting {@code NEXORA} (new or explicit) requires Nexora connected; keeping a NEXORA event does not, so it stays
     * editable if Nexora is disconnected afterwards.
     *
     * Parameters:
     *
     *    requested - Output of {@code EventRules.requireMeetingProvider}: null, REALTIMEKIT, NEXORA or PLATFORM.
     *    existing  - The provider the event already stores; null if it has none.
     *
     * Returns:
     *
     *    Null (no meeting), {@code REALTIMEKIT} or {@code NEXORA}.
     *
     * Throws:
     *
     *    DomainException with {@code MEETINGS_NOT_CONFIGURED} (409) if the result is NEXORA, newly adopted, and Nexora is not configured.
     */
    private String resolveProvider(String requested, String existing) {
        if (requested == null) return null;
        String provider = EventRules.PLATFORM.equals(requested) ? (existing != null ? existing : materials.meetingsProvider()) : requested;
        if (EventRules.NEXORA.equals(provider) && !provider.equals(existing) && !nexora.current().isConfigured())
            throw new DomainException(ErrorCode.MEETINGS_NOT_CONFIGURED);
        return provider;
    }

    /** Reunión en la plataforma ⇒ 409 {@code MEETINGS_NOT_ENABLED} si la institución no la tiene activada. */
    private void requireMeetingsEnabled() {
        if (!materials.meetingsEnabled()) throw new DomainException(ErrorCode.MEETINGS_NOT_ENABLED);
    }

    /** La URL de entrada a la reunión de un evento: la página de la plataforma, con el host principal de la institución. */
    private String meetingUrl(UUID eventId) {
        return "https://" + tenants.require().primaryHostname() + "/meet/" + eventId;
    }

    /** Cambio que el calendario personal debe ver (hora, duración o lugar): sube {@code sequence} del {@code .ics}. */
    private static boolean visibleChange(EventStore.Row before, EventStore.Row after) {
        return !after.startsAt().equals(before.startsAt()) || after.durationMinutes() != before.durationMinutes()
                || !after.locationKind().equals(before.locationKind()) || !Objects.equals(after.locationUrl(), before.locationUrl())
                || !Objects.equals(after.locationAddress(), before.locationAddress());
    }

    private EventView save(EventStore.Row before, EventStore.Row next, Instant now) {
        write(before, next, now);
        return view(store.find(next.id()).orElseThrow());
    }

    /**
     * Escribe la fila (404 si otra transacción la borró mientras tanto). Si cambió la hora de un evento ya recordado que sigue en el
     * futuro, se desarma el recordatorio: si queda dentro del aviso previo, la siguiente pasada lo reenvía con la hora nueva; si queda
     * más lejos, saldrá por el camino normal.
     */
    private void write(EventStore.Row before, EventStore.Row next, Instant now) {
        // La reunión del proveedor lleva la duración y la ventana del evento: si cambian, o se quita o cambia el proveedor, la próxima entrada crea otra.
        // Se anula sin mirar el meetingId leído antes, que una entrada concurrente pudo haber fijado ya. Va antes del UPDATE: la referencia de
        // Nexora solo puede existir en un evento NEXORA (CHECK), así que debe borrarse antes de que el proveedor deje de serlo.
        if (!next.startsAt().equals(before.startsAt()) || next.durationMinutes() != before.durationMinutes()
                || (next.meetingProvider() == null && before.meetingProvider() != null)
                || (next.meetingProvider() != null && before.meetingProvider() != null && !next.meetingProvider().equals(before.meetingProvider()))) store.clearMeeting(next.id());
        if (!store.update(next)) throw new DomainException(ErrorCode.NOT_FOUND);
        if (!next.startsAt().equals(before.startsAt()) && before.reminderSentAt() != null && next.startsAt().isAfter(now)) store.clearReminder(next.id());
    }

    /** «Semanal sin días» ⇒ 422; se comprueba con la regla tal como llega, antes de añadirle el día de inicio. */
    private static void requireWeekdays(Recurrence r) {
        if (r != null && r.freq() == Recurrence.Freq.WEEKLY && r.weekdays().isEmpty()) throw new DomainException(ErrorCode.EVENT_RECURRENCE_INVALID);
    }

    /**
     * Borra un evento. {@code THIS}: esa fila; si era de una serie, su día queda excluido para que una regeneración no lo resucite, y si
     * era la última la serie desaparece. {@code ALL} con serie: todas las ocurrencias futuras (también las desprendidas); las pasadas se
     * quedan y la serie termina en la última, o desaparece si no queda ninguna. {@code ALL} sin serie es lo mismo que {@code THIS}. Una fila
     * de serie bloquea antes su serie, como las ediciones. Avisa una sola vez, tras el commit, y solo si lo borrado era futuro.
     */
    @Transactional
    public void delete(UUID id, Scope scope) {
        EventStore.Row e = require(id);
        if (!access.canEdit(e)) throw new DomainException(ErrorCode.FORBIDDEN);
        if (!(e.seriesId() != null && scope == Scope.ALL)) access.requireCourseWritable(e.courseId());   // «Todos» de una serie: tras requireEditsSeries
        Instant now = clock.now();
        if (e.seriesId() == null) {
            List<UUID> orphans = recordings.unpublishedAssetIds(List.of(e.id()));
            deleteRow(e);
            deleteAssetsAfterCommit(orphans);
            if (!e.startsAt().isBefore(now)) notifier.cancelled(e, null);
            return;
        }
        UUID seriesId = e.seriesId();
        // Se relee la fila bajo el bloqueo: otro borrado o edición pudo adelantarse mientras se esperaba.
        SeriesStore.SeriesRow series = seriesStore.lockForUpdate(seriesId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        e = require(id);
        if (scope == Scope.ALL) requireEditsSeries(e, series);
        if (scope == Scope.THIS) {
            List<UUID> orphans = recordings.unpublishedAssetIds(List.of(e.id()));
            deleteRow(e);
            deleteAssetsAfterCommit(orphans);
            seriesStore.addExcluded(seriesId, e.seriesDate());
            if (store.countOfSeries(seriesId) == 0) seriesStore.delete(seriesId);
            if (!e.startsAt().isBefore(now)) notifier.cancelled(e, null);
            return;
        }
        List<EventStore.Row> future = store.futureOfSeries(seriesId, now);
        List<UUID> orphans = recordings.unpublishedAssetIds(future.stream().map(EventStore.Row::id).toList());
        store.deleteFutureOfSeries(seriesId, now, false, null);
        deleteAssetsAfterCommit(orphans);
        if (store.countOfSeries(seriesId) == 0) seriesStore.delete(seriesId);
        else seriesStore.endAt(seriesId, store.lastOfSeries(seriesId).orElseThrow().seriesDate());
        // Un solo aviso, el de la primera futura; si caen más, {1} lo dice para que no parezca una sola clase.
        if (!future.isEmpty()) notifier.cancelled(future.get(0), future.size() > 1 ? " · se cancelan también las siguientes de la serie (" + (future.size() - 1) + ")" : null);
    }

    private void deleteRow(EventStore.Row e) {
        if (!store.delete(e.id())) throw new DomainException(ErrorCode.NOT_FOUND);
    }

    /**
     * Los assets de las grabaciones sin publicar de eventos ya borrados (sus filas cayeron con el evento): sin esto quedarían huérfanos. Se
     * borran TRAS el commit del borrado del evento, cada uno en su propia transacción: si uno no se puede borrar (p. ej. ya es el vídeo de un
     * curso, FK) o falla el almacenamiento, ese asset se queda como está y el evento sigue borrado. Solo se registra la clase del error y el id.
     */
    private void deleteAssetsAfterCommit(List<UUID> assetIds) {
        if (assetIds.isEmpty()) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (UUID assetId : assetIds) {
                    try {
                        isolated.executeWithoutResult(s -> assets.delete(assetId));
                    } catch (RuntimeException ex) {
                        log.warn("No se pudo borrar el asset {} de una grabación del evento borrado ({})", assetId, ex.getClass().getSimpleName());
                    }
                }
            }
        });
    }

    /**
     * Lo que baja el {@code .ics} de «toda la serie»: sus ocurrencias futuras que el usuario ve (una pasada puede conservar otra cohorte que
     * las futuras, R2); sin serie o sin futuras visibles, solo el evento. 404 si no se puede ver.
     */
    @Transactional(readOnly = true)
    public List<EventStore.Row> seriesForIcs(UUID id) {
        EventAudience.Viewer v = access.viewer();
        EventStore.Row e = require(id, v);
        if (e.seriesId() == null) return List.of(e);
        List<EventStore.Row> future = store.futureOfSeries(e.seriesId(), clock.now()).stream().filter(access.visibleTo(v)).toList();
        return future.isEmpty() ? List.of(e) : future;
    }

    /** La portada, si la hay: un asset de esta institución (la RLS oculta los ajenos), READY y de propósito {@code EVENT_COVER}; si no, 422. */
    private void requireCover(UUID assetId) {
        if (assetId == null) return;
        boolean ok = assets.find(assetId)
                .filter(a -> "READY".equals(a.status()) && AssetPurpose.EVENT_COVER.name().equals(a.purpose())).isPresent();
        if (!ok) throw new DomainException(ErrorCode.EVENT_COVER_INVALID);
    }

    @Transactional(readOnly = true)
    public EventView get(UUID id) {
        EventAudience.Viewer v = access.viewer();
        return views(List.of(require(id, v)), v).get(0);
    }

    /** 404 si no existe o el usuario actual no puede verlo (no se distingue, como el resto de la plataforma). */
    public EventStore.Row require(UUID id) { return require(id, access.viewer()); }

    /** {@link #require(UUID)} con el {@code viewer} ya calculado en la petición. */
    EventStore.Row require(UUID id, EventAudience.Viewer v) {
        EventStore.Row e = store.find(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!access.canSee(e, v)) throw new DomainException(ErrorCode.NOT_FOUND);
        return e;
    }

    public EventView view(EventStore.Row e) { return views(List.of(e)).get(0); }

    /** {@link #views(List, EventAudience.Viewer)} calculando el {@code viewer} (caminos de un solo evento). */
    public List<EventView> views(List<EventStore.Row> rows) { return rows.isEmpty() ? List.of() : views(rows, access.viewer()); }

    /**
     * Vistas de una lista para el {@code viewer} de la petición: cada serie se lee una sola vez, la asistencia de todos los eventos y los
     * nombres de sus cohortes salen de UNA consulta cada uno y la audiencia se calcula una vez por curso y cohorte (curso {@code null} es la
     * institución). Cada unidad se lee una sola vez; una que los estudiantes aún no ven (borrador o programada) solo se muestra a quien puede
     * editar el evento.
     */
    List<EventView> views(List<EventStore.Row> rows, EventAudience.Viewer viewer) {
        if (rows.isEmpty()) return List.of();
        Map<UUID, SeriesView> seriesById = new HashMap<>();
        Map<UUID, AttendanceStore.Summary> summaries = attendance.summaries(rows.stream().map(EventStore.Row::id).toList(), viewer.userId());
        Map<UUID, String> cohortNames = cohorts.names(rows.stream().map(EventStore.Row::cohortId).filter(Objects::nonNull).collect(Collectors.toSet()));
        Map<UUID, String> groupNames = new HashMap<>();
        rows.stream().filter(r -> r.groupId() != null).map(EventStore.Row::courseId).distinct()
                .forEach(c -> courseGroups.of(c).forEach(g -> groupNames.put(g.id(), g.name())));
        Map<EventAccess.AudienceKey, Boolean> audience = new HashMap<>();
        Map<UUID, Optional<SectionRef>> sections = new HashMap<>();
        Set<UUID> readOnly = courses.readOnlyAmong(rows.stream().map(EventStore.Row::courseId).filter(Objects::nonNull).collect(Collectors.toSet()));
        Instant now = clock.now();
        return rows.stream().map(r -> {
            AttendanceStore.Summary s = summaries.getOrDefault(r.id(), AttendanceStore.Summary.NONE);
            boolean member = audience.computeIfAbsent(new EventAccess.AudienceKey(r.courseId(), r.cohortId(), r.groupId()), k -> access.isAudience(r, viewer));
            String cohortName = r.cohortId() == null ? null : cohortNames.get(r.cohortId());
            EventViews.CohortView cohort = cohortName == null ? null : new EventViews.CohortView(r.cohortId(), cohortName);
            String groupName = r.groupId() == null ? null : groupNames.get(r.groupId());
            EventViews.GroupView group = groupName == null ? null : new EventViews.GroupView(r.groupId(), groupName);
            boolean canEdit = access.canEdit(r, viewer);
            EventViews.SectionView section = r.sectionId() == null ? null
                    : sections.computeIfAbsent(r.sectionId(), id -> materials.section(id, now)).filter(ref -> ref.live() || canEdit)
                            .map(ref -> new EventViews.SectionView(ref.id(), ref.title(), ref.position())).orElse(null);
            return view(r, seriesById, new EventViews.Attendance(s.going(), s.notGoing(), s.mine(), member && now.isBefore(r.endsAt())), cohort,
                    group, section, canEdit && (r.courseId() == null || !readOnly.contains(r.courseId())), canEdit, now);
        }).toList();
    }

    private EventView view(EventStore.Row e, Map<UUID, SeriesView> seriesById, EventViews.Attendance attendance, EventViews.CohortView cohort,
                           EventViews.GroupView group, EventViews.SectionView section, boolean canEdit, boolean canViewAsEditor, Instant now) {
        String courseName = e.courseId() == null ? null : courses.find(e.courseId()).map(CourseView::fullName).orElse(null);
        String author = users.findById(e.createdBy()).map(UserAccount::displayName).orElse("");
        String cover = e.coverAssetId() == null ? null : assets.publicUrl(e.coverAssetId()).orElse(null);
        SeriesView series = e.seriesId() == null ? null : seriesById.computeIfAbsent(e.seriesId(), id -> seriesStore.find(id)
                .map(sr -> new SeriesView(sr.id(), sr.rule().freq().name(), sr.rule().interval(), sr.rule().dayCodes(), sr.rule().until(), sr.rule().count(),
                        sr.startDate()))
                .orElse(null));
        return new EventView(e.id(), e.courseId(), courseName, e.title(), e.description(), e.startsAt(), e.endsAt(), e.durationMinutes(), e.timezone(),
                e.locationKind(), e.locationUrl(), e.locationAddress(), cover, new Author(e.createdBy(), author), canEdit, canViewAsEditor, e.sequence(),
                series, e.detached(), attendance, cohort, meetingView(e, now), section, group);
    }

    private static EventViews.MeetingView meetingView(EventStore.Row e, Instant now) {
        if (e.meetingProvider() == null) return null;
        Instant opens = e.meetingOpensAt(), closes = e.meetingClosesAt();
        return new EventViews.MeetingView(e.meetingProvider(), e.meetingLiveSince() != null, !now.isBefore(opens) && !now.isAfter(closes), opens, closes);
    }
}
