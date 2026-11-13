package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.material.ItemDeleting;
import cloud.aulasvirtuales.lms.material.ItemKind;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Al borrar un ítem QUIZ (por la ruta del ítem, de su sección o de su curso: las tres pasan por el material) se borran sus intentos y
 * las imágenes que solo usaban sus fotos. Va en {@link ItemDeleting}, ANTES de la cascada de la fila del ítem: después ya no habría
 * de dónde leer las imágenes de las fotos. Primero se quitan los intentos (con sus preguntas e historial) y luego cada imagen que ya
 * no usa ninguna pregunta ni otra foto (fila en esta transacción, objeto de S3 tras el commit). La cascada del ítem retira después la
 * configuración, las casillas y las excepciones. El banco de preguntas no se toca.
 */
@Component
class QuizItemCleanup {
    private final QuizStore store;
    private final QuestionImages images;

    QuizItemCleanup(QuizStore store, QuestionImages images) {
        this.store = store;
        this.images = images;
    }

    @EventListener
    void onItemDeleting(ItemDeleting event) {
        if (event.kind() != ItemKind.QUIZ) return;
        store.lockItemForDelete(event.itemId());
        images.deleteUnreferenced(store.deleteAttempts(event.itemId()));
    }
}
