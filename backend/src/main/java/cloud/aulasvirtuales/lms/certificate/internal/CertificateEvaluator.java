package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.assignment.CourseGrades;
import cloud.aulasvirtuales.lms.calendar.LiveAttendance;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateRules.Inputs;
import cloud.aulasvirtuales.lms.material.CourseCompletion;
import cloud.aulasvirtuales.lms.material.CourseCompletion.RequiredItem;
import cloud.aulasvirtuales.lms.material.ItemKind;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reúne en lote lo que hace falta para decidir (ítems obligatorios vivos y completados, asistencia, nota y vistos buenos) y aplica
 * {@link CertificateRules}. Una llamada a cada puerta por evaluación, sea cual sea el número de participantes. No comprueba permisos ni
 * quién es elegible: quien llama pasa solo a los estudiantes del curso. No necesita usuario autenticado, sí el {@code TenantContext}.
 */
@Component
class CertificateEvaluator {

    /** Como mucho estos pendientes por participante (los primeros en el orden del curso). */
    static final int MAX_PENDING = 20;

    /**
     * Estado de un participante. {@code requiredDone}/{@code pending}: obligatorios completados y sin completar (los de la
     * participación: una tarea cerrada sin entrega sigue pendiente aunque la aprobación la dé por resuelta), en el orden del curso
     * (como mucho {@link #MAX_PENDING});
     * {@code grade}: nula si el curso no tiene la aprobación activa.
     */
    record ParticipantStatus(UUID userId, int requiredDone, int requiredTotal, List<RequiredItem> pending,
                             LiveAttendance.Attendance attendance, CourseGrades.Grade grade, boolean endorsed,
                             Outcome participation, Outcome approval) { }

    private final CourseCompletion completion;
    private final CourseGrades grades;
    private final LiveAttendance attendance;
    private final EndorsementStore endorsements;

    CertificateEvaluator(CourseCompletion completion, CourseGrades grades, LiveAttendance attendance, EndorsementStore endorsements) {
        this.completion = completion;
        this.grades = grades;
        this.attendance = attendance;
        this.endorsements = endorsements;
    }

    /** Un estado por usuario pedido (sin repetidos, en el orden en que llegan), evaluado a la hora {@code now}. */
    @Transactional(readOnly = true)
    Map<UUID, ParticipantStatus> evaluate(CertificateConfig c, Collection<UUID> userIds, Instant now) {
        Set<UUID> users = new LinkedHashSet<>(userIds);
        if (users.isEmpty()) return Map.of();
        UUID courseId = c.courseId();
        List<RequiredItem> required = completion.requiredLiveItems(courseId, now);
        Map<UUID, Set<UUID>> completed = completion.completedItems(courseId, users);
        Map<UUID, LiveAttendance.Attendance> attended = attendance.attendance(courseId, users);
        Map<UUID, CourseGrades.Grade> graded = c.approval()
                ? grades.grades(required.stream().filter(i -> i.kind() == ItemKind.ASSIGNMENT).map(RequiredItem::itemId).toList(), users, now)
                : Map.of();
        Set<UUID> endorsed = endorsements.endorsedUserIds(courseId);

        Map<UUID, ParticipantStatus> out = new LinkedHashMap<>();
        for (UUID u : users) {
            Set<UUID> done = completed.getOrDefault(u, Set.of());
            CourseGrades.Grade grade = graded.get(u);
            Set<UUID> missed = grade == null ? Set.of() : grade.missedClosed();
            List<RequiredItem> pending = new ArrayList<>();
            int requiredDone = 0, missedClosed = 0;
            for (RequiredItem item : required) {
                if (done.contains(item.itemId())) {
                    requiredDone++;
                    continue;
                }
                if (missed.contains(item.itemId())) missedClosed++;
                if (pending.size() < MAX_PENDING) pending.add(item);
            }
            Inputs in = new Inputs(requiredDone, required.size(), missedClosed, attended.get(u), grade, endorsed.contains(u));
            out.put(u, new ParticipantStatus(u, requiredDone, required.size(), List.copyOf(pending), in.attendance(), in.grade(),
                    in.endorsed(), CertificateRules.participation(c, in), CertificateRules.approval(c, in)));
        }
        return out;
    }
}
