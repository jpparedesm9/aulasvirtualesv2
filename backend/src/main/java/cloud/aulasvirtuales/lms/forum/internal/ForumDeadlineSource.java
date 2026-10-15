package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.calendar.Deadline;
import cloud.aulasvirtuales.lms.calendar.DeadlineSource;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Fechas de las actividades del foro en el calendario: la entrega o, si no tiene, el cierre; solo ítems visibles para el usuario actual. */
@Component
class ForumDeadlineSource implements DeadlineSource {
    private final ActivityStore activities; private final Materials materials;
    ForumDeadlineSource(ActivityStore activities, Materials materials) { this.activities = activities; this.materials = materials; }

    /** Quien llama ya comprobó que el usuario puede ver el curso ({@code Materials.activityItem} lo exige). */
    @Override
    public List<Deadline> upcoming(UUID courseId, Instant from, Instant to) {
        return activities.dueBetween(courseId, from, to).stream()
                .flatMap(a -> materials.activityItem(courseId, a.itemId(), ItemKind.FORUM).filter(ActivityItemView::visibleToCurrentUser)
                        .map(item -> new Deadline("ACTIVITY", courseId, a.itemId(), item.title(), a.dueAt() != null ? a.dueAt() : a.closeAt(),
                                "/courses/" + courseId + "/community/activities/" + a.itemId())).stream())
                .toList();
    }
}
