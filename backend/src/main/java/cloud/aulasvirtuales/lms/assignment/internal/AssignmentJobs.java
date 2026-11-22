package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: AssignmentJobs
 *
 * Trabajos periódicos de las tareas sobre la institución del contexto: el recordatorio de plazo y el barrido de subidas
 * abandonadas. Cada tarea (o asset) va en su propia transacción: la marca y el aviso se confirman juntos o ninguno (reintento
 * seguro) y el fallo de una no impide las demás. Una tarea sin publicar no se avisa ni se marca.
 */
@Component
class AssignmentJobs {

    private static final Logger log = LoggerFactory.getLogger(AssignmentJobs.class);

    /** Un archivo subido y completado que ninguna entrega usa pasado este tiempo se considera abandonado (como el foro). */
    static final Duration ORPHAN_ASSET_AGE = Duration.ofHours(24);

    private final AssignmentStore assignments;
    private final SubmissionStore submissions;
    private final Enrollments enrollments;
    private final Materials materials;
    private final Assets assets;
    private final Courses courses;
    private final AssignmentNotifier notifier;
    private final AssignmentProperties props;
    private final TransactionTemplate tx;

    AssignmentJobs(AssignmentStore assignments, SubmissionStore submissions, Enrollments enrollments, Materials materials,
                   Assets assets, Courses courses, AssignmentNotifier notifier, AssignmentProperties props, PlatformTransactionManager txManager) {
        this.assignments = assignments;
        this.submissions = submissions;
        this.enrollments = enrollments;
        this.materials = materials;
        this.assets = assets;
        this.courses = courses;
        this.notifier = notifier;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
    }

    /** Una pasada del recordatorio al instante {@code now}; idempotente. */
    void tick(Instant now) {
        // Un curso de solo lectura no recibe recordatorios; se salta sin reclamar, así sale si el periodo se reabre antes del plazo.
        List<AssignmentStore.Config> candidates = tx.execute(st -> {
            List<AssignmentStore.Config> due = assignments.reminderCandidates(now, props.reminderLead());
            Set<UUID> readOnly = courses.readOnlyAmong(due.stream().map(AssignmentStore.Config::courseId).distinct().toList());
            return due.stream().filter(c -> !readOnly.contains(c.courseId())).toList();
        });
        for (AssignmentStore.Config c : candidates) {
            try {
                tx.executeWithoutResult(st -> remind(c, now));
            } catch (RuntimeException e) {
                // solo la clase de la excepción: nunca el mensaje ni datos de personas
                log.warn("Recordatorio de tarea fallido (ítem {}): {}", c.itemId(), e.getClass().getName());
            }
        }
    }

    /**
     * Dentro de la transacción de la tarea: sin publicar (visible para los estudiantes en {@code now}) no se avisa y no se marca;
     * si no, se reclama la marca (la actualización condicional bloquea la fila: dos pasadas simultáneas no avisan dos veces) y se
     * avisa a los estudiantes matriculados vigentes sin entrega (calificada o no). Si algo falla después, la transacción deshace
     * también la marca.
     */
    private void remind(AssignmentStore.Config c, Instant now) {
        Optional<ActivityItemView> item = materials.liveActivityItem(c.courseId(), c.itemId(), now, ItemKind.ASSIGNMENT);
        if (item.isEmpty() || !assignments.claimReminder(c.itemId(), now, props.reminderLead())) return;
        Set<UUID> delivered = submissions.submitterIds(c.itemId());
        List<UUID> recipients = enrollments.enrolledStudentIds(c.courseId()).stream().filter(id -> !delivered.contains(id)).toList();
        notifier.reminder(c.courseId(), c.itemId(), item.get().title(), recipients);
    }

    /**
     * Function: cleanupOrphans
     *
     * Borra los assets {@code ASSIGNMENT_SUBMISSION} READY completados hace más de {@link #ORPHAN_ASSET_AGE} (respecto de
     * {@code now}) que ninguna entrega adjunta, y devuelve cuántos. Las subidas PENDING abandonadas ya las barre la limpieza de
     * material. Cada huérfano se borra en su transacción bajo el mismo bloqueo asesor que la entrega y tras volver a comprobar que
     * nadie lo adjuntó entretanto.
     */
    int cleanupOrphans(Instant now) {
        List<UUID> candidates = tx.execute(st -> {
            List<UUID> ready = assets.readyIdsCompletedBefore(AssetPurpose.ASSIGNMENT_SUBMISSION, now.minus(ORPHAN_ASSET_AGE));
            Set<UUID> attached = submissions.attachedElsewhere(ready, null);
            return ready.stream().filter(id -> !attached.contains(id)).sorted().toList();
        });
        int removed = 0;
        for (UUID id : candidates) {
            try {
                if (Boolean.TRUE.equals(tx.execute(st -> deleteIfStillOrphan(id)))) removed++;
            } catch (RuntimeException e) {
                log.warn("Limpieza de subida abandonada fallida (asset {}): {}", id, e.getClass().getName());
            }
        }
        return removed;
    }

    private boolean deleteIfStillOrphan(UUID assetId) {
        submissions.lockAssets(List.of(assetId));          // mismo bloqueo que la entrega: una entrega en curso termina antes
        if (!submissions.attachedElsewhere(List.of(assetId), null).isEmpty()) return false;
        assets.delete(assetId);
        return true;
    }
}
