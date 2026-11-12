package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.ItemCompleted;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.ProgressRecorder;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.Counts;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.CourseProgress;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.ItemState;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.ParticipantProgress;
import cloud.aulasvirtuales.lms.material.internal.ProgressViews.SectionProgress;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseItem;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseSection;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseItemRepository;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseSectionRepository;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Progreso del estudiante por ítem (spec 2026-10-13). Solo acumula quien está matriculado y no edita el curso. */
@Service
public class ProgressService implements ProgressRecorder {

    static final int MAX_PARTICIPANTS = 100;

    private final CourseItemRepository items;
    private final CourseSectionRepository sections;
    private final MaterialAccess access;
    private final Enrollments enrollments;
    private final CourseGroups groups;
    private final Permissions permissions;
    private final Videos videos;
    private final ItemProgressStore store;
    private final ApplicationEventPublisher events;

    public ProgressService(CourseItemRepository items, CourseSectionRepository sections, MaterialAccess access, Enrollments enrollments,
                           CourseGroups groups, Permissions permissions, Videos videos, ItemProgressStore store,
                           ApplicationEventPublisher events) {
        this.items = items;
        this.sections = sections;
        this.access = access;
        this.enrollments = enrollments;
        this.groups = groups;
        this.permissions = permissions;
        this.videos = videos;
        this.store = store;
        this.events = events;
    }

    // ------------------------------------------------------------------ escritura

    @Transactional
    public ItemState beat(UUID courseId, UUID itemId, int deltaSeconds, int position, Integer duration) {
        UUID me = learner(courseId);
        CourseItem item = liveItem(courseId, itemId);
        Instant now = Instant.now();
        store.ensure(me, itemId, courseId);
        ItemProgressStore.Row row = store.lock(me, itemId).orElseThrow();
        Integer known = knownDuration(item, row, duration);
        int delta = ProgressPolicy.effectiveDelta(deltaSeconds, row.lastBeatAt(), now);
        int watched = known == null ? row.watchedSeconds() + delta : Math.min(row.watchedSeconds() + delta, known);
        boolean done = row.completedAt() == null && known != null && ProgressPolicy.reachesThreshold(watched, known);
        int pos = ProgressPolicy.clampPosition(position, known);
        store.save(me, itemId, watched, pos, known, done ? now : null, done ? "AUTO" : null, now);
        if (done) completed(courseId, itemId, me);   // la fila está bloqueada: «done» ya es la transición
        return new ItemState(itemId, row.completedAt() != null || done, pos);
    }

    @Transactional
    public ItemState complete(UUID courseId, UUID itemId) {
        UUID me = learner(courseId);
        liveItem(courseId, itemId);
        store.ensure(me, itemId, courseId);
        if (store.markCompleted(me, itemId, Instant.now(), "MANUAL")) completed(courseId, itemId, me);
        return new ItemState(itemId, true, store.find(me, itemId).orElseThrow().lastPosition());
    }

    @Transactional
    public ItemState uncomplete(UUID courseId, UUID itemId) {
        UUID me = learner(courseId);
        liveItem(courseId, itemId);
        store.ensure(me, itemId, courseId);
        store.clearCompleted(me, itemId);
        return new ItemState(itemId, false, store.find(me, itemId).orElseThrow().lastPosition());
    }

    /** Un mensaje en el espacio de una actividad (ítem FORUM) completa ese ítem para quien lo publicó. */
    @Override
    @Transactional
    public void activityParticipated(UUID userId, UUID courseId, UUID itemId) {
        store.ensure(userId, itemId, courseId);
        if (store.markCompleted(userId, itemId, Instant.now(), "AUTO")) completed(courseId, itemId, userId);
    }

    /** Solo al pasar de no completado a completado, en la transacción del acto (los oyentes son síncronos). */
    private void completed(UUID courseId, UUID itemId, UUID userId) {
        events.publishEvent(new ItemCompleted(courseId, itemId, userId));
    }

    // ------------------------------------------------------------------ lectura

