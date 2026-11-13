package cloud.aulasvirtuales.lms.assignment;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Cierres de tareas para el barrido del certificado: vencer el cierre de una tarea sin entregar es un acto sobre la persona (su nota
 * queda resuelta con 0). La nota la lee el certificado del calificador ({@code gradebook.CourseGradebook}) y el estado de cada celda de
 * {@link AssignmentGradeSource}. No exige usuario autenticado (la llama un job) pero sí el {@code TenantContext}.
 */
public interface CourseGrades {

    /** Una tarea (ítem ASSIGNMENT) y su curso. */
    record ClosedAssignment(UUID courseId, UUID itemId) { }

    /**
     * Tareas de la institución del contexto cuyo cierre ({@code cutoff_at} si existe y, si no, {@code due_at}) cae en
     * {@code (after, upTo]}, vivas o no: quien llama filtra. Sin ninguna de las dos fechas, una tarea nunca se cierra.
     */
    List<ClosedAssignment> closedBetween(Instant after, Instant upTo);
}
