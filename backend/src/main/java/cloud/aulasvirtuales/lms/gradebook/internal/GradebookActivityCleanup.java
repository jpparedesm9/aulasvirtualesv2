package cloud.aulasvirtuales.lms.gradebook.internal;

import cloud.aulasvirtuales.lms.material.ItemDeleted;
import cloud.aulasvirtuales.lms.material.ItemKind;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Al borrar una tarea se borran su fila del libro y las celdas y exoneraciones de esa actividad. El evento llega después de borrar la
 * fila de {@code course_item} y en la misma transacción: la cascada de V55 ya se las llevó, y esto lo deja explícito (y a salvo si un
 * día cambia la clave).
 */
@Component
class GradebookActivityCleanup {
    private final StructureStore store;

    GradebookActivityCleanup(StructureStore store) { this.store = store; }

    @EventListener
    void onItemDeleted(ItemDeleted event) {
        if (event.kind() != ItemKind.ASSIGNMENT) return;
        store.deleteActivity(event.courseId(), event.itemId());
    }
}