    @Transactional(readOnly = true)
    public CourseProgress mine(UUID courseId) {
        CourseView c = access.requireView(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        boolean tracked = !access.canEdit(c) && enrollments.isEnrolled(me, courseId);
        List<Live> live = liveItems(courseId);
        if (!tracked) return new CourseProgress(false, counts(0, live.size()), List.of(), List.of());
        Map<UUID, ItemProgressStore.Row> rows = store.byItem(courseId, me);
        List<ItemState> states = new ArrayList<>();
        Map<UUID, int[]> perSection = new LinkedHashMap<>();
        int done = 0;
        for (Live l : live) {
            ItemProgressStore.Row r = rows.get(l.item().getId());
            boolean completed = r != null && r.completedAt() != null;
            states.add(new ItemState(l.item().getId(), completed, r == null ? 0 : r.lastPosition()));
            int[] s = perSection.computeIfAbsent(l.section().getId(), k -> new int[2]);
            s[1]++;
            if (completed) { s[0]++; done++; }
        }
        List<SectionProgress> bySection = perSection.entrySet().stream()
                .map(en -> new SectionProgress(en.getKey(), counts(en.getValue()[0], en.getValue()[1]))).toList();
        return new CourseProgress(true, counts(done, live.size()), bySection, states);
    }

    /** % por estudiante para los {@code userIds} pedidos (máx. 100) que sean estudiantes que quien mira puede ver; el resto se omite sin revelar nada. */
    @Transactional(readOnly = true)
    public List<ParticipantProgress> participants(UUID courseId, Collection<UUID> userIds) {
        CourseView c = access.requireView(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        if (!permissions.has(me, Capabilities.ENROL_VIEW, c.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        if (userIds.size() > MAX_PARTICIPANTS) throw new DomainException(ErrorCode.VALIDATION);
        Set<UUID> visible = new HashSet<>(groups.visibleStudentIds(me, courseId, null));
        List<UUID> wanted = userIds.stream().filter(visible::contains).distinct().toList();
        Set<UUID> liveIds = new HashSet<>();
        liveItems(courseId).forEach(l -> liveIds.add(l.item().getId()));
        Map<UUID, Set<UUID>> done = store.completedByUser(courseId, wanted);
        List<ParticipantProgress> out = new ArrayList<>();
        for (UUID u : wanted) {
            Set<UUID> mine = new HashSet<>(done.getOrDefault(u, Set.of()));
            mine.retainAll(liveIds);
            out.add(new ParticipantProgress(u, mine.size(), liveIds.size(), ProgressPolicy.percent(mine.size(), liveIds.size())));
        }
        return out;
    }

    // ------------------------------------------------------------------ apoyo

    private record Live(CourseSection section, CourseItem item) { }

    /** Ítems vivos (publicados y con su sección viva) en orden de curso; las páginas de la fase 3 no cuentan. */
    private List<Live> liveItems(UUID courseId) {
        Instant now = Instant.now();
        Map<UUID, CourseSection> liveSections = new LinkedHashMap<>();
        for (CourseSection s : sections.findByCourseIdOrderByPositionAsc(courseId)) if (s.liveAt(now)) liveSections.put(s.getId(), s);
        List<Live> out = new ArrayList<>();
        for (CourseItem i : items.findByCourseIdOrderByPositionAsc(courseId)) {
            CourseSection s = liveSections.get(i.getSectionId());
            if (s != null && i.liveAt(now) && i.getKind() != ItemKind.PAGE) out.add(new Live(s, i));
        }
        return out;
    }

    /** Persona matriculada que no edita el curso; si no, 403 (un curso oculto o ajeno ya responde 404/403 en {@code requireView}). */
    private UUID learner(UUID courseId) {
        CourseView c = access.requireView(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        if (access.canEdit(c) || !enrollments.isEnrolled(me, courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
        return me;
    }

    private CourseItem liveItem(UUID courseId, UUID itemId) {
        CourseItem i = items.findById(itemId).filter(x -> x.getCourseId().equals(courseId))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        Instant now = Instant.now();
        CourseSection s = sections.findById(i.getSectionId()).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!s.liveAt(now) || !i.liveAt(now) || i.getKind() == ItemKind.PAGE) throw new DomainException(ErrorCode.NOT_FOUND);
        return i;
    }

    /** Duración conocida: la del vídeo; si falta, la ya guardada; si falta, la que manda el reproductor (1..86 400). */
    private Integer knownDuration(CourseItem item, ItemProgressStore.Row row, Integer sent) {
        if (item.getVideoId() != null) {
            Integer fromVideo = videos.find(item.getVideoId()).map(v -> v.durationSeconds()).orElse(null);
            if (fromVideo != null && fromVideo > 0) return Math.min(fromVideo, ProgressPolicy.MAX_DURATION_SECONDS);
        }
        if (row.durationSeconds() != null) return row.durationSeconds();
        if (sent != null && sent >= 1 && sent <= ProgressPolicy.MAX_DURATION_SECONDS) return sent;
        return null;
    }

    private static Counts counts(int done, int total) { return new Counts(done, total, ProgressPolicy.percent(done, total)); }
}
