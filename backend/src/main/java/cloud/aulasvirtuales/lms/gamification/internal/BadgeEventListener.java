package cloud.aulasvirtuales.lms.gamification.internal;

import cloud.aulasvirtuales.lms.forum.ActivityPostPublished;
import cloud.aulasvirtuales.lms.forum.AnswerAccepted;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Escucha los eventos del foro (spec §4). El foro los publica dentro de su transacción; aquí se registra una sincronización
 * {@code afterCommit} que solo ENCOLA el otorgamiento en {@link BadgeDispatcher}: la hebra de la petición no pide una segunda
 * conexión mientras aún retiene la del foro (revisión I1). Un trabajador lo ejecuta después en una transacción nueva
 * ({@code REQUIRES_NEW}, que también protege si algún día se llamara con una transacción ligada a la hebra). No se usa
 * {@code @TransactionalEventListener} porque la tabla {@code event_publication} de Spring Modulith no existe y el commit del foro
 * fallaría (ver {@code MaterialService.onVideoStatusChanged}). Sin sincronización activa (trabajos, llamadas directas) se concede
 * ya, en la hebra del llamador y en transacción nueva.
 *
 * <p>La institución se toma del contexto al recibir el evento y se restablece explícitamente en la hebra que concede (de ella
 * sale el {@code app.tenant_id} de la conexión). Sin institución (o con la de plataforma) no se concede nada.
 *
 * <p>Nunca propaga un fallo: el mensaje del foro ya está confirmado (una excepción en {@code afterCommit} llegaría al cliente como
 * error de una escritura que sí ocurrió) y un fallo antes del commit lo revertiría. Se registra solo la clase de la excepción y
 * el id del mensaje del evento. El evento perdido (cola llena, apagado, fallo) no se reintenta (spec §5, §12).
 */
@Component
class BadgeEventListener {

    private static final Logger log = LoggerFactory.getLogger(BadgeEventListener.class);

    private final BadgeAwarding awarding;
    private final BadgeDispatcher dispatcher;
    private final TransactionTemplate newTx;

    BadgeEventListener(BadgeAwarding awarding, BadgeDispatcher dispatcher, PlatformTransactionManager txManager) {
        this.awarding = awarding;
        this.dispatcher = dispatcher;
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @EventListener
    public void onPost(ActivityPostPublished event) {
        schedule("ActivityPostPublished", event.postId(), () -> awarding.onPost(event));
    }

    @EventListener
    public void onAccepted(AnswerAccepted event) {
        schedule("AnswerAccepted", event.postId(), () -> awarding.onAccepted(event));
    }

    private void schedule(String kind, UUID eventId, Runnable work) {
        try {
            Optional<UUID> tenant = TenantContext.current().filter(id -> !TenantContext.PLATFORM.equals(id));
            if (tenant.isEmpty()) {
                log.warn("Insignia no evaluada ({} del mensaje {}): sin institución en el contexto", kind, eventId);
                return;
            }
            Runnable task = () -> runInNewTransaction(tenant.get(), kind, eventId, work);
            if (!TransactionSynchronizationManager.isSynchronizationActive()) {
                task.run();
                return;
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() { dispatcher.submit(kind, eventId, task); }
            });
        } catch (RuntimeException e) {
            failed(kind, eventId, e);
        }
    }

    private void runInNewTransaction(UUID tenant, String kind, UUID eventId, Runnable work) {
        try {
            TenantContext.runAs(tenant, () -> newTx.executeWithoutResult(st -> work.run()));
        } catch (RuntimeException e) {
            failed(kind, eventId, e);
        }
    }

    /** Solo la clase de la excepción: el mensaje podría llevar datos (SQL, parámetros). */
    private static void failed(String kind, UUID eventId, RuntimeException e) {
        log.warn("Insignia no concedida ({} del mensaje {}): {}", kind, eventId, e.getClass().getSimpleName());
    }
}
