package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.material.CourseCompletion;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseSection;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseItemRepository;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseItemRepository.RequirementRow;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseSectionRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link CourseCompletion} sobre el material: usa la misma regla de «vivo» que el progreso ({@link Publication#live}) y no depende de la sesión. */
@Service
class CourseCompletionQueries implements CourseCompletion {
    private final CourseItemRepository items;
    private final CourseSectionRepository sections;
    private final ItemProgressStore store;

    CourseCompletionQueries(CourseItemRepository items, CourseSectionRepository sections, ItemProgressStore store) {
        this.items = items;
        this.sections = sections;
        this.store = store;
    }

    @Override
    @Transactional(readOnly = true)
    public List<RequiredItem> requiredLiveItems(UUID courseId, Instant at) {
        Map<UUID, CourseSection> live = new HashMap<>();
        for (CourseSection s : sections.findByCourseIdOrderByPositionAsc(courseId)) {
            if (Publication.live(s.getStatus(), s.getPublishAt(), at)) live.put(s.getId(), s);
        }
        List<RequiredItem> out = new ArrayList<>();
        for (RequirementRow i : items.findCertificateRequirements(courseId)) {
            CourseSection s = live.get(i.sectionId());
            if (s == null || !Publication.live(i.status(), i.publishAt(), at)) continue;
            out.add(new RequiredItem(i.id(), s.getId(), i.kind(), i.title(), s.getPosition(), i.position()));
        }
        out.sort(Comparator.comparingInt(RequiredItem::sectionPosition).thenComparingInt(RequiredItem::position));
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Set<UUID>> completedItems(UUID courseId, Collection<UUID> userIds) {
        Map<UUID, Set<UUID>> done = store.completedByUser(courseId, userIds);
        Map<UUID, Set<UUID>> out = new HashMap<>();
        for (UUID u : userIds) out.put(u, new HashSet<>(done.getOrDefault(u, Set.of())));
        return out;
    }
}
