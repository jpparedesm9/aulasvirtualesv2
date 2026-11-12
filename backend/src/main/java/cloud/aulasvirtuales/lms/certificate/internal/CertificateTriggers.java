package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.assignment.AssignmentGraded;
import cloud.aulasvirtuales.lms.assignment.AssignmentSubmitted;
import cloud.aulasvirtuales.lms.calendar.MeetingJoined;
import cloud.aulasvirtuales.lms.material.ItemCompleted;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Los actos sobre la persona que pueden hacerla cumplir (spec frente C §4.6) la encolan para re-evaluarla: completar un ítem, entregar,
 * ser calificada, entrar a una sesión en vivo y recibir el visto bueno (este lo llama {@link CertificateService#endorse} directamente).
 * El cierre vencido de una tarea lo encola el barrido de {@link CertificateJobs}. Nada más encola: ningún cambio del personal.
 * <p>
 * Los actos que publican dentro de su transacción encolan en ella (la fila queda con el acto, o con él se deshace), pero tras un
 * {@code SAVEPOINT}: si encolar falla se vuelve al punto de guardado, se registra y el acto sigue (la persona esperará a su próximo
 * acto o a «Emitir a todos»). {@link MeetingJoined} se publica sin transacción: se encola en una propia y tampoco se propaga ningún
 * fallo (Ruling 4), que entrar a la sesión no dependa de la cola.
 */
@Component
class CertificateTriggers {

    private static final Logger log = LoggerFactory.getLogger(CertificateTriggers.class);
    private static final String SAVEPOINT = "certificate_check_enqueue";

    private final CheckQueue queue;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate own;

    CertificateTriggers(CheckQueue queue, JdbcTemplate jdbc, PlatformTransactionManager txm) {
        this.queue = queue;
        this.jdbc = jdbc;
        this.own = new TransactionTemplate(txm);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @EventListener
    void onItemCompleted(ItemCompleted e) { inAct("ItemCompleted", e.courseId(), List.of(e.userId())); }

    @EventListener
    void onSubmitted(AssignmentSubmitted e) { inAct("AssignmentSubmitted", e.courseId(), List.of(e.userId())); }

    @EventListener
    void onGraded(AssignmentGraded e) { inAct("AssignmentGraded", e.courseId(), List.of(e.userId())); }

    @EventListener
    void onMeetingJoined(MeetingJoined e) {
        try {
            own.executeWithoutResult(s -> queue.enqueue(e.courseId(), List.of(e.userId())));
        } catch (RuntimeException ex) {
            failed("MeetingJoined", e.courseId(), ex);
        }
    }

    /** Visto bueno dado (no retirado), dentro de la transacción de {@link CertificateService#endorse}. */
    void endorsed(UUID courseId, Collection<UUID> userIds) { inAct("endorsement", courseId, userIds); }

    private void inAct(String act, UUID courseId, Collection<UUID> userIds) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            try {
                own.executeWithoutResult(s -> queue.enqueue(courseId, userIds));
            } catch (RuntimeException e) {
                failed(act, courseId, e);
            }
            return;
        }
        try {
            jdbc.execute("SAVEPOINT " + SAVEPOINT);
            queue.enqueue(courseId, userIds);
            jdbc.execute("RELEASE SAVEPOINT " + SAVEPOINT);
        } catch (RuntimeException e) {
            try {
                jdbc.execute("ROLLBACK TO SAVEPOINT " + SAVEPOINT);
            } catch (RuntimeException rollback) {
                e.addSuppressed(rollback);
            }
            failed(act, courseId, e);
        }
    }

    /** Solo la clase de la excepción: el mensaje podría llevar datos (SQL, parámetros). */
    private static void failed(String act, UUID courseId, RuntimeException e) {
        log.warn("No se encoló la revisión del certificado ({} en el curso {}): {}", act, courseId, e.getClass().getSimpleName());
    }
}
