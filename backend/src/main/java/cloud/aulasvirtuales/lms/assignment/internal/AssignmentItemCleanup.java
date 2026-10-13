package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.material.ItemDeleting;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Al borrar un ítem ASSIGNMENT (por la ruta del ítem, de su sección o de su curso: las tres pasan por el material) se borran los
 * {@code asset} de las entregas. Va en {@link ItemDeleting}, ANTES de que la cascada de la fila del ítem se lleve las filas de
 * archivo: ya no habría de dónde leer los assets. Primero se quitan las filas de archivo (FK {@code RESTRICT} a {@code asset}) y
 * después cada asset (fila en esta transacción, objeto de S3 tras el commit; un fallo de S3 no revierte nada). La cascada del
 * ítem retira luego la tarea y las entregas (regla R9: sin huérfanos).
 */
@Component
class AssignmentItemCleanup {
    private final AssignmentStore assignments;
    private final SubmissionStore submissions;
    private final Assets assets;

    AssignmentItemCleanup(AssignmentStore assignments, SubmissionStore submissions, Assets assets) {
        this.assignments = assignments;
        this.submissions = submissions;
        this.assets = assets;
    }

    @EventListener
    void onItemDeleting(ItemDeleting event) {
        if (event.kind() != ItemKind.ASSIGNMENT) return;
        assignments.lockItemForDelete(event.itemId());
        for (UUID assetId : submissions.deleteFilesOfItem(event.itemId())) assets.delete(assetId);
    }
}
