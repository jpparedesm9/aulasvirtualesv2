package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/** Registro de progreso del estudiante para otros módulos (el foro o la tarea avisan de la participación en una actividad). */
public interface ProgressRecorder {

    /**
     * Quien no modera participó en la actividad {@code itemId} (publicó un mensaje en el foro o entregó la tarea): el ítem queda completado (por "AUTO"). Corre
     * en la transacción del llamador; es idempotente.
     */
    void activityParticipated(UUID userId, UUID courseId, UUID itemId);
}
