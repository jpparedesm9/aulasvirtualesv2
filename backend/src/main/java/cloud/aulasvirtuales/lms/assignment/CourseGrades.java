package cloud.aulasvirtuales.lms.assignment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Nota de las tareas de un curso por estudiante, para el criterio de calificación del certificado. No exige usuario autenticado
 * (la llama un job y otros módulos) pero sí el {@code TenantContext}.
 */
public interface CourseGrades {

    /**
     * {@code earned} y {@code possible} en puntos; {@code ungraded} = entregas sin calificar; {@code awaitingSubmission} = sin
     * entrega y sin fecha de cierre vencida; {@code missedClosed} = ids de las tareas sin entrega con la fecha de cierre vencida (las
     * que suman 0 sobre su máximo): resueltas para la nota, aunque el usuario no las completó.
     */
    record Grade(BigDecimal earned, BigDecimal possible, int ungraded, int awaitingSubmission, Set<UUID> missedClosed) {

        public Grade {
            missedClosed = Set.copyOf(missedClosed);
        }

        public boolean resolved() { return ungraded == 0 && awaitingSubmission == 0; }

        /** Porcentaje entero truncado, solo para mostrar; null si {@code possible} es 0. */
        public Integer percent() {
            if (possible.signum() == 0) return null;
            return earned.multiply(BigDecimal.valueOf(100)).divide(possible, 0, RoundingMode.DOWN).intValue();
        }

        /** {@code earned * 100 >= minPercent * possible}, sin redondeo; false si {@code possible} es 0. */
        public boolean reaches(int minPercent) {
            if (possible.signum() == 0) return false;
            return earned.multiply(BigDecimal.valueOf(100)).compareTo(possible.multiply(BigDecimal.valueOf(minPercent))) >= 0;
        }
    }

    /**
     * Nota de cada usuario sobre esas tareas (ids de ítems ASSIGNMENT); un id que no es tarea se ignora. Todo usuario pedido
     * aparece en el mapa, aunque no tenga entregas.
     */
    Map<UUID, Grade> grades(Collection<UUID> assignmentItemIds, Collection<UUID> userIds, Instant now);

    /** Una tarea (ítem ASSIGNMENT) y su curso. */
    record ClosedAssignment(UUID courseId, UUID itemId) { }

    /**
     * Tareas de la institución del contexto cuyo cierre ({@code cutoff_at} si existe y, si no, {@code due_at}) cae en
     * {@code (after, upTo]}, vivas o no: quien llama filtra. Para el barrido del certificado: vencer el cierre es un acto sobre la persona.
     */
    List<ClosedAssignment> closedBetween(Instant after, Instant upTo);
}
