package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.calendar.Deadline;
import cloud.aulasvirtuales.lms.calendar.DeadlineSource;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** El cierre general de los cuestionarios del curso en el calendario (tipo {@code QUIZ}); solo los de ítems visibles para el usuario actual. */
@Component
class QuizDeadlineSource implements DeadlineSource {

    private final QuizStore quizzes;
    private final Materials materials;

    QuizDeadlineSource(QuizStore quizzes, Materials materials) {
        this.quizzes = quizzes;
        this.materials = materials;
    }

    /** Quien llama ya comprobó que el usuario puede ver el curso ({@code Materials.activityItem} lo exige). */
    @Override
    public List<Deadline> upcoming(UUID courseId, Instant from, Instant to) {
        return quizzes.closingBetween(courseId, from, to).stream()
                .flatMap(c -> materials.activityItem(courseId, c.itemId(), ItemKind.QUIZ).filter(ActivityItemView::visibleToCurrentUser)
                        .map(item -> new Deadline("QUIZ", courseId, c.itemId(), item.title(), c.closeAt(),
                                "/courses/" + courseId + "/learn?item=" + c.itemId())).stream())
                .toList();
    }
}
