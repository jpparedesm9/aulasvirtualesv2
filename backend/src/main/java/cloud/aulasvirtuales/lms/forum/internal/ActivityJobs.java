package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.Materials;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Avisos de plazo de las actividades de la institución del contexto (spec §7): el recordatorio a quienes aún no participaron en la
 * ventana previa a {@code due_at} y el aviso de cierre en {@code close_at}. Cada actividad va en su propia transacción: la marca
 * ({@code reminder_sent_at} / {@code closed_notified_at}) y la publicación del aviso se confirman juntas o ninguna (reintento
 * seguro), y el fallo de una actividad no impide las demás. Una actividad sin publicar no se avisa ni se marca. En un curso de solo
 * lectura (periodo cerrado) no se avisa: el recordatorio queda pendiente (sale si el periodo se reabre dentro de su ventana) y el
 * aviso de cierre se marca en silencio (no sale nunca, tampoco al reabrir).
 */
@Component
class ActivityJobs {

    private static final Logger log = LoggerFactory.getLogger(ActivityJobs.class);

    private final ActivityStore activities;
    private final Courses courses;
    private final Enrollments enrollments;
    private final Materials materials;
    private final ForumNotifier notifier;
    private final ForumProperties props;
    private final TransactionTemplate tx;

    ActivityJobs(ActivityStore activities, Courses courses, Enrollments enrollments, Materials materials, ForumNotifier notifier,
                 ForumProperties props, PlatformTransactionManager txManager) {
        this.activities = activities;
        this.courses = courses;
        this.enrollments = enrollments;
        this.materials = materials;
        this.notifier = notifier;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
    }

    /** Una pasada al instante {@code now}; idempotente. */
    void tick(Instant now) {
        for (ActivityStore.Row row : tx.execute(st -> activities.reminderCandidates(now, props.reminderLead()))) {
            isolated(row, () -> remind(row, now));
        }
        for (ActivityStore.Row row : tx.execute(st -> activities.closedCandidates(now))) {
            isolated(row, () -> close(row, now));
        }
    }

    private void remind(ActivityStore.Row row, Instant now) {
        tx.executeWithoutResult(st ->
                process(row, now, () -> activities.claimReminder(row.spaceId(), now, props.reminderLead()), notifier::dueReminder, false));
    }

    private void close(ActivityStore.Row row, Instant now) {
        tx.executeWithoutResult(st -> process(row, now, () -> activities.claimClosedNotice(row.spaceId(), now), notifier::activityClosed, true));
    }

    /** Un fallo no detiene el resto; solo se registra la clase de la excepción (nunca el mensaje ni datos de personas). */
    private void isolated(ActivityStore.Row row, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            log.warn("Aviso de actividad del foro fallido (espacio {}): {}", row.spaceId(), e.getClass().getName());
        }
    }

    @FunctionalInterface
    private interface Notice { void send(CourseView course, UUID itemId, List<UUID> recipients, String title); }

    /**
     * Dentro de la transacción de la actividad: sin publicar (visible para los estudiantes en {@code now}) no se avisa y el recordatorio
     * no se marca, mientras que el cierre sí se marca en silencio ({@code claimSilentlyIfNotLive});
     * si no, se reclama la marca (bloquea la fila: dos pasadas simultáneas no avisan dos veces) y se avisa a los estudiantes
     * matriculados vigentes sin ningún mensaje vivo en el espacio. Si algo falla después, la transacción deshace también la marca.
     */
    private void process(ActivityStore.Row row, Instant now, BooleanSupplier claim, Notice notice,
                         boolean claimSilentlyIfNotLive) {
        Optional<CourseView> course = courses.find(row.courseId());
        if (course.isPresent() && course.get().readOnly()) {
            // El recordatorio se salta sin marcar (su ventana caduca sola; si el periodo se reabre a tiempo, sale). El cierre se marca
            // en silencio: no tiene cota inferior, así que sin marca se releería en cada pasada y avisaría tarde al reabrir.
            if (claimSilentlyIfNotLive) claim.getAsBoolean();
            return;
        }
        Optional<ActivityItemView> item = materials.liveActivityItem(row.courseId(), row.itemId(), now);
        if (item.isEmpty() && claimSilentlyIfNotLive) {
            claim.getAsBoolean();   // cerrada sin estar visible: se marca sin avisar, para que publicarla después no avise de un cierre que nadie vio
            return;
        }
        if (item.isEmpty() || course.isEmpty() || !claim.getAsBoolean()) return;
        Set<UUID> participants = activities.participants(row.spaceId());
        List<UUID> recipients = enrollments.enrolledStudentIds(row.courseId()).stream().filter(id -> !participants.contains(id)).toList();
        notice.send(course.get(), row.itemId(), recipients, item.get().title());
    }
}
