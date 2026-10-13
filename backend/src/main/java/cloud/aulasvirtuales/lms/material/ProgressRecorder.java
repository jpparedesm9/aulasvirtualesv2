package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/** Registro de progreso del estudiante para otros módulos (el foro avisa de la participación en una actividad). */
public interface ProgressRecorder {

    /**
     * Quien no modera publicó un mensaje en el espacio de la actividad {@code itemId}: el ítem queda completado (por "AUTO"). Corre
     * en la transacción del llamador; es idempotente.
     */
    void activityParticipated(UUID userId, UUID courseId, UUID itemId);
}
