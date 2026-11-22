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

/**
 * Class: ProgressService
 *
 * Student progress per item (spec 2026-10-13). Only someone who is enrolled and does not edit the course accumulates ({@link #learner});
 * PAGE items and non-live ones do not count. Implements {@link ProgressRecorder}.
 *
 * An item is completed in three ways, which are recorded on the row ({@code completed_by}): {@code "AUTO"} on reaching the playback
 * threshold, {@code "MANUAL"} when the student marks it, and {@code "AUTO"} for participating in an activity. On going from not
 * completed to completed, {@code ItemCompleted} is published in the same transaction (the listeners are synchronous).
 */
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

    // ------------------------------------------------------------------ writes

    /**
     * Function: beat
     *
     * Playback heartbeat of a video: adds the seconds watched with the rules of {@link ProgressPolicy} (never more than what is plausible
     * given the real time elapsed), stores the position and completes the item if the threshold is reached and the duration is known.
     * The student's row is locked while this is decided, so the transition to completed happens only once.
     *
     * Parameters:
     *
     *    courseId     - Course of the item.
     *    itemId       - Video item.
     *    deltaSeconds - Seconds the player says it has played since the previous heartbeat (it is clamped).
     *    position     - Current playback position in seconds (clamped to the duration if known).
     *    duration     - Duration reported by the player; only used if neither the video nor the row knows it (1..86 400).
     *
     * Returns:
     *
     *    The item's state for the person.
     *
     * Throws:
     *
     *    DomainException with {@code FORBIDDEN} if not an enrolled student or if they edit the course; {@code NOT_FOUND} if the item is not live.
     */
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
        if (done) completed(courseId, itemId, me);   // the row is locked: "done" already is the transition
        return new ItemState(itemId, row.completedAt() != null || done, pos);
    }

    /**
     * Function: complete
     *
     * The student marks the item as completed by hand ({@code "MANUAL"}); if it already was, the event is not published again.
     */
    @Transactional
    public ItemState complete(UUID courseId, UUID itemId) {
        UUID me = learner(courseId);
        liveItem(courseId, itemId);
        store.ensure(me, itemId, courseId);
        if (store.markCompleted(me, itemId, Instant.now(), "MANUAL")) completed(courseId, itemId, me);
        return new ItemState(itemId, true, store.find(me, itemId).orElseThrow().lastPosition());
    }

    /**
     * Function: uncomplete
     *
     * The student unmarks the item as completed.
     */
    @Transactional
    public ItemState uncomplete(UUID courseId, UUID itemId) {
        UUID me = learner(courseId);
        liveItem(courseId, itemId);
        store.ensure(me, itemId, courseId);
        store.clearCompleted(me, itemId);
        return new ItemState(itemId, false, store.find(me, itemId).orElseThrow().lastPosition());
    }

    /**
     * Function: activityParticipated
     *
     * A message in an activity's space (FORUM item), or the submission of an assignment, completes that item for whoever participated
     * ({@code "AUTO"}). Idempotent.
     */
    @Override
    @Transactional
    public void activityParticipated(UUID userId, UUID courseId, UUID itemId) {
        store.ensure(userId, itemId, courseId);
        if (store.markCompleted(userId, itemId, Instant.now(), "AUTO")) completed(courseId, itemId, userId);
    }

    /** Only on going from not completed to completed, in the act's transaction (the listeners are synchronous). */
    private void completed(UUID courseId, UUID itemId, UUID userId) {
        events.publishEvent(new ItemCompleted(courseId, itemId, userId));
    }

    // ------------------------------------------------------------------ reads

    /**
     * Function: mine
     *
     * Progress of the authenticated person in the course: total, per section and per item. If the caller edits the course or is not
     * enrolled it returns {@code tracked = false} with the total at zero over the live items and no detail.
     */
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

    /**
     * Function: participants
     *
     * Progress percentage per student. Requires {@code enrol:view}. It only answers for the requested {@code userIds} (max.
     * {@link #MAX_PARTICIPANTS}, otherwise {@code VALIDATION}) that are students the viewer can see
     * ({@code CourseGroups.visibleStudentIds}); the rest are omitted without revealing anything. It counts only live items.
     */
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

    // ------------------------------------------------------------------ support

    private record Live(CourseSection section, CourseItem item) { }

    /**
     * Function: liveItems
     *
     * Live items (published and with a live section) in course order; the phase 3 pages do not count.
     */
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

    /**
     * Function: learner
     *
     * Enrolled person who does not edit the course; otherwise 403 (a hidden or foreign course already answers 404/403 in {@code requireView}).
     */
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

    /**
     * Function: knownDuration
     *
     * Known duration of the item: the video's (clamped to {@code MAX_DURATION_SECONDS}); if missing, the one already stored; if missing,
     * the one the player sends (1..86 400); if there is none, {@code null}.
     */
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
