package cloud.aulasvirtuales.lms.userimport.internal;

import cloud.aulasvirtuales.lms.auth.WelcomeMail;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.mail.MailRejectedException;
import cloud.aulasvirtuales.lms.userimport.internal.domain.WelcomeQueueEntry;
import cloud.aulasvirtuales.lms.userimport.internal.repo.WelcomeQueueRepository;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Cuerpo de las tareas periódicas de la cola de bienvenidas, para la institución del contexto. Cada entrada va en su propia
 * transacción corta (REQUIRES_NEW): una entrega nunca abarca a dos personas y un fallo no arrastra a las demás.
 */
@Component
public class WelcomeJobs {
    private static final Logger log = LoggerFactory.getLogger(WelcomeJobs.class);

    private final WelcomeQueueRepository queue;
    private final UserAccounts accounts;
    private final WelcomeMail welcomeMail;
    private final UserImportProperties props;
    private final TransactionTemplate perEntry;

    WelcomeJobs(WelcomeQueueRepository queue, UserAccounts accounts, WelcomeMail welcomeMail, UserImportProperties props,
                PlatformTransactionManager txManager) {
        this.queue = queue;
        this.accounts = accounts;
        this.welcomeMail = welcomeMail;
        this.props = props;
        this.perEntry = new TransactionTemplate(txManager);
        this.perEntry.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Una pasada: las {@code welcome-per-tick} bienvenidas pendientes más antiguas. Cada una se bloquea ({@code SKIP LOCKED}: la que
     * otra réplica tiene se deja) y, si la cuenta ya no está activa o ya entró, queda saltada; si no, se entrega al carril masivo y
     * queda entregada. Si el servicio de correo la rechaza, la transacción de la entrada se deshace y el intento se anota en otra
     * transacción: sigue pendiente para la pasada siguiente y, agotados {@code welcome-max-attempts}, queda fallida.
     * <p>
     * Si el carril masivo no la admite ({@link MailRejectedException}: lleno, cupo de la institución agotado o apagándose), la pasada
     * termina ahí: dentro de la misma pasada el carril no va a cambiar, y seguir solo gastaría un intento a cada una de las demás, que
     * quedan pendientes sin perderlo. Otro fallo (p. ej. correo sin configurar) es de esa entrada y la pasada sigue.
     *
     * @return cuántas entradas se trataron (entregadas, saltadas o con un intento fallido)
     */
    public int deliver() {
        int handled = 0;
        for (UUID id : perEntry.execute(s -> queue.oldestPendingIds(props.welcomePerTick()))) {
            try {
                if (Boolean.TRUE.equals(perEntry.execute(s -> deliverOne(id)))) handled++;
            } catch (RuntimeException e) {
                if (Boolean.TRUE.equals(perEntry.execute(s -> recordFailure(id, e)))) handled++;
                if (e instanceof MailRejectedException) break;
            }
        }
        return handled;
    }

    /** {@code false} si otra réplica la tiene o ya no está pendiente. */
    private boolean deliverOne(UUID id) {
        WelcomeQueueEntry entry = queue.lockPending(id).orElse(null);
        if (entry == null) return false;
        boolean awaits = accounts.findById(entry.getUserId()).filter(WelcomeQueue::awaitsWelcome).isPresent();
        // WelcomeMail vuelve a comprobar que siga activa (pudo suspenderse entre medias): si no, tampoco se envía nada
        if (awaits && welcomeMail.sendBulk(entry.getUserId())) entry.markDelivered();
        else entry.markSkipped();
        return true;
    }

    private boolean recordFailure(UUID id, RuntimeException e) {
        WelcomeQueueEntry entry = queue.lockPending(id).orElse(null);
        if (entry == null) return false;
        entry.markAttemptFailed(e.getClass().getSimpleName() + ": " + e.getMessage(), props.welcomeMaxAttempts());
        if (entry.getStatus() == WelcomeQueueEntry.Status.FAILED) {
            log.warn("Bienvenida a la cuenta {} fallida tras {} intentos: {}", entry.getUserId(), entry.getAttempts(), e.toString());
        }
        return true;
    }

    /** Borra las entradas terminadas de más de {@code retention}; las pendientes se quedan. Devuelve cuántas borró. */
    public int cleanup() {
        Instant cutoff = Instant.now().minus(props.retention());
        return perEntry.execute(s -> queue.deleteFinishedBefore(cutoff));
    }
}
