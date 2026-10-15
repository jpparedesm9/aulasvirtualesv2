package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.calendar.Deadline;
import cloud.aulasvirtuales.lms.calendar.DeadlineSource;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Fechas de entrega de las tareas del curso en el calendario; solo las de ítems visibles para el usuario actual. */
@Component
class AssignmentDeadlineSource implements DeadlineSource {
    private final AssignmentStore assignments; private final Materials materials;
    AssignmentDeadlineSource(AssignmentStore assignments, Materials materials) { this.assignments = assignments; this.materials = materials; }

    /** Quien llama ya comprobó que el usuario puede ver el curso ({@code Materials.activityItem} lo exige). */
    @Override
    public List<Deadline> upcoming(UUID courseId, Instant from, Instant to) {
        return assignments.dueBetween(courseId, from, to).stream()
                .flatMap(c -> materials.activityItem(courseId, c.itemId(), ItemKind.ASSIGNMENT).filter(ActivityItemView::visibleToCurrentUser)
                        .map(item -> new Deadline("ASSIGNMENT", courseId, c.itemId(), item.title(), c.dueAt(),
                                "/courses/" + courseId + "/learn?item=" + c.itemId())).stream())
                .toList();
    }
}
