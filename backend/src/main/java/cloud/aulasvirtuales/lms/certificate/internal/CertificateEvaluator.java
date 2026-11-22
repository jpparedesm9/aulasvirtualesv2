package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.calendar.LiveAttendance;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateRules.Grade;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateRules.Inputs;
import cloud.aulasvirtuales.lms.gradebook.CourseGradebook;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.State;
import cloud.aulasvirtuales.lms.grading.ActivityGrades;
import cloud.aulasvirtuales.lms.material.CourseCompletion;
import cloud.aulasvirtuales.lms.material.CourseCompletion.RequiredItem;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: CertificateEvaluator
 *
 * Reúne en lote lo que hace falta para decidir (ítems obligatorios vivos y completados, actividades calificables, tarea o cuestionario,
 * exoneradas en el libro o cerradas sin entrega en su módulo o en la foto del curso cerrado, asistencia, nota oficial del calificador y
 * vistos buenos) y aplica {@link CertificateRules}. Una llamada a cada puerta por evaluación, sea cual sea el número de participantes.
 * No comprueba permisos ni quién es elegible: quien llama pasa solo a los estudiantes del curso. No necesita usuario autenticado, sí el
 * {@code TenantContext}.
 */
@Component
class CertificateEvaluator {

    /** Como mucho estos pendientes por participante (los primeros en el orden del curso). */
    static final int MAX_PENDING = 20;

    /**
     * Class: ParticipantStatus
     *
     * Estado de un participante. {@code requiredDone}/{@code pending}: obligatorios completados (una actividad calificable exonerada en el
     * libro cuenta como completada) y sin completar (los de la participación: una tarea o un cuestionario cerrados sin entrega siguen
     * pendientes aunque la aprobación los dé por resueltos), en el orden del curso (como mucho {@link #MAX_PENDING}); {@code grade}: la
     * nota oficial, nula si el curso no tiene la aprobación activa.
     */
    record ParticipantStatus(UUID userId, int requiredDone, int requiredTotal, List<RequiredItem> pending,
                             LiveAttendance.Attendance attendance, Grade grade, boolean endorsed,
                             Outcome participation, Outcome approval) { }

    private final CourseCompletion completion;
    private final CourseGradebook gradebook;
    private final ActivityGrades activities;
    private final LiveAttendance attendance;
    private final EndorsementStore endorsements;

    CertificateEvaluator(CourseCompletion completion, CourseGradebook gradebook, ActivityGrades activities, LiveAttendance attendance,
                         EndorsementStore endorsements) {
        this.completion = completion;
        this.gradebook = gradebook;
        this.activities = activities;
        this.attendance = attendance;
        this.endorsements = endorsements;
    }

    /**
     * Function: evaluate
     *
     * Un estado por usuario pedido (sin repetidos, en el orden en que llegan), evaluado a la hora {@code now}.
     */
    @Transactional(readOnly = true)
    Map<UUID, ParticipantStatus> evaluate(CertificateConfig c, Collection<UUID> userIds, Instant now) {
        Set<UUID> users = new LinkedHashSet<>(userIds);
        if (users.isEmpty()) return Map.of();
        UUID courseId = c.courseId();
        List<RequiredItem> required = completion.requiredLiveItems(courseId, now);
        Map<UUID, Set<UUID>> completed = completion.completedItems(courseId, users);
        boolean requiredGradable = required.stream().anyMatch(i -> i.kind().isGradable());
        Map<UUID, Set<UUID>> exempt = requiredGradable ? gradebook.exemptActivityItems(courseId, users) : Map.of();
        // estado de cada actividad calificable por persona: solo hace falta para la aprobación (cerrada sin entrega = resuelta, ADR-0112)
        Map<UUID, Map<UUID, ActivityCell>> cells = requiredGradable && c.approval() ? activities.cells(courseId, users, now) : Map.of();
        // con el curso cerrado manda su foto: una actividad que dejó sin entrega también está resuelta (Ruling 43); la de un bloque, no
        // (Ruling 34)
        Map<UUID, Set<UUID>> missedAtClose = requiredGradable && c.approval() ? gradebook.missedAtCourseClose(courseId, users) : Map.of();
        Map<UUID, LiveAttendance.Attendance> attended = attendance.attendance(courseId, users);
        Map<UUID, CourseGradebook.OfficialGrade> graded = c.approval() ? gradebook.official(courseId, users, now) : Map.of();
        Set<UUID> endorsed = endorsements.endorsedUserIds(courseId);

        Map<UUID, ParticipantStatus> out = new LinkedHashMap<>();
        for (UUID u : users) {
            Set<UUID> done = new HashSet<>(completed.getOrDefault(u, Set.of()));
            done.addAll(exempt.getOrDefault(u, Set.of()));   // exonerada por la institución: completada (spec frente E §10)
            CourseGradebook.OfficialGrade official = graded.get(u);
            Grade grade = official == null ? null : Grade.of(official);
            List<RequiredItem> pending = new ArrayList<>();
            Map<UUID, ActivityCell> mine = cells.getOrDefault(u, Map.of());
            Set<UUID> frozenMissed = missedAtClose.getOrDefault(u, Set.of());
            int requiredDone = 0, missedClosed = 0;
            for (RequiredItem item : required) {
                if (done.contains(item.itemId())) {
                    requiredDone++;
                    continue;
                }
                boolean gradable = item.kind().isGradable();
                ActivityCell cell = gradable ? mine.get(item.itemId()) : null;
                boolean missed = cell != null && cell.state() == State.MISSED;
                if (missed || (gradable && frozenMissed.contains(item.itemId()))) missedClosed++;
                if (pending.size() < MAX_PENDING) pending.add(item);
            }
            Inputs in = new Inputs(requiredDone, required.size(), missedClosed, attended.get(u), grade, endorsed.contains(u));
            out.put(u, new ParticipantStatus(u, requiredDone, required.size(), List.copyOf(pending), in.attendance(), in.grade(),
                    in.endorsed(), CertificateRules.participation(c, in), CertificateRules.approval(c, in)));
        }
        return out;
    }
}
