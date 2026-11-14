package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.calendar.Deadline;
import cloud.aulasvirtuales.lms.calendar.DeadlineSource;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** El cierre de las actividades SCORM del curso en el calendario (tipo {@code SCORM}); solo los de ítems visibles para el usuario actual. */
@Component
class ScormDeadlineSource implements DeadlineSource {

    private final ScormActivityStore activities;
    private final Materials materials;

    ScormDeadlineSource(ScormActivityStore activities, Materials materials) {
        this.activities = activities;
        this.materials = materials;
    }

    /** Quien llama ya comprobó que el usuario puede ver el curso ({@code Materials.activityItem} lo exige). */
    @Override
    public List<Deadline> upcoming(UUID courseId, Instant from, Instant to) {
        return activities.closingBetween(courseId, from, to).stream()
                .flatMap(c -> materials.activityItem(courseId, c.itemId(), ItemKind.SCORM).filter(ActivityItemView::visibleToCurrentUser)
                        .map(item -> new Deadline("SCORM", courseId, c.itemId(), item.title(), c.closeAt(),
                                "/courses/" + courseId + "/learn?item=" + c.itemId())).stream())
                .toList();
    }
}
