package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/**
 * Interface: ProgressRecorder
 *
 * Registro de progreso del estudiante para otros módulos (el foro o la tarea avisan de la participación en una actividad). Implementa
 * {@code ProgressService}.
 */
public interface ProgressRecorder {

    /**
     * Function: activityParticipated
     *
     * Quien no modera participó en la actividad (publicó un mensaje en el foro o entregó la tarea): el ítem queda completado (por
     * {@code "AUTO"}). Corre en la transacción de quien llama; es idempotente y solo avisa ({@code ItemCompleted}) al pasar de no completado
     * a completado.
     *
     * Parameters:
     *
     *    userId   - Persona que participó.
     *    courseId - Curso de la actividad.
     *    itemId   - Ítem de la actividad.
     */
    void activityParticipated(UUID userId, UUID courseId, UUID itemId);
}
