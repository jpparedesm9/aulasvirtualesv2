package cloud.aulasvirtuales.lms.grading.internal;

import cloud.aulasvirtuales.lms.grading.ActivityGradeSource;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.Closed;
import cloud.aulasvirtuales.lms.grading.ActivityGrades;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Class: ActivityGradesFacade
 *
 * Joins the sources each activity registers (Spring injects the list): one call per source and each course's columns in
 * course order, section and then item (stable order: within a source its own is kept). No I/O of its own.
 */
@Component
class ActivityGradesFacade implements ActivityGrades {

    private static final Comparator<ActivityColumn> COURSE_ORDER =
            Comparator.comparingInt(ActivityColumn::sectionPosition).thenComparingInt(ActivityColumn::position);

    private final List<ActivityGradeSource> sources;

    ActivityGradesFacade(List<ActivityGradeSource> sources) { this.sources = List.copyOf(sources); }

    @Override
    public List<ActivityColumn> columns(UUID courseId, Instant now) {
        List<ActivityColumn> out = new ArrayList<>();
        for (ActivityGradeSource s : sources) out.addAll(s.columns(courseId, now));
        out.sort(COURSE_ORDER);
        return out;
    }

    @Override
    public Map<UUID, List<ActivityColumn>> columns(Collection<UUID> courseIds, Instant now) {
        Map<UUID, List<ActivityColumn>> out = new LinkedHashMap<>();
        if (courseIds.isEmpty()) return out;
        for (ActivityGradeSource s : sources) {
            s.columns(courseIds, now).forEach((course, cols) -> out.computeIfAbsent(course, k -> new ArrayList<>()).addAll(cols));
        }
        out.values().forEach(cols -> cols.sort(COURSE_ORDER));
        return out;
    }

    @Override
    public Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now) {
        Map<UUID, Map<UUID, ActivityCell>> out = new LinkedHashMap<>();
        for (UUID u : userIds) out.put(u, new HashMap<>());
        if (userIds.isEmpty()) return out;
        for (ActivityGradeSource s : sources) merge(out, s.cells(courseId, userIds, now));
        return out;
    }

    @Override
    public Map<UUID, Map<UUID, ActivityCell>> cellsOf(UUID userId, Collection<UUID> courseIds, Instant now) {
        Map<UUID, Map<UUID, ActivityCell>> out = new LinkedHashMap<>();
        if (courseIds.isEmpty()) return out;
        for (ActivityGradeSource s : sources) merge(out, s.cellsOf(userId, courseIds, now));
        return out;
    }

    @Override
    public List<Closed> closedBetween(Instant after, Instant upTo) {
        List<Closed> out = new ArrayList<>();
        for (ActivityGradeSource s : sources) out.addAll(s.closedBetween(after, upTo));
        return out;
    }

    private static void merge(Map<UUID, Map<UUID, ActivityCell>> into, Map<UUID, Map<UUID, ActivityCell>> from) {
        from.forEach((key, cells) -> into.computeIfAbsent(key, k -> new HashMap<>()).putAll(cells));
    }
}
